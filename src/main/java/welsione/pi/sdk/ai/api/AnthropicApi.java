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
import welsione.pi.sdk.ai.Usage;
import welsione.pi.sdk.util.CancellationToken;
import welsione.pi.sdk.util.Json;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Anthropic Messages API streaming adapter, ported from pi-ai's {@code api/anthropic-messages.js}.
 *
 * <p>Specced subset: prompt caching via {@code cache_control} on the last message/tool,
 * extended thinking (budget tokens), tool use with streamed JSON argument accumulation,
 * and Anthropic's SSE event protocol mapped onto pi's assistant-message events.</p>
 */
public final class AnthropicApi implements StreamFn {

    /** pi-compatible default thinking budgets per level (tokens). */
    private static final Map<ThinkingLevel, Integer> DEFAULT_THINKING_BUDGETS = Map.of(
            ThinkingLevel.MINIMAL, 1024,
            ThinkingLevel.LOW, 4096,
            ThinkingLevel.MEDIUM, 8192,
            ThinkingLevel.HIGH, 16384,
            ThinkingLevel.XHIGH, 24576,
            ThinkingLevel.MAX, 32768);

    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "pi-anthropic-stream");
        thread.setDaemon(true);
        return thread;
    });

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
            String apiKey = options.apiKey;
            if (apiKey == null || apiKey.isBlank()) {
                apiKey = welsione.pi.sdk.ai.Credentials.resolve(model.provider, null, options.env);
            }
            if ((apiKey == null || apiKey.isBlank()) && (model.headers == null || !model.headers.containsKey("Authorization"))) {
                throw new IllegalStateException("No API key for provider " + model.provider
                        + ". Set " + String.join(" or ", welsione.pi.sdk.ai.Credentials.envVarNames(model.provider))
                        + " or configure ~/.pi/agent/auth.json");
            }

            ObjectNode params = buildParams(model, context, options);
            Object overridden = welsione.pi.sdk.ai.ProviderHooks.payload(options, model, params);
            if (overridden instanceof JsonNode node && node.isObject()) {
                params = (ObjectNode) node;
                params.put("stream", true);
            }

            Map<String, String> headers = welsione.pi.sdk.ai.ProviderHooks.headers(options, model,
                    buildHeaders(model, apiKey, options));
            String url = model.baseUrl.replaceAll("/+$", "") + "/v1/messages";

            stream.push(new AssistantMessageEvent.Start(output));
            consumeSse(model, url, params, headers, output, stream, signal, options.timeoutMs, options);

            if (signal != null && signal.isCancelled()) {
                throw new CancellationToken.CancelledException("Request was aborted");
            }
            if (output.stopReason == StopReason.PENDING) {
                throw new IllegalStateException("Anthropic stream ended without a stop reason");
            }
            if (output.stopReason == StopReason.ABORTED || output.stopReason == StopReason.ERROR) {
                throw new IllegalStateException(output.errorMessage == null ? "An unknown error occurred" : output.errorMessage);
            }
            stream.push(new AssistantMessageEvent.Done(output.stopReason, output));
            stream.end(output);
        } catch (Exception error) {
            output.stopReason = options.signal != null && options.signal.isCancelled() ? StopReason.ABORTED : StopReason.ERROR;
            output.errorMessage = rootMessage(error);
            stream.push(new AssistantMessageEvent.Error(output.stopReason, output));
            stream.end(output);
        }
    }

    // ---- request construction ----

    ObjectNode buildParams(Model model, List<Message> context, StreamOptions options) {
        ObjectNode params = Json.MAPPER.createObjectNode();
        params.put("model", model.id);
        params.put("stream", true);

        // System prompt: replayed leading system message (mid-conversation system messages collapse).
        List<Message> collapsed = Transcript.collapseSystemMessages(context);
        Message.SystemMessage system = Transcript.getInitialSystemMessage(collapsed);
        if (system != null) {
            String systemText = Transcript.getSystemMessageText(system);
            if (!systemText.isEmpty()) {
                params.put("system", systemText);
            }
        }

        // Thinking config.
        ThinkingLevel thinkingLevel = options.reasoning == null ? ThinkingLevel.OFF : options.reasoning;
        if (thinkingLevel != ThinkingLevel.OFF && model.reasoning) {
            int budget = thinkingBudget(options, thinkingLevel);
            int maxTokens = resolveMaxTokens(model, options);
            budget = Math.min(budget, Math.max(0, maxTokens - 1024));
            ObjectNode thinking = params.putObject("thinking");
            thinking.put("type", "enabled");
            thinking.put("budget_tokens", budget);
            if (model.maxTokens > 0) {
                params.put("max_tokens", Math.max(maxTokens, budget + 1024));
            } else {
                params.put("max_tokens", maxTokens);
            }
        } else {
            params.put("max_tokens", resolveMaxTokens(model, options));
        }

        if (options.temperature != null && thinkingLevel == ThinkingLevel.OFF) {
            params.put("temperature", options.temperature);
        }
        if (model.samplingParams != null) {
            for (Map.Entry<String, Object> entry : model.samplingParams.entrySet()) {
                params.set(entry.getKey(), Json.MAPPER.valueToTree(entry.getValue()));
            }
        }

        // Tools (with prompt-cache breakpoint on the last declaration).
        List<Tool> tools = Transcript.getCurrentTools(collapsed);
        if (!tools.isEmpty()) {
            ArrayNode toolsNode = params.putArray("tools");
            for (Tool tool : tools) {
                ObjectNode toolNode = toolsNode.addObject();
                toolNode.put("name", tool.name);
                if (tool.description != null) {
                    toolNode.put("description", tool.description);
                }
                toolNode.set("input_schema", tool.parameters == null ? Json.MAPPER.createObjectNode() : tool.parameters);
            }
            applyCacheControl(toolsNode.get(toolsNode.size() - 1), options);
        }
        if ("none".equals(options.toolChoice)) {
            ObjectNode toolChoice = params.putObject("tool_choice");
            toolChoice.put("type", "none");
        } else if ("auto".equals(options.toolChoice) && !tools.isEmpty()) {
            params.putObject("tool_choice").put("type", "auto");
        }

        // Messages, with a cache breakpoint on the last content block.
        ArrayNode messages = params.putArray("messages");
        buildMessages(collapsed, messages, options);
        if (messages.size() > 0) {
            JsonNode last = messages.get(messages.size() - 1);
            JsonNode content = last.get("content");
            if (content != null && content.isArray() && content.size() > 0) {
                applyCacheControl(content.get(content.size() - 1), options);
            }
        }
        return params;
    }

    private int resolveMaxTokens(Model model, StreamOptions options) {
        if (options.maxTokens != null && options.maxTokens > 0) {
            return options.maxTokens;
        }
        return model.maxTokens > 0 ? model.maxTokens : 8192;
    }

    private int thinkingBudget(StreamOptions options, ThinkingLevel level) {
        if (options.thinkingBudgets != null && options.thinkingBudgets.containsKey(level)) {
            return options.thinkingBudgets.get(level);
        }
        return DEFAULT_THINKING_BUDGETS.getOrDefault(level, 8192);
    }

    private void buildMessages(List<Message> messages, ArrayNode out, StreamOptions options) {
        String cacheRetention = options.cacheRetention == null ? "short" : options.cacheRetention;
        boolean noCache = "none".equals(cacheRetention);
        for (Message message : messages) {
            if (message instanceof Message.SystemMessage) {
                // System messages are carried by the top-level `system` field.
                continue;
            }
            if (message instanceof Message.UserMessage user) {
                ArrayNode content = out.addObject().put("role", "user").putArray("content");
                appendUserContent(user.content, content);
                continue;
            }
            if (message instanceof Message.AssistantMessage assistant) {
                ObjectNode node = out.addObject();
                node.put("role", "assistant");
                ArrayNode content = node.putArray("content");
                for (Content block : assistant.content == null ? List.<Content>of() : assistant.content) {
                    if (block instanceof Content.TextContent text) {
                        content.addObject().put("type", "text").put("text", text.text == null ? "" : text.text);
                    } else if (block instanceof Content.ThinkingContent thinking) {
                        ObjectNode blockNode = content.addObject();
                        blockNode.put("type", "thinking");
                        blockNode.put("thinking", thinking.thinking == null ? "" : thinking.thinking);
                        if (thinking.thinkingSignature != null) {
                            blockNode.put("signature", thinking.thinkingSignature);
                        }
                        if (Boolean.TRUE.equals(thinking.redacted)) {
                            blockNode.put("redacted", true);
                        }
                    } else if (block instanceof Content.ToolCall call) {
                        ObjectNode blockNode = content.addObject();
                        blockNode.put("type", "tool_use");
                        blockNode.put("id", call.id);
                        blockNode.put("name", call.name);
                        blockNode.set("input", call.arguments == null ? Json.MAPPER.createObjectNode() : call.arguments);
                    }
                }
                continue;
            }
            if (message instanceof Message.ToolResultMessage result) {
                // Merge consecutive tool results into one user message (Anthropic requirement).
                ArrayNode content = out.size() > 0 && "user".equals(out.get(out.size() - 1).path("role").asText())
                        ? (ArrayNode) out.get(out.size() - 1).get("content")
                        : out.addObject().put("role", "user").putArray("content");
                ObjectNode block = content.addObject();
                block.put("type", "tool_result");
                block.put("tool_use_id", result.toolCallId);
                ArrayNode blockContent = block.putArray("content");
                for (Content part : result.content == null ? List.<Content>of() : result.content) {
                    if (part instanceof Content.TextContent text) {
                        blockContent.addObject().put("type", "text").put("text", text.text == null ? "" : text.text);
                    } else if (part instanceof Content.ImageContent image) {
                        ObjectNode source = blockContent.addObject().put("type", "image").putObject("source");
                        source.put("type", "base64");
                        source.put("media_type", image.mimeType);
                        source.put("data", image.data);
                    }
                }
                if (result.isError) {
                    block.put("is_error", true);
                }
                continue;
            }
        }
    }

    private void appendUserContent(Object content, ArrayNode out) {
        if (content instanceof String s) {
            out.addObject().put("type", "text").put("text", s);
            return;
        }
        if (content instanceof List<?> list) {
            for (Object part : list) {
                if (part instanceof Content.TextContent text) {
                    out.addObject().put("type", "text").put("text", text.text == null ? "" : text.text);
                } else if (part instanceof Content.ImageContent image) {
                    ObjectNode source = out.addObject().put("type", "image").putObject("source");
                    source.put("type", "base64");
                    source.put("media_type", image.mimeType);
                    source.put("data", image.data);
                }
            }
        }
    }

    private void applyCacheControl(JsonNode node, StreamOptions options) {
        String retention = options.cacheRetention == null ? "short" : options.cacheRetention;
        if ("none".equals(retention) || !(node instanceof ObjectNode object)) {
            return;
        }
        ObjectNode cacheControl = object.putObject("cache_control");
        cacheControl.put("type", "ephemeral");
        if ("long".equals(retention)) {
            cacheControl.put("ttl", "1h");
        }
    }

    private Map<String, String> buildHeaders(Model model, String apiKey, StreamOptions options) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("content-type", "application/json");
        headers.put("anthropic-version", "2023-06-01");
        headers.put("user-agent", "pi-java-sdk/0.1.0");
        if (apiKey != null && apiKey.startsWith("sk-ant-oat")) {
            headers.put("authorization", "Bearer " + apiKey);
        } else if (apiKey != null) {
            headers.put("x-api-key", apiKey);
        }
        if (model.headers != null) {
            headers.putAll(model.headers);
        }
        if (options.headers != null) {
            headers.putAll(options.headers);
        }
        if (options.sessionId != null) {
            headers.put("x-session-affinity", options.sessionId);
        }
        return headers;
    }



    // ---- SSE consumption ----

    private void consumeSse(Model model, String url, ObjectNode params, Map<String, String> headers,
                            Message.AssistantMessage output, AssistantMessageEventStream stream,
                            CancellationToken signal, Long timeoutMs, StreamOptions options) throws Exception {
        Map<Integer, OpenBlock> openBlocks = new LinkedHashMap<>();
        boolean[] saw = new boolean[2]; // [0] message_start, [1] message_stop
        PiHttp.sse(url, params, headers, signal, timeoutMs, sse -> {
            if ("error".equals(sse.event())) {
                throw new IllegalStateException(sse.data());
            }
            if (sse.data() == null || sse.data().isBlank()) {
                return;
            }
            JsonNode event = Json.parse(sse.data());
            welsione.pi.sdk.ai.ProviderHooks.streamEvent(options, model, event);
            String type = event.path("type").asText();
            if (type.isEmpty()) {
                return;
            }
            if ("message_start".equals(type)) {
                saw[0] = true;
                handleStart(model, event, output);
            } else if ("content_block_start".equals(type)) {
                handleBlockStart(event, output, openBlocks, stream);
            } else if ("content_block_delta".equals(type)) {
                handleDelta(event, output, openBlocks, stream);
            } else if ("content_block_stop".equals(type)) {
                handleBlockStop(event, output, openBlocks, stream);
            } else if ("message_delta".equals(type)) {
                handleStop(model, event, output);
            } else if ("message_stop".equals(type)) {
                saw[1] = true;
            }
            // "ping" and unknown events are ignored.
        }, (status, responseHeaders) -> welsione.pi.sdk.ai.ProviderHooks.response(options, model, status, responseHeaders));
        if (saw[0] && !saw[1]) {
            throw new IllegalStateException("Anthropic stream ended before message_stop");
        }
    }

    private void handleStart(Model model, JsonNode event, Message.AssistantMessage output) {
        output.responseId = event.path("message").path("id").asText(null);
        String responseModel = event.path("message").path("model").asText(null);
        if (responseModel != null && !responseModel.equals(model.id)) {
            output.responseModel = responseModel;
        }
        JsonNode usage = event.path("message").path("usage");
        output.usage.input = usage.path("input_tokens").asLong(0);
        output.usage.output = usage.path("output_tokens").asLong(0);
        output.usage.cacheRead = usage.path("cache_read_input_tokens").asLong(0);
        output.usage.cacheWrite = usage.path("cache_creation_input_tokens").asLong(0);
        output.usage.cacheWrite1h = usage.path("cache_creation").has("ephemeral_1h_input_tokens")
                ? usage.path("cache_creation").get("ephemeral_1h_input_tokens").asLong() : null;
        output.usage.recomputeTotal();
        applyCost(model, output);
    }

    private void handleBlockStart(JsonNode event, Message.AssistantMessage output,
                                  Map<Integer, OpenBlock> openBlocks, AssistantMessageEventStream stream) {
        JsonNode block = event.path("content_block");
        int index = event.path("index").asInt();
        String type = block.path("type").asText();
        if ("text".equals(type)) {
            output.content.add(new Content.TextContent(block.path("text").asText("")));
            openBlocks.put(index, new OpenBlock(output.content.size() - 1));
            stream.push(new AssistantMessageEvent.TextStart(output.content.size() - 1, output));
        } else if ("thinking".equals(type)) {
            output.content.add(new Content.ThinkingContent(block.path("thinking").asText("")));
            openBlocks.put(index, new OpenBlock(output.content.size() - 1));
            stream.push(new AssistantMessageEvent.ThinkingStart(output.content.size() - 1, output));
        } else if ("redacted_thinking".equals(type)) {
            Content.ThinkingContent thinking = new Content.ThinkingContent("[Reasoning redacted]");
            thinking.thinkingSignature = block.path("data").asText(null);
            thinking.redacted = true;
            output.content.add(thinking);
            openBlocks.put(index, new OpenBlock(output.content.size() - 1));
            stream.push(new AssistantMessageEvent.ThinkingStart(output.content.size() - 1, output));
        } else if ("tool_use".equals(type)) {
            Content.ToolCall call = new Content.ToolCall(block.path("id").asText(null), block.path("name").asText(null), null);
            output.content.add(call);
            openBlocks.put(index, new OpenBlock(output.content.size() - 1, new StringBuilder()));
            stream.push(new AssistantMessageEvent.ToolcallStart(output.content.size() - 1, output));
        }
    }

    private void handleDelta(JsonNode event, Message.AssistantMessage output,
                             Map<Integer, OpenBlock> openBlocks, AssistantMessageEventStream stream) {
        OpenBlock open = openBlocks.get(event.path("index").asInt());
        if (open == null) {
            return;
        }
        Content block = output.content.get(open.contentIndex);
        JsonNode delta = event.path("delta");
        String deltaType = delta.path("type").asText();
        if ("text_delta".equals(deltaType) && block instanceof Content.TextContent text) {
            String piece = delta.path("text").asText("");
            text.text = (text.text == null ? "" : text.text) + piece;
            stream.push(new AssistantMessageEvent.TextDelta(open.contentIndex, piece, output));
        } else if ("thinking_delta".equals(deltaType) && block instanceof Content.ThinkingContent thinking) {
            String piece = delta.path("thinking").asText("");
            thinking.thinking = (thinking.thinking == null ? "" : thinking.thinking) + piece;
            stream.push(new AssistantMessageEvent.ThinkingDelta(open.contentIndex, piece, output));
        } else if ("input_json_delta".equals(deltaType) && block instanceof Content.ToolCall && open.argumentBuffer != null) {
            String piece = delta.path("partial_json").asText("");
            open.argumentBuffer.append(piece);
            stream.push(new AssistantMessageEvent.ToolcallDelta(open.contentIndex, piece, output));
        } else if ("signature_delta".equals(deltaType) && block instanceof Content.ThinkingContent thinking) {
            thinking.thinkingSignature = (thinking.thinkingSignature == null ? "" : thinking.thinkingSignature)
                    + delta.path("signature").asText("");
        }
    }

    private void handleBlockStop(JsonNode event, Message.AssistantMessage output,
                                 Map<Integer, OpenBlock> openBlocks, AssistantMessageEventStream stream) {
        OpenBlock open = openBlocks.remove(event.path("index").asInt());
        if (open == null || open.contentIndex >= output.content.size()) {
            return;
        }
        Content block = output.content.get(open.contentIndex);
        if (block instanceof Content.TextContent text) {
            stream.push(new AssistantMessageEvent.TextEnd(open.contentIndex, text.text == null ? "" : text.text, output));
        } else if (block instanceof Content.ThinkingContent thinking) {
            stream.push(new AssistantMessageEvent.ThinkingEnd(open.contentIndex, thinking.thinking == null ? "" : thinking.thinking, output));
        } else if (block instanceof Content.ToolCall call && open.argumentBuffer != null) {
            welsione.pi.sdk.ai.ToolCallJson.finalizeArguments(call, open.argumentBuffer.toString());
            stream.push(new AssistantMessageEvent.ToolcallEnd(open.contentIndex, call, output));
        }
    }

    private void handleStop(Model model, JsonNode event, Message.AssistantMessage output) {
        JsonNode delta = event.path("delta");
        String stopReason = delta.path("stop_reason").asText(null);
        if (stopReason != null) {
            output.rawStopReason = stopReason;
            switch (stopReason) {
                case "end_turn" -> output.stopReason = StopReason.STOP;
                case "max_tokens" -> output.stopReason = StopReason.LENGTH;
                case "tool_use" -> output.stopReason = StopReason.TOOL_USE;
                case "refusal" -> {
                    output.stopReason = StopReason.ERROR;
                    output.errorMessage = "The model declined to fulfill the request";
                }
                case "pause_turn" -> output.stopReason = StopReason.STOP;
                default -> output.stopReason = StopReason.STOP;
            }
        }
        JsonNode usage = event.path("usage");
        if (!usage.isMissingNode() && !usage.isNull()) {
            if (usage.has("input_tokens") && !usage.get("input_tokens").isNull()) {
                output.usage.input = usage.get("input_tokens").asLong();
            }
            if (usage.has("output_tokens") && !usage.get("output_tokens").isNull()) {
                output.usage.output = usage.get("output_tokens").asLong();
            }
            if (usage.has("cache_read_input_tokens") && !usage.get("cache_read_input_tokens").isNull()) {
                output.usage.cacheRead = usage.get("cache_read_input_tokens").asLong();
            }
            if (usage.has("cache_creation_input_tokens") && !usage.get("cache_creation_input_tokens").isNull()) {
                output.usage.cacheWrite = usage.get("cache_creation_input_tokens").asLong();
            }
            JsonNode thinkingTokens = usage.path("output_tokens_details").path("thinking_tokens");
            if (!thinkingTokens.isMissingNode()) {
                output.usage.reasoning = thinkingTokens.asLong();
            }
        }
        output.usage.recomputeTotal();
        applyCost(model, output);
    }

    /** Catalog-derived cost estimate (pi's {@code calculateCost}, flat-rate variant). */
    static void applyCost(Model model, Message.AssistantMessage output) {
        Usage usage = output.usage;
        Model.ModelCost rates = model.cost;
        usage.cost.input = usage.input / 1_000_000.0 * rates.input;
        usage.cost.output = usage.output / 1_000_000.0 * rates.output;
        usage.cost.cacheRead = usage.cacheRead / 1_000_000.0 * rates.cacheRead;
        usage.cost.cacheWrite = usage.cacheWrite / 1_000_000.0 * rates.cacheWrite;
        usage.cost.total = usage.cost.input + usage.cost.output + usage.cost.cacheRead + usage.cost.cacheWrite;
    }

    private static String rootMessage(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null && current.getMessage() != null && current.getMessage().contains("Caused by")) {
            current = current.getCause();
        }
        return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
    }

    /** Per-block streaming state, kept off the content blocks so it never reaches partials. */
    private static final class OpenBlock {
        final int contentIndex;
        final StringBuilder argumentBuffer;

        OpenBlock(int contentIndex) {
            this(contentIndex, null);
        }

        OpenBlock(int contentIndex, StringBuilder argumentBuffer) {
            this.contentIndex = contentIndex;
            this.argumentBuffer = argumentBuffer;
        }
    }
}