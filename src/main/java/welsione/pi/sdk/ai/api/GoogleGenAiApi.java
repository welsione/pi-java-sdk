package welsione.pi.sdk.ai.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import welsione.pi.sdk.ai.AssistantMessageEvent;
import welsione.pi.sdk.ai.AssistantMessageEventStream;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.PiHttp;
import welsione.pi.sdk.ai.StopReason;
import welsione.pi.sdk.ai.StreamFn;
import welsione.pi.sdk.ai.StreamOptions;
import welsione.pi.sdk.ai.ThinkingLevel;
import welsione.pi.sdk.ai.Tool;
import welsione.pi.sdk.ai.Transcript;
import welsione.pi.sdk.util.CancellationToken;
import welsione.pi.sdk.util.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Google Generative AI streaming adapter, ported from pi-ai's
 * {@code api/google-generative-ai.js}.
 *
 * <p>Uses {@code :streamGenerateContent?alt=sse}. Supports function calling
 * ({@code functionCall}/{@code functionResponse} parts), thinking parts (thought-flagged
 * parts for Gemini 2.5, {@code thinkingConfig} budget or level for Gemini 3+), and
 * {@code usageMetadata} accounting.</p>
 */
public final class GoogleGenAiApi implements StreamFn {

    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "pi-google-stream");
        thread.setDaemon(true);
        return thread;
    });

    /** Synthetic tool-call id prefix: Google function calls carry no provider id. */
    private final AtomicInteger callCounter = new AtomicInteger(0);

    @Override
    public AssistantMessageEventStream stream(Model model, List<Message> context, StreamOptions options) {
        AssistantMessageEventStream stream = new AssistantMessageEventStream();
        EXECUTOR.execute(() -> run(model, context, options == null ? StreamOptions.defaults() : options, stream));
        return stream;
    }

    private void run(Model model, List<Message> context, StreamOptions options, AssistantMessageEventStream stream) {
        Message.AssistantMessage output = new Message.AssistantMessage(model.api, model.provider, model.id, System.currentTimeMillis());
        try {
            CancellationToken signal = options.signal;
            boolean vertex = "google-vertex".equalsIgnoreCase(model.api);
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("content-type", "application/json");
            headers.put("user-agent", "pi-java-sdk/0.1.0");
            String url;
            ObjectNode params = buildParams(model, context, options);
            if (vertex) {
                String apiKey = options.apiKey;
                if (apiKey == null || apiKey.isBlank()) {
                    apiKey = welsione.pi.sdk.ai.Credentials.resolve(model.provider, null, options.env);
                }
                if (apiKey != null && (apiKey.startsWith("<") || "gcp-vertex-credentials".equals(apiKey))) {
                    apiKey = null;
                }
                String location = envValue(options, "GOOGLE_CLOUD_LOCATION");
                String project = envValue(options, "GOOGLE_CLOUD_PROJECT");
                if (project == null || project.isBlank()) {
                    project = envValue(options, "GCLOUD_PROJECT");
                }
                if (apiKey != null && !apiKey.isBlank()) {
                    headers.put("x-goog-api-key", apiKey);
                    url = vertexUrl(model, location, project, true);
                } else {
                    String accessToken = envValue(options, "GOOGLE_ACCESS_TOKEN");
                    if (accessToken == null || accessToken.isBlank()) {
                        accessToken = gcloudAccessToken();
                    }
                    if (accessToken == null || accessToken.isBlank()) {
                        throw new IllegalStateException(
                                "Google Vertex AI requires application-default credentials or an API key. "
                                        + "Set GOOGLE_CLOUD_PROJECT and GOOGLE_CLOUD_LOCATION with gcloud ADC, "
                                        + "GOOGLE_ACCESS_TOKEN, or a Vertex API key.");
                    }
                    if (project == null || project.isBlank()) {
                        throw new IllegalStateException(
                                "Vertex AI requires a project ID. Set GOOGLE_CLOUD_PROJECT/GCLOUD_PROJECT or pass project in options.");
                    }
                    if (location == null || location.isBlank()) {
                        throw new IllegalStateException("Vertex AI requires a location. Set GOOGLE_CLOUD_LOCATION or pass location in options.");
                    }
                    headers.put("authorization", "Bearer " + accessToken);
                    url = vertexUrl(model, location, project, false);
                }
            } else {
                String apiKey = options.apiKey;
                if (apiKey == null || apiKey.isBlank()) {
                    apiKey = welsione.pi.sdk.ai.Credentials.resolve(model.provider, null, options.env);
                }
                if (apiKey == null || apiKey.isBlank()) {
                    throw new IllegalStateException("No API key for provider " + model.provider
                            + ". Set " + String.join(" or ", welsione.pi.sdk.ai.Credentials.envVarNames(model.provider))
                            + " or configure ~/.pi/agent/auth.json");
                }
                headers.put("x-goog-api-key", apiKey);
                url = model.baseUrl.replaceAll("/+$", "") + "/models/" + model.id + ":streamGenerateContent?alt=sse";
            }
            if (model.headers != null) {
                headers.putAll(model.headers);
            }
            if (options.headers != null) {
                headers.putAll(options.headers);
            }
            Object overriddenPayload = welsione.pi.sdk.ai.ProviderHooks.payload(options, model, params);
            if (overriddenPayload instanceof JsonNode node && node.isObject()) params = (ObjectNode) node;
            headers = welsione.pi.sdk.ai.ProviderHooks.headers(options, model, headers);

            stream.push(new AssistantMessageEvent.Start(output));
            consumeSse(model, url, params, headers, output, stream, signal, options.timeoutMs, options);

            if (signal != null && signal.isCancelled()) {
                throw new CancellationToken.CancelledException("Request was aborted");
            }
            if (output.stopReason == StopReason.PENDING) {
                output.stopReason = StopReason.STOP;
            }
            if (output.stopReason == StopReason.ABORTED || output.stopReason == StopReason.ERROR) {
                throw new IllegalStateException(output.errorMessage == null ? "An unknown error occurred" : output.errorMessage);
            }
            stream.push(new AssistantMessageEvent.Done(output.stopReason, output));
            stream.end(output);
        } catch (Exception error) {
            output.stopReason = options.signal != null && options.signal.isCancelled() ? StopReason.ABORTED : StopReason.ERROR;
            output.errorMessage = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
            stream.push(new AssistantMessageEvent.Error(output.stopReason, output));
            stream.end(output);
        }
    }

    private static String envValue(StreamOptions options, String name) {
        if (options.env != null && options.env.containsKey(name)) {
            return options.env.get(name);
        }
        return System.getenv(name);
    }

    private static String gcloudAccessToken() {
        try {
            Process process = new ProcessBuilder("gcloud", "auth", "application-default", "print-access-token")
                    .redirectErrorStream(true).start();
            String token = new String(process.getInputStream().readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8).trim();
            if (!process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return null;
            }
            return process.exitValue() == 0 && !token.isEmpty() ? token : null;
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return null;
        }
    }

    private static String vertexUrl(Model model, String location, String project, boolean publisherEndpoint) {
        String customBase = model.baseUrl == null ? "" : model.baseUrl.trim();
        if (!customBase.isEmpty() && customBase.contains("{location}")) {
            customBase = "";
        }
        if (publisherEndpoint && (project == null || project.isBlank() || location == null || location.isBlank())) {
            String base = customBase.isEmpty()
                    ? "https://aiplatform.googleapis.com" : customBase.replaceAll("/+$", "");
            return base + "/v1/publishers/google/models/" + model.id + ":streamGenerateContent?alt=sse";
        }
        String loc = location == null || location.isBlank() ? "global" : location;
        String base;
        if (!customBase.isEmpty()) {
            base = customBase.replaceAll("/+$", "");
        } else {
            base = "global".equals(loc) ? "https://aiplatform.googleapis.com"
                    : "https://" + loc + "-aiplatform.googleapis.com";
        }
        String projectPart = project == null || project.isBlank() ? "" : "/projects/" + project;
        String locationPart = projectPart.isEmpty() ? "" : "/locations/" + loc;
        return base + "/v1" + projectPart + locationPart
                + "/publishers/google/models/" + model.id + ":streamGenerateContent?alt=sse";
    }

    // ---- request construction ----

    ObjectNode buildParams(Model model, List<Message> context, StreamOptions options) {
        ObjectNode params = Json.MAPPER.createObjectNode();
        List<Message> collapsed = Transcript.collapseSystemMessages(context);

        // System instruction from the replayed leading system message.
        Message.SystemMessage system = Transcript.getInitialSystemMessage(collapsed);
        if (system != null) {
            String systemText = Transcript.getSystemMessageText(system);
            if (!systemText.isEmpty()) {
                ObjectNode systemInstruction = params.putObject("systemInstruction");
                systemInstruction.putArray("parts").addObject().put("text", systemText);
            }
        }

        // Generation config.
        ObjectNode generationConfig = params.putObject("generationConfig");
        generationConfig.put("candidateCount", 1);
        int maxTokens = options.maxTokens != null && options.maxTokens > 0 ? options.maxTokens
                : (model.maxTokens > 0 ? model.maxTokens : 8192);
        generationConfig.put("maxOutputTokens", maxTokens);
        if (options.temperature != null) {
            generationConfig.put("temperature", options.temperature);
        }
        ThinkingLevel thinkingLevel = options.reasoning == null ? ThinkingLevel.OFF : options.reasoning;
        if (thinkingLevel != ThinkingLevel.OFF && model.reasoning) {
            ObjectNode thinkingConfig = generationConfig.putObject("thinkingConfig");
            if (model.id.contains("gemini-3")) {
                // Gemini 3 models take a thinking level instead of a token budget.
                thinkingConfig.put("thinkingLevel", thinkingLevel.wire());
            } else {
                thinkingConfig.put("thinkingBudget", thinkingBudget(thinkingLevel));
            }
        }

        // Tools as function declarations.
        List<Tool> tools = Transcript.getCurrentTools(collapsed);
        if (!tools.isEmpty() && !"none".equals(options.toolChoice)) {
            ArrayNode declarations = params.putArray("tools").addObject().putArray("functionDeclarations");
            for (Tool tool : tools) {
                ObjectNode declaration = declarations.addObject();
                declaration.put("name", tool.name);
                if (tool.description != null) {
                    declaration.put("description", tool.description);
                }
                declaration.set("parameters", tool.parameters == null ? Json.MAPPER.createObjectNode() : tool.parameters);
            }
        }

        // Contents.
        ArrayNode contents = params.putArray("contents");
        List<Content.ToolCall> pendingToolCalls = new ArrayList<>();
        for (Message message : collapsed) {
            if (message instanceof Message.SystemMessage) {
                continue;
            }
            if (message instanceof Message.UserMessage user) {
                ArrayNode parts = contents.addObject().put("role", "user").putArray("parts");
                appendUserParts(user.content, parts);
                continue;
            }
            if (message instanceof Message.AssistantMessage assistant) {
                ArrayNode parts = contents.addObject().put("role", "model").putArray("parts");
                for (Content block : assistant.content == null ? List.<Content>of() : assistant.content) {
                    if (block instanceof Content.TextContent text) {
                        if (text.text != null && !text.text.isEmpty()) {
                            parts.addObject().put("text", text.text);
                        }
                    } else if (block instanceof Content.ToolCall call) {
                        ObjectNode part = parts.addObject();
                        ObjectNode functionCall = part.putObject("functionCall");
                        functionCall.put("name", call.name);
                        functionCall.set("args", call.arguments == null ? Json.MAPPER.createObjectNode() : call.arguments);
                    }
                    // Thinking blocks are not replayed: Google treats them as private.
                }
                continue;
            }
            if (message instanceof Message.ToolResultMessage result) {
                // functionResponse parts ride in a user-role content.
                ArrayNode parts = contents.size() > 0 && "user".equals(contents.get(contents.size() - 1).path("role").asText())
                        ? (ArrayNode) contents.get(contents.size() - 1).get("parts")
                        : contents.addObject().put("role", "user").putArray("parts");
                ObjectNode part = parts.addObject();
                ObjectNode functionResponse = part.putObject("functionResponse");
                functionResponse.put("name", result.toolName);
                ObjectNode response = functionResponse.putObject("response");
                String text = Content.contentText(result.content);
                response.put("result", text);
                if (result.isError) {
                    response.put("isError", true);
                }
            }
        }
        return params;
    }

    private void appendUserParts(Object content, ArrayNode parts) {
        if (content instanceof String s) {
            parts.addObject().put("text", s);
            return;
        }
        if (content instanceof List<?> list) {
            for (Object part : list) {
                if (part instanceof Content.TextContent text) {
                    parts.addObject().put("text", text.text == null ? "" : text.text);
                } else if (part instanceof Content.ImageContent image) {
                    ObjectNode inlineData = parts.addObject().putObject("inlineData");
                    inlineData.put("mimeType", image.mimeType);
                    inlineData.put("data", image.data);
                }
            }
        }
    }

    private int thinkingBudget(ThinkingLevel level) {
        return switch (level) {
            case MINIMAL -> 1024;
            case LOW -> 2048;
            case MEDIUM -> 8192;
            case HIGH -> 16384;
            case XHIGH, MAX -> 24576;
            case OFF -> 0;
        };
    }

    // ---- SSE consumption ----

    private void consumeSse(Model model, String url, ObjectNode params, Map<String, String> headers,
                            Message.AssistantMessage output, AssistantMessageEventStream stream,
                            CancellationToken signal, Long timeoutMs, StreamOptions options) throws Exception {
        PiHttp.sse(url, params, headers, signal, timeoutMs, sse -> {
            if (sse.data() == null || sse.data().isBlank()) {
                return;
            }
            JsonNode chunk = Json.parse(sse.data());
            welsione.pi.sdk.ai.ProviderHooks.streamEvent(options, model, chunk);
            handleChunk(model, chunk, output, stream);
        }, (status, responseHeaders) -> welsione.pi.sdk.ai.ProviderHooks.response(options, model, status, responseHeaders));
    }

    private void handleChunk(Model model, JsonNode chunk, Message.AssistantMessage output,
                             AssistantMessageEventStream stream) {
        // Prompt feedback / error chunks.
        JsonNode error = chunk.get("error");
        if (error != null && !error.isNull()) {
            throw new IllegalStateException("Google API error: " + error.path("message").asText(error.toString()));
        }
        JsonNode usageMetadata = chunk.get("usageMetadata");
        if (usageMetadata != null && !usageMetadata.isNull()) {
            output.usage.input = usageMetadata.path("promptTokenCount").asLong(output.usage.input);
            output.usage.output = usageMetadata.path("candidatesTokenCount").asLong(output.usage.output);
            if (usageMetadata.has("thoughtsTokenCount")) {
                output.usage.reasoning = usageMetadata.get("thoughtsTokenCount").asLong();
            }
            output.usage.cacheRead = usageMetadata.path("cachedTokenCount").asLong(output.usage.cacheRead);
            output.usage.totalTokens = usageMetadata.path("totalTokenCount").asLong(
                    output.usage.input + output.usage.output + output.usage.cacheRead);
            AnthropicApi.applyCost(model, output);
        }
        JsonNode candidates = chunk.path("candidates");
        if (!candidates.isArray() || candidates.size() == 0) {
            return;
        }
        JsonNode candidate = candidates.get(0);
        JsonNode content = candidate.get("content");
        if (content != null && content.path("parts").isArray()) {
            for (JsonNode part : content.get("parts")) {
                applyPart(part, output, stream);
            }
        }
        String finishReason = candidate.path("finishReason").asText(null);
        if (finishReason != null) {
            output.rawStopReason = finishReason;
            output.stopReason = switch (finishReason) {
                case "MAX_TOKENS" -> StopReason.LENGTH;
                case "STOP" -> StopReason.STOP;
                default -> output.content.stream().anyMatch(b -> b instanceof Content.ToolCall) ? StopReason.TOOL_USE : StopReason.STOP;
            };
        }
    }

    private void applyPart(JsonNode part, Message.AssistantMessage output, AssistantMessageEventStream stream) {
        if (part.has("text") && part.get("text").isTextual()) {
            String text = part.get("text").asText();
            boolean thought = part.path("thought").asBoolean(false);
            if (thought) {
                Content.ThinkingContent lastThinking = lastThinking(output);
                if (lastThinking == null) {
                    output.content.add(new Content.ThinkingContent(text));
                    stream.push(new AssistantMessageEvent.ThinkingStart(output.content.size() - 1, output));
                } else {
                    int index = output.content.indexOf(lastThinking);
                    lastThinking.thinking = (lastThinking.thinking == null ? "" : lastThinking.thinking) + text;
                    stream.push(new AssistantMessageEvent.ThinkingDelta(index, text, output));
                }
            } else {
                Content.TextContent lastText = lastText(output);
                if (lastText == null) {
                    output.content.add(new Content.TextContent(text));
                    stream.push(new AssistantMessageEvent.TextStart(output.content.size() - 1, output));
                } else {
                    int index = output.content.indexOf(lastText);
                    lastText.text = (lastText.text == null ? "" : lastText.text) + text;
                    stream.push(new AssistantMessageEvent.TextDelta(index, text, output));
                }
            }
            return;
        }
        JsonNode functionCall = part.get("functionCall");
        if (functionCall != null && !functionCall.isNull()) {
            Content.ToolCall call = new Content.ToolCall();
            call.id = "call_" + callCounter.incrementAndGet();
            call.name = functionCall.path("name").asText(null);
            call.arguments = functionCall.has("args") ? functionCall.get("args") : Json.MAPPER.createObjectNode();
            output.content.add(call);
            stream.push(new AssistantMessageEvent.ToolcallStart(output.content.size() - 1, output));
            stream.push(new AssistantMessageEvent.ToolcallEnd(output.content.size() - 1, call, output));
        }
    }

    private static Content.TextContent lastText(Message.AssistantMessage output) {
        for (int i = output.content.size() - 1; i >= 0; i--) {
            Content block = output.content.get(i);
            if (block instanceof Content.TextContent) {
                return (Content.TextContent) block;
            }
            if (block instanceof Content.ToolCall || block instanceof Content.ThinkingContent) {
                return null;
            }
        }
        return null;
    }

    private static Content.ThinkingContent lastThinking(Message.AssistantMessage output) {
        for (int i = output.content.size() - 1; i >= 0; i--) {
            Content block = output.content.get(i);
            if (block instanceof Content.ThinkingContent) {
                return (Content.ThinkingContent) block;
            }
            if (block instanceof Content.TextContent || block instanceof Content.ToolCall) {
                return null;
            }
        }
        return null;
    }
}