package welsione.pi.sdk.ai.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import welsione.pi.sdk.ai.AssistantMessageEvent;
import welsione.pi.sdk.ai.AssistantMessageEventStream;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.StopReason;
import welsione.pi.sdk.ai.StreamFn;
import welsione.pi.sdk.ai.StreamOptions;
import welsione.pi.sdk.ai.ThinkingLevel;
import welsione.pi.sdk.ai.Tool;
import welsione.pi.sdk.ai.ToolCallJson;
import welsione.pi.sdk.ai.Transcript;
import welsione.pi.sdk.util.CancellationToken;
import welsione.pi.sdk.util.Json;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.auth.token.credentials.SdkToken;
import software.amazon.awssdk.auth.token.credentials.StaticTokenProvider;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.core.interceptor.Context;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.core.document.Document;
import software.amazon.awssdk.core.async.SdkPublisher;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeAsyncClient;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeAsyncClientBuilder;
import software.amazon.awssdk.services.bedrockruntime.model.*;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Amazon Bedrock ConverseStream adapter, ported from pi-ai's
 * {@code api/bedrock-converse-stream.js}. Uses the AWS SDK for Java v2 for SigV4 signing,
 * bearer-token auth, and event-stream decoding; this class maps pi's transcript to
 * ConverseStream request types and Converse stream events back to pi events.
 */
public final class BedrockConverseStreamApi implements StreamFn {

    private static final String EMPTY_TEXT_PLACEHOLDER = "<empty>";
    private static final String REDACTED_THINKING_PLACEHOLDER = "[Reasoning redacted]";

    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "pi-bedrock-stream");
        thread.setDaemon(true);
        return thread;
    });

    /** Creates an AWS client for a model/options (overridable for tests). */
    @FunctionalInterface
    public interface ClientFactory {
        BedrockRuntimeAsyncClient create(Model model, StreamOptions options);
    }

    private final ClientFactory clientFactory;

    public BedrockConverseStreamApi() {
        this(null);
    }

    public BedrockConverseStreamApi(ClientFactory clientFactory) {
        this.clientFactory = clientFactory;
    }

    @Override
    public AssistantMessageEventStream stream(Model model, List<Message> context, StreamOptions options) {
        AssistantMessageEventStream stream = new AssistantMessageEventStream();
        StreamOptions effective = options == null ? StreamOptions.defaults() : options;
        EXECUTOR.execute(() -> run(model, context, effective, stream));
        return stream;
    }

    private void run(Model model, List<Message> context, StreamOptions options, AssistantMessageEventStream stream) {
        Message.AssistantMessage output = new Message.AssistantMessage(
                model.api, model.provider, model.id, System.currentTimeMillis());
        Map<Integer, OpenBlock> openBlocks = new LinkedHashMap<>();
        try {
            String cacheRetention = resolveCacheRetention(options);
            ConverseStreamRequest request = buildRequest(model, context, options, cacheRetention);
            if (options.onPayload != null) {
                Object replacement = options.onPayload.apply(request, model);
                if (replacement instanceof ConverseStreamRequest replaced) request = replaced;
            }
            boolean[] responded = {false};
            BedrockRuntimeAsyncClient client = clientFactory != null ? clientFactory.create(model, options) : createClient(model, options);

            stream.push(new AssistantMessageEvent.Start(output));
            AtomicReference<Throwable> errorRef = new AtomicReference<>();
            CompletableFuture<Void> done = new CompletableFuture<>();
            ConverseStreamResponseHandler handler = ConverseStreamResponseHandler.builder()
                    .subscriber((ConverseStreamOutput event) -> {
                        welsione.pi.sdk.ai.ProviderHooks.streamEvent(options, model, event);
                        if (event instanceof MessageStartEvent start) {
                            if (start.role() != ConversationRole.ASSISTANT) {
                                errorRef.set(new IllegalStateException(
                                        "Unexpected assistant message start but got user message start instead"));
                            }
                        } else if (event instanceof ContentBlockStartEvent start) {
                            handleContentBlockStart(start, openBlocks, output, stream);
                        } else if (event instanceof ContentBlockDeltaEvent delta) {
                            handleContentBlockDelta(delta, openBlocks, output, stream);
                        } else if (event instanceof ContentBlockStopEvent stop) {
                            handleContentBlockStop(stop, openBlocks, output, stream);
                        } else if (event instanceof MessageStopEvent stop) {
                            output.rawStopReason = stop.stopReasonAsString();
                            mapStopReason(stop.stopReason(), output);
                        } else if (event instanceof ConverseStreamMetadataEvent metadata) {
                            handleMetadata(metadata, model, output);
                        }
                    })
                    .onError(error -> {
                        errorRef.set(error);
                        done.completeExceptionally(error);
                    })
                    .onComplete(() -> done.complete(null))
                    .build();
            if (options.signal != null) {
                options.signal.onCancel(() -> done.cancel(true));
            }
            CompletableFuture<Void> callFuture = client.converseStream(request, handler);
            callFuture.whenComplete((ignored, error) -> {
                if (error != null && !done.isDone()) {
                    done.completeExceptionally(error);
                }
            });
            try {
                done.get();
                responded[0] = true;
                welsione.pi.sdk.ai.ProviderHooks.response(options, model, 200, Map.of());
            } catch (ExecutionException e) {
                Throwable cause = e.getCause() == null ? e : e.getCause();
                if (cause instanceof RuntimeException re) {
                    throw re;
                }
                throw new IllegalStateException(cause.getMessage(), cause);
            } catch (java.util.concurrent.CancellationException e) {
                throw new CancellationToken.CancelledException("Request was aborted");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted");
            }
            if (options.signal != null && options.signal.isCancelled()) {
                throw new CancellationToken.CancelledException("Request was aborted");
            }
            if (errorRef.get() != null) {
                Throwable cause = errorRef.get();
                throw cause instanceof RuntimeException re ? re : new IllegalStateException(cause.getMessage(), cause);
            }
            if (output.stopReason == StopReason.PENDING) {
                throw new IllegalStateException("Bedrock stream ended without a stop reason");
            }
            if (output.stopReason == StopReason.ERROR || output.stopReason == StopReason.ABORTED) {
                throw new IllegalStateException(output.errorMessage == null ? "An unknown error occurred" : output.errorMessage);
            }
            flushOpenBlocks(openBlocks, output);
            stream.push(new AssistantMessageEvent.Done(output.stopReason, output));
            stream.end(output);
        } catch (Exception error) {
            flushOpenBlocks(openBlocks, output);
            int status = 0;
            if (error instanceof software.amazon.awssdk.awscore.exception.AwsServiceException aws) {
                status = aws.statusCode();
            }
            welsione.pi.sdk.ai.ProviderHooks.response(options, model, status, Map.of());
            output.stopReason = options.signal != null && options.signal.isCancelled()
                    ? StopReason.ABORTED : StopReason.ERROR;
            output.errorMessage = formatBedrockError(error);
            stream.push(new AssistantMessageEvent.Error(output.stopReason, output));
            stream.end(output);
        }
    }

    // ---- AWS client ----

    private BedrockRuntimeAsyncClient createClient(Model model, StreamOptions options) {
        BedrockRuntimeAsyncClientBuilder builder = BedrockRuntimeAsyncClient.builder();
        String region = env(options, "AWS_REGION");
        if (region == null || region.isBlank()) region = env(options, "AWS_DEFAULT_REGION");
        if ((region == null || region.isBlank()) && model.id != null) {
            java.util.regex.Matcher matcher = java.util.regex.Pattern
                    .compile("^arn:aws(?:-[a-z0-9-]+)?:bedrock:([a-z0-9-]+):").matcher(model.id);
            if (matcher.find()) region = matcher.group(1);
        }
        if (region == null || region.isBlank()) region = "us-east-1";
        builder.region(Region.of(region));

        boolean skipAuth = "1".equals(env(options, "AWS_BEDROCK_SKIP_AUTH"));
        String bearer = options.apiKey;
        if (bearer == null || bearer.isBlank()) bearer = env(options, "AWS_BEARER_TOKEN_BEDROCK");
        if (bearer != null && !bearer.isBlank() && !skipAuth) {
            String tokenValue = bearer;
            SdkToken token = () -> tokenValue;
            builder.tokenProvider(StaticTokenProvider.create(token));
        } else if (skipAuth) {
            builder.credentialsProvider(StaticCredentialsProvider.create(
                    AwsBasicCredentials.create("dummy-access-key", "dummy-secret-key")));
        } else {
            String accessKey = env(options, "AWS_ACCESS_KEY_ID");
            String secretKey = env(options, "AWS_SECRET_ACCESS_KEY");
            if (accessKey != null && !accessKey.isBlank() && secretKey != null && !secretKey.isBlank()) {
                String sessionToken = env(options, "AWS_SESSION_TOKEN");
                builder.credentialsProvider(StaticCredentialsProvider.create(
                        sessionToken != null && !sessionToken.isBlank()
                                ? AwsSessionCredentials.create(accessKey, secretKey, sessionToken)
                                : AwsBasicCredentials.create(accessKey, secretKey)));
            }
        }
        if (model.baseUrl != null && !model.baseUrl.isBlank() && !isStandardBedrockEndpoint(model.baseUrl) && !isBlankTemplate(model.baseUrl)) {
            builder.endpointOverride(URI.create(model.baseUrl.trim()));
        }
        if (model.headers != null || options.headers != null || options.transformHeaders != null) {
            builder.overrideConfiguration(ClientOverrideConfiguration.builder()
                    .addExecutionInterceptor(headerInterceptor(model, options)).build());
        }
        return builder.build();
    }

    /** Execution interceptor applying custom headers before SigV4 signing (reserved headers ignored). */
    static ExecutionInterceptor headerInterceptor(Model model, StreamOptions options) {
        return new ExecutionInterceptor() {
            @Override
            public SdkHttpRequest modifyHttpRequest(Context.ModifyHttpRequest context, ExecutionAttributes executionAttributes) {
                SdkHttpRequest request = context.httpRequest();
                Map<String, String> headers = new LinkedHashMap<>();
                for (Map.Entry<String, List<String>> entry : request.headers().entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null && !entry.getValue().isEmpty()) {
                        headers.put(entry.getKey(), entry.getValue().get(0));
                    }
                }
                applyUserHeaders(headers, model.headers);
                applyUserHeaders(headers, options.headers);
                Map<String, String> finalHeaders = welsione.pi.sdk.ai.ProviderHooks.headers(options, model, headers);
                SdkHttpRequest.Builder rebuilt = request.toBuilder();
                rebuilt.clearHeaders();
                for (Map.Entry<String, String> entry : finalHeaders.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null) {
                        rebuilt.putHeader(entry.getKey(), entry.getValue());
                    }
                }
                return rebuilt.build();
            }
        };
    }

    private static boolean isReservedBedrockHeader(String name) {
        if (name == null) return true;
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        return lower.startsWith("x-amz-") || lower.equals("authorization") || lower.equals("host");
    }

    private static void applyUserHeaders(Map<String, String> headers, Map<String, String> overrides) {
        if (overrides == null) return;
        for (Map.Entry<String, String> entry : overrides.entrySet()) {
            if (entry.getKey() == null || isReservedBedrockHeader(entry.getKey())) continue;
            if (entry.getValue() == null) {
                headers.keySet().removeIf(key -> key.equalsIgnoreCase(entry.getKey()));
            } else {
                headers.keySet().removeIf(key -> key.equalsIgnoreCase(entry.getKey()));
                headers.put(entry.getKey(), entry.getValue());
            }
        }
    }

    private static String env(StreamOptions options, String name) {
        if (options.env != null && options.env.containsKey(name)) {
            return options.env.get(name);
        }
        return System.getenv(name);
    }

    private static boolean isStandardBedrockEndpoint(String baseUrl) {
        try {
            String host = URI.create(baseUrl).getHost();
            return host != null && (host.startsWith("bedrock-runtime.") || host.startsWith("bedrock-runtime-fips."))
                    && host.contains("amazonaws.com");
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean isBlankTemplate(String baseUrl) {
        return baseUrl.contains("{") && baseUrl.contains("}");
    }

    private static String formatBedrockError(Throwable error) {
        String message = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
        if (error instanceof software.amazon.awssdk.services.bedrockruntime.model.BedrockRuntimeException ex) {
            String prefix = switch (ex.getClass().getSimpleName()) {
                case "InternalServerException" -> "Internal server error";
                case "ModelStreamErrorException" -> "Model stream error";
                case "ValidationException" -> "Validation error";
                case "ThrottlingException" -> "Throttling error";
                case "ServiceUnavailableException" -> "Service unavailable";
                default -> ex.getClass().getSimpleName();
            };
            String body = ex.awsErrorDetails() != null ? ex.awsErrorDetails().errorMessage() : message;
            return prefix + ": " + (body == null ? message : body);
        }
        if (error instanceof software.amazon.awssdk.awscore.exception.AwsServiceException ex) {
            String body = ex.awsErrorDetails() != null ? ex.awsErrorDetails().errorMessage() : message;
            return ex.statusCode() + ": " + (body == null ? message : body);
        }
        return message;
    }

    // ---- request construction ----

    ConverseStreamRequest buildRequest(Model model, List<Message> context, StreamOptions options, String cacheRetention) {
        List<Message> collapsed = Transcript.collapseSystemMessages(context);
        String cacheKey = resolveCacheRetention(options);
        ConverseStreamRequest.Builder request = ConverseStreamRequest.builder()
                .modelId(model.id)
                .messages(convertMessages(collapsed, model, cacheKey));
        Message.SystemMessage system = Transcript.getInitialSystemMessage(collapsed);
        List<SystemContentBlock> systemBlocks = new ArrayList<>();
        if (system != null) {
            String systemText = Transcript.getSystemMessageText(system);
            if (!systemText.isEmpty()) {
                systemBlocks.add(SystemContentBlock.builder().text(systemText).build());
                if (!"none".equals(cacheKey) && supportsPromptCaching(model)) {
                    systemBlocks.add(SystemContentBlock.builder()
                            .cachePoint(cachePoint(cacheKey)).build());
                }
            }
        }
        if (!systemBlocks.isEmpty()) {
            request.system(systemBlocks);
        }
        List<Tool> tools = Transcript.getCurrentTools(collapsed);
        if (!tools.isEmpty() && !"none".equals(options.toolChoice)) {
            ToolConfiguration.Builder toolConfig = ToolConfiguration.builder();
            List<software.amazon.awssdk.services.bedrockruntime.model.Tool> bedrockTools = new ArrayList<>();
            for (Tool tool : tools) {
                ToolSpecification.Builder spec = ToolSpecification.builder()
                        .name(tool.name)
                        .inputSchema(ToolInputSchema.builder()
                                .json(jsonToDocument(tool.parameters == null ? Json.MAPPER.createObjectNode() : tool.parameters))
                                .build());
                if (tool.description != null) {
                    spec.description(tool.description);
                }
                bedrockTools.add(software.amazon.awssdk.services.bedrockruntime.model.Tool.builder().toolSpec(spec.build()).build());
            }
            toolConfig.tools(bedrockTools);
            String choice = options.toolChoice;
            if ("auto".equals(choice)) {
                toolConfig.toolChoice(ToolChoice.builder().auto(AutoToolChoice.builder().build()).build());
            } else if ("any".equals(choice) || "required".equals(choice)) {
                toolConfig.toolChoice(ToolChoice.builder().any(AnyToolChoice.builder().build()).build());
            } else if (choice != null && !choice.isBlank()) {
                toolConfig.toolChoice(ToolChoice.builder()
                        .tool(SpecificToolChoice.builder().name(choice).build()).build());
            }
            request.toolConfig(toolConfig.build());
        }
        InferenceConfiguration.Builder inference = InferenceConfiguration.builder();
        Integer maxTokens = options.maxTokens;
        if (maxTokens == null && isAnthropicClaudeModel(model) && model.maxTokens > 0) {
            maxTokens = model.maxTokens;
        }
        if (maxTokens != null) {
            inference.maxTokens(maxTokens);
        }
        if (options.temperature != null) {
            inference.temperature(options.temperature.floatValue());
        }
        request.inferenceConfig(inference.build());
        Document additional = buildAdditionalModelRequestFields(model, options);
        if (additional != null) {
            request.additionalModelRequestFields(additional);
        }
        return request.build();
    }

    private List<software.amazon.awssdk.services.bedrockruntime.model.Message> convertMessages(
            List<Message> messages, Model model, String cacheRetention) {
        List<software.amazon.awssdk.services.bedrockruntime.model.Message> result = new ArrayList<>();
        int i = 0;
        while (i < messages.size()) {
            Message message = messages.get(i);
            if (message instanceof Message.SystemMessage) {
                i++;
                continue;
            }
            if (message instanceof Message.UserMessage user) {
                List<ContentBlock> content = new ArrayList<>();
                if (user.content instanceof String s) {
                    String text = s == null || s.trim().isEmpty() ? EMPTY_TEXT_PLACEHOLDER : s;
                    content.add(ContentBlock.fromText(text));
                } else if (user.content instanceof List<?> parts) {
                    for (Object part : parts) {
                        if (part instanceof Content.TextContent text) {
                            if (text.text != null && !text.text.trim().isEmpty()) {
                                content.add(ContentBlock.fromText(text.text));
                            }
                        } else if (part instanceof Content.ImageContent image) {
                            content.add(ContentBlock.fromImage(imageBlock(image.mimeType, image.data)));
                        }
                    }
                    if (content.isEmpty()) {
                        content.add(ContentBlock.fromText(EMPTY_TEXT_PLACEHOLDER));
                    }
                }
                addCachePointIfApplicable(content, model, cacheRetention, i == messages.size() - 1);
                result.add(software.amazon.awssdk.services.bedrockruntime.model.Message.builder()
                        .role(ConversationRole.USER).content(content).build());
                i++;
                continue;
            }
            if (message instanceof Message.AssistantMessage assistant) {
                List<ContentBlock> content = new ArrayList<>();
                for (Content block : assistant.content) {
                    if (block instanceof Content.TextContent text) {
                        if (text.text != null && !text.text.trim().isEmpty()) {
                            content.add(ContentBlock.fromText(text.text));
                        }
                    } else if (block instanceof Content.ToolCall call) {
                        Document input = jsonToDocument(call.arguments == null ? Json.MAPPER.createObjectNode() : call.arguments);
                        content.add(ContentBlock.fromToolUse(builder -> builder
                                .toolUseId(call.id == null ? "" : call.id)
                                .name(call.name == null ? "" : call.name)
                                .input(input)));
                    } else if (block instanceof Content.ThinkingContent thinking) {
                        if (Boolean.TRUE.equals(thinking.redacted) && thinking.thinkingSignature != null
                                && !thinking.thinkingSignature.isEmpty()) {
                            try {
                                byte[] bytes = Base64.getDecoder().decode(thinking.thinkingSignature);
                                content.add(ContentBlock.fromReasoningContent(builder -> builder
                                        .redactedContent(SdkBytes.fromByteArray(bytes))));
                                continue;
                            } catch (IllegalArgumentException ignored) {
                                // Malformed signature: replay as plain thinking text.
                            }
                        }
                        if (thinking.thinking != null && !thinking.thinking.trim().isEmpty()) {
                            if (isAnthropicClaudeModel(model)) {
                                if (thinking.thinkingSignature != null && !thinking.thinkingSignature.trim().isEmpty()) {
                                    content.add(ContentBlock.fromReasoningContent(builder -> builder
                                            .reasoningText(ReasoningTextBlock.builder()
                                                    .text(thinking.thinking)
                                                    .signature(thinking.thinkingSignature).build())));
                                } else {
                                    content.add(ContentBlock.fromText(thinking.thinking));
                                }
                            } else {
                                content.add(ContentBlock.fromReasoningContent(builder -> builder
                                        .reasoningText(ReasoningTextBlock.builder().text(thinking.thinking).build())));
                            }
                        }
                    }
                }
                if (!content.isEmpty()) {
                    result.add(software.amazon.awssdk.services.bedrockruntime.model.Message.builder()
                            .role(ConversationRole.ASSISTANT).content(content).build());
                }
                i++;
                continue;
            }
            if (message instanceof Message.ToolResultMessage) {
                // Bedrock requires all consecutive tool results in a single user message.
                List<ContentBlock> blocks = new ArrayList<>();
                int j = i;
                while (j < messages.size() && messages.get(j) instanceof Message.ToolResultMessage toolResult) {
                    List<ToolResultContentBlock> resultContent = new ArrayList<>();
                    for (Content block : toolResult.content) {
                        if (block instanceof Content.ImageContent image) {
                            resultContent.add(ToolResultContentBlock.fromImage(imageBlock(image.mimeType, image.data)));
                        } else if (block instanceof Content.TextContent text && text.text != null && !text.text.trim().isEmpty()) {
                            resultContent.add(ToolResultContentBlock.fromText(text.text));
                        }
                    }
                    if (resultContent.isEmpty()) {
                        resultContent.add(ToolResultContentBlock.fromText(EMPTY_TEXT_PLACEHOLDER));
                    }
                    ToolResultBlock resultBlock = ToolResultBlock.builder()
                            .toolUseId(toolResult.toolCallId == null ? "" : toolResult.toolCallId)
                            .content(resultContent)
                            .status(toolResult.isError ? ToolResultStatus.ERROR : ToolResultStatus.SUCCESS)
                            .build();
                    blocks.add(ContentBlock.fromToolResult(resultBlock));
                    j++;
                }
                addCachePointIfApplicable(blocks, model, cacheRetention, j == messages.size() - 1);
                result.add(software.amazon.awssdk.services.bedrockruntime.model.Message.builder()
                        .role(ConversationRole.USER).content(blocks).build());
                i = j;
                continue;
            }
            i++;
        }
        return result;
    }

    private void addCachePointIfApplicable(List<ContentBlock> content, Model model, String cacheRetention,
                                           boolean isLast) {
        if (isLast && !"none".equals(cacheRetention) && supportsPromptCaching(model)) {
            content.add(ContentBlock.fromCachePoint(cachePoint(cacheRetention)));
        }
    }

    private CachePointBlock cachePoint(String cacheRetention) {
        CachePointBlock.Builder builder = CachePointBlock.builder().type(CachePointType.DEFAULT);
        if ("long".equals(cacheRetention)) {
            builder.ttl(CacheTTL.VALUE_1_H);
        }
        return builder.build();
    }

    private ImageBlock imageBlock(String mimeType, String base64Data) {
        String base = mimeType == null ? "" : mimeType.toLowerCase(java.util.Locale.ROOT);
        ImageFormat format;
        if (base.contains("png")) format = ImageFormat.PNG;
        else if (base.contains("gif")) format = ImageFormat.GIF;
        else if (base.contains("webp")) format = ImageFormat.WEBP;
        else format = ImageFormat.JPEG;
        byte[] bytes = Base64.getDecoder().decode(base64Data == null ? "" : base64Data);
        return ImageBlock.builder()
                .format(format)
                .source(ImageSource.builder().bytes(SdkBytes.fromByteArray(bytes)).build())
                .build();
    }

    private Document buildAdditionalModelRequestFields(Model model, StreamOptions options) {
        if (!model.reasoning) {
            return null;
        }
        ThinkingLevel level = options.reasoning == null ? ThinkingLevel.OFF : options.reasoning;
        boolean claude = isAnthropicClaudeModel(model);
        String idLower = (model.id + " " + (model.name == null ? "" : model.name)).toLowerCase(java.util.Locale.ROOT);
        if (claude) {
            if (level == ThinkingLevel.OFF) {
                return null;
            }
            String mapped = mapThinkingEffort(model, level);
            boolean adaptive = idLower.contains("opus-4-6") || idLower.contains("opus-4-7")
                    || idLower.contains("opus-4-8") || idLower.contains("opus-5")
                    || idLower.contains("sonnet-4-6") || idLower.contains("sonnet-5")
                    || idLower.contains("haiku-5") || idLower.contains("fable-5");
            Map<String, Object> fields = new LinkedHashMap<>();
            if (adaptive) {
                Map<String, Object> thinking = new LinkedHashMap<>();
                thinking.put("type", "adaptive");
                thinking.put("display", "summarized");
                fields.put("thinking", thinking);
                fields.put("output_config", Map.of("effort", mapped));
            } else {
                int budget = switch (level) {
                    case MINIMAL -> 1024;
                    case LOW -> 2048;
                    case MEDIUM -> 8192;
                    case HIGH, XHIGH, MAX -> 16384;
                    case OFF -> 0;
                };
                Map<String, Object> thinking = new LinkedHashMap<>();
                thinking.put("type", "enabled");
                thinking.put("budget_tokens", budget);
                thinking.put("display", "summarized");
                fields.put("thinking", thinking);
                fields.put("anthropic_beta", List.of("interleaved-thinking-2025-05-14"));
            }
            return jsonToDocument(Json.MAPPER.valueToTree(fields));
        }
        boolean gpt = idLower.contains("gpt-");
        if (gpt) {
            return jsonToDocument(Json.MAPPER.valueToTree(Map.of("reasoning",
                    Map.of("effort", level == ThinkingLevel.OFF ? "low" : mapThinkingEffort(model, level)))));
        }
        if (model.thinkingLevelMap != null) {
            String effort = model.thinkingLevelMap.get(level.wire());
            if (effort != null) {
                return jsonToDocument(Json.MAPPER.valueToTree(Map.of("reasoning_effort", effort)));
            }
        }
        return null;
    }

    private String mapThinkingEffort(Model model, ThinkingLevel level) {
        if (model.thinkingLevelMap != null) {
            String mapped = model.thinkingLevelMap.get(level.wire());
            if (mapped != null) {
                return mapped;
            }
        }
        return switch (level) {
            case MINIMAL, LOW -> "low";
            case MEDIUM -> "medium";
            case HIGH, XHIGH, MAX -> "high";
            case OFF -> "low";
        };
    }

    private boolean isAnthropicClaudeModel(Model model) {
        String id = model.id == null ? "" : model.id.toLowerCase(java.util.Locale.ROOT);
        String name = model.name == null ? "" : model.name.toLowerCase(java.util.Locale.ROOT);
        return id.contains("anthropic.claude") || id.contains("anthropic/claude")
                || name.contains("anthropic.claude") || name.contains("anthropic/claude")
                || name.contains("claude");
    }

    private boolean supportsPromptCaching(Model model) {
        String combined = ((model.id == null ? "" : model.id) + " "
                + (model.name == null ? "" : model.name)).toLowerCase(java.util.Locale.ROOT);
        if (!combined.contains("claude")) {
            return false;
        }
        return combined.contains("fable-5") || combined.contains("opus-5") || combined.contains("sonnet-5")
                || combined.contains("haiku-5") || combined.contains("-4-") || combined.contains("claude-3-7-sonnet")
                || combined.contains("claude-3-5-haiku");
    }

    private String resolveCacheRetention(StreamOptions options) {
        if (options.cacheRetention != null) {
            return options.cacheRetention;
        }
        return "long".equals(env(options, "PI_CACHE_RETENTION")) ? "long" : "short";
    }

    static Document jsonToDocument(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return Document.fromNull();
        }
        if (node.isObject()) {
            Map<String, Document> map = new LinkedHashMap<>();
            var fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                if (!entry.getKey().isEmpty()) {
                    map.put(entry.getKey(), jsonToDocument(entry.getValue()));
                }
            }
            return Document.fromMap(map);
        }
        if (node.isArray()) {
            List<Document> list = new ArrayList<>();
            for (JsonNode element : node) {
                list.add(jsonToDocument(element));
            }
            return Document.fromList(list);
        }
        if (node.isTextual()) return Document.fromString(node.asText());
        if (node.isBoolean()) return Document.fromBoolean(node.asBoolean());
        if (node.isNumber()) return Document.fromNumber(new BigDecimal(node.asText()));
        return Document.fromNull();
    }

    // ---- stream events ----

    private static final class OpenBlock {
        final int contentIndex;
        final StringBuilder arguments;
        final List<byte[]> redactedChunks = new ArrayList<>();

        OpenBlock(int contentIndex, StringBuilder arguments) {
            this.contentIndex = contentIndex;
            this.arguments = arguments;
        }
    }

    private void handleContentBlockStart(ContentBlockStartEvent event, Map<Integer, OpenBlock> openBlocks,
                                         Message.AssistantMessage output, AssistantMessageEventStream stream) {
        if (event.start() == null || event.start().toolUse() == null) {
            return;
        }
        ToolUseBlockStart start = event.start().toolUse();
        Content.ToolCall call = new Content.ToolCall(
                start.toolUseId() == null ? "" : start.toolUseId(),
                start.name() == null ? "" : start.name(),
                Json.MAPPER.createObjectNode());
        output.content.add(call);
        int contentIndex = output.content.size() - 1;
        openBlocks.put(event.contentBlockIndex(), new OpenBlock(contentIndex, new StringBuilder()));
        stream.push(new AssistantMessageEvent.ToolcallStart(contentIndex, output));
    }

    private void handleContentBlockDelta(ContentBlockDeltaEvent event, Map<Integer, OpenBlock> openBlocks,
                                         Message.AssistantMessage output, AssistantMessageEventStream stream) {
        int blockIndex = event.contentBlockIndex() == null ? 0 : event.contentBlockIndex();
        ContentBlockDelta delta = event.delta();
        if (delta == null) {
            return;
        }
        OpenBlock open = openBlocks.get(blockIndex);
        Content block = open == null ? null : output.content.get(open.contentIndex);
        if (delta.text() != null) {
            if (open == null) {
                Content.TextContent text = new Content.TextContent("");
                output.content.add(text);
                open = new OpenBlock(output.content.size() - 1, null);
                openBlocks.put(blockIndex, open);
                block = text;
                stream.push(new AssistantMessageEvent.TextStart(open.contentIndex, output));
            }
            if (block instanceof Content.TextContent text) {
                text.text = (text.text == null ? "" : text.text) + delta.text();
                stream.push(new AssistantMessageEvent.TextDelta(open.contentIndex, delta.text(), output));
            }
        } else if (delta.toolUse() != null && block instanceof Content.ToolCall && open.arguments != null) {
            String piece = delta.toolUse().input() == null ? "" : delta.toolUse().input();
            open.arguments.append(piece);
            stream.push(new AssistantMessageEvent.ToolcallDelta(open.contentIndex, piece, output));
        } else if (delta.reasoningContent() != null) {
            if (open == null) {
                Content.ThinkingContent thinking = new Content.ThinkingContent("");
                output.content.add(thinking);
                open = new OpenBlock(output.content.size() - 1, null);
                openBlocks.put(blockIndex, open);
                block = thinking;
                stream.push(new AssistantMessageEvent.ThinkingStart(open.contentIndex, output));
            }
            if (block instanceof Content.ThinkingContent thinking) {
                ReasoningContentBlockDelta reasoning = delta.reasoningContent();
                if (reasoning.text() != null) {
                    thinking.thinking = (thinking.thinking == null ? "" : thinking.thinking) + reasoning.text();
                    stream.push(new AssistantMessageEvent.ThinkingDelta(open.contentIndex, reasoning.text(), output));
                }
                if (reasoning.signature() != null && !Boolean.TRUE.equals(thinking.redacted)) {
                    thinking.thinkingSignature = (thinking.thinkingSignature == null ? "" : thinking.thinkingSignature)
                            + reasoning.signature();
                }
                if (reasoning.redactedContent() != null) {
                    byte[] bytes = reasoning.redactedContent().asByteArray();
                    if (!Boolean.TRUE.equals(thinking.redacted)) {
                        thinking.redacted = true;
                        thinking.thinkingSignature = "";
                        thinking.thinking = (thinking.thinking == null ? "" : thinking.thinking)
                                + REDACTED_THINKING_PLACEHOLDER;
                        stream.push(new AssistantMessageEvent.ThinkingDelta(open.contentIndex,
                                REDACTED_THINKING_PLACEHOLDER, output));
                    }
                    open.redactedChunks.add(bytes);
                }
            }
        }
    }

    private void flushRedacted(OpenBlock open, Message.AssistantMessage output) {
        if (open == null || open.redactedChunks == null || open.redactedChunks.isEmpty()) {
            return;
        }
        Content block = output.content.get(open.contentIndex);
        if (!(block instanceof Content.ThinkingContent thinking)) {
            return;
        }
        int total = 0;
        for (byte[] chunk : open.redactedChunks) total += chunk.length;
        byte[] joined = new byte[total];
        int offset = 0;
        for (byte[] chunk : open.redactedChunks) {
            System.arraycopy(chunk, 0, joined, offset, chunk.length);
            offset += chunk.length;
        }
        thinking.thinkingSignature = Base64.getEncoder().encodeToString(joined);
        open.redactedChunks.clear();
    }

    private void handleContentBlockStop(ContentBlockStopEvent event, Map<Integer, OpenBlock> openBlocks,
                                        Message.AssistantMessage output, AssistantMessageEventStream stream) {
        int blockIndex = event.contentBlockIndex() == null ? 0 : event.contentBlockIndex();
        OpenBlock open = openBlocks.remove(blockIndex);
        if (open == null) {
            return;
        }
        int index = open.contentIndex;
        Content block = output.content.get(index);
        if (block instanceof Content.TextContent text) {
            stream.push(new AssistantMessageEvent.TextEnd(index, text.text == null ? "" : text.text, output));
        } else if (block instanceof Content.ThinkingContent thinking) {
            flushRedacted(open, output);
            stream.push(new AssistantMessageEvent.ThinkingEnd(index,
                    thinking.thinking == null ? "" : thinking.thinking, output));
        } else if (block instanceof Content.ToolCall call) {
            if (open.arguments != null) {
                ToolCallJson.finalizeArguments(call, open.arguments.toString());
            }
            stream.push(new AssistantMessageEvent.ToolcallEnd(index, call, output));
        }
    }

    private void flushOpenBlocks(Map<Integer, OpenBlock> openBlocks, Message.AssistantMessage output) {
        for (OpenBlock open : openBlocks.values()) {
            flushRedacted(open, output);
        }
        openBlocks.clear();
    }

    private void handleMetadata(ConverseStreamMetadataEvent event, Model model, Message.AssistantMessage output) {
        TokenUsage usage = event.usage();
        if (usage == null) {
            return;
        }
        output.usage.input = usage.inputTokens() == null ? 0 : usage.inputTokens();
        output.usage.output = usage.outputTokens() == null ? 0 : usage.outputTokens();
        output.usage.cacheRead = usage.cacheReadInputTokens() == null ? 0 : usage.cacheReadInputTokens();
        output.usage.cacheWrite = usage.cacheWriteInputTokens() == null ? 0 : usage.cacheWriteInputTokens();
        if (usage.cacheDetails() != null) {
            long oneHour = 0;
            for (CacheDetail detail : usage.cacheDetails()) {
                if (detail.ttl() == CacheTTL.VALUE_1_H) {
                    oneHour += detail.inputTokens() == null ? 0 : detail.inputTokens();
                }
            }
            if (oneHour > 0) {
                output.usage.cacheWrite1h = oneHour;
            }
        }
        output.usage.totalTokens = usage.totalTokens() == null
                ? output.usage.input + output.usage.output : usage.totalTokens();
        AnthropicApi.applyCost(model, output);
    }

    private void mapStopReason(software.amazon.awssdk.services.bedrockruntime.model.StopReason reason,
                               Message.AssistantMessage output) {
        if (reason == null) {
            output.stopReason = StopReason.ERROR;
            return;
        }
        if (reason == software.amazon.awssdk.services.bedrockruntime.model.StopReason.END_TURN
                || reason == software.amazon.awssdk.services.bedrockruntime.model.StopReason.STOP_SEQUENCE) {
            output.stopReason = StopReason.STOP;
        } else if (reason == software.amazon.awssdk.services.bedrockruntime.model.StopReason.MAX_TOKENS
                || reason == software.amazon.awssdk.services.bedrockruntime.model.StopReason.MODEL_CONTEXT_WINDOW_EXCEEDED) {
            output.stopReason = StopReason.LENGTH;
        } else if (reason == software.amazon.awssdk.services.bedrockruntime.model.StopReason.TOOL_USE) {
            output.stopReason = StopReason.TOOL_USE;
        } else {
            output.stopReason = StopReason.ERROR;
            output.errorMessage = "Provider stopped with: " + reason;
        }
    }
}
