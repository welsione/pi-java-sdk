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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * OpenAI-compatible Chat Completions streaming adapter, ported from pi-ai's
 * {@code api/openai-completions.js}.
 *
 * <p>Works with OpenAI, DeepSeek, and any OpenAI-compatible server (vLLM, SGLang,
 * OpenRouter, local models). Supports tool calls with streamed argument accumulation,
 * {@code reasoning_content}/{@code reasoning} thinking deltas, usage accounting, and
 * OpenAI's {@code reasoning_effort} / {@code max_completion_tokens} conventions for
 * reasoning models.</p>
 */
public final class OpenAiCompletionsApi implements StreamFn {

    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "pi-openai-stream");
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
            if (apiKey == null || apiKey.isBlank()) {
                throw new IllegalStateException("No API key for provider " + model.provider
                        + ". Set " + String.join(" or ", welsione.pi.sdk.ai.Credentials.envVarNames(model.provider))
                        + " or configure ~/.pi/agent/auth.json");
            }

            ObjectNode params = buildParams(model, context, options);
            Object overriddenPayload = welsione.pi.sdk.ai.ProviderHooks.payload(options, model, params);
            if (overriddenPayload instanceof JsonNode node && node.isObject()) params = (ObjectNode) node;
            Map<String, String> headers = welsione.pi.sdk.ai.ProviderHooks.headers(options, model,
                    buildHeaders(model, apiKey, options));
            String url = model.baseUrl.replaceAll("/+$", "") + "/chat/completions";

            stream.push(new AssistantMessageEvent.Start(output));
            Map<Integer, OpenToolCall> openToolCalls = new LinkedHashMap<>();
            consumeSse(model, url, params, headers, output, stream, signal, options.timeoutMs, openToolCalls, options);
            finalizeOpenToolCalls(output, openToolCalls);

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

    // ---- request construction ----

    ObjectNode buildParams(Model model, List<Message> context, StreamOptions options) {
        ObjectNode params = Json.MAPPER.createObjectNode();
        params.put("model", model.id);
        params.put("stream", true);
        ObjectNode streamOptions = params.putObject("stream_options");
        streamOptions.put("include_usage", true);

        List<Message> collapsed = Transcript.collapseSystemMessages(context);

        // System prompt as a leading system message.
        Message.SystemMessage system = Transcript.getInitialSystemMessage(collapsed);
        if (system != null) {
            String systemText = Transcript.getSystemMessageText(system);
            if (!systemText.isEmpty()) {
                params.putArray("messages").addObject().put("role", "system").put("content", systemText);
            }
        }

        ThinkingLevel thinkingLevel = options.reasoning == null ? ThinkingLevel.OFF : options.reasoning;
        int maxTokens = options.maxTokens != null && options.maxTokens > 0 ? options.maxTokens
                : (model.maxTokens > 0 ? model.maxTokens : 8192);
        boolean reasoningModel = thinkingLevel != ThinkingLevel.OFF && model.reasoning;
        if (reasoningModel && isOpenAiReasoningModel(model)) {
            // OpenAI reasoning models require max_completion_tokens and take reasoning_effort.
            params.put("max_completion_tokens", maxTokens);
            params.put("reasoning_effort", mapReasoningEffort(thinkingLevel));
        } else {
            params.put("max_tokens", maxTokens);
        }
        if (options.temperature != null) {
            params.put("temperature", options.temperature);
        }
        if (model.samplingParams != null) {
            for (Map.Entry<String, Object> entry : model.samplingParams.entrySet()) {
                params.set(entry.getKey(), Json.MAPPER.valueToTree(entry.getValue()));
            }
        }

        List<Tool> tools = Transcript.getCurrentTools(collapsed);
        if (!tools.isEmpty()) {
            ArrayNode toolsNode = params.putArray("tools");
            for (Tool tool : tools) {
                ObjectNode toolNode = toolsNode.addObject();
                toolNode.put("type", "function");
                ObjectNode function = toolNode.putObject("function");
                function.put("name", tool.name);
                if (tool.description != null) {
                    function.put("description", tool.description);
                }
                function.set("parameters", tool.parameters == null ? Json.MAPPER.createObjectNode() : tool.parameters);
            }
            if ("none".equals(options.toolChoice)) {
                params.put("tool_choice", "none");
            } else {
                params.put("tool_choice", "auto");
            }
        }

        ArrayNode messages = params.withArray("messages");
        for (Message message : collapsed) {
            if (message instanceof Message.SystemMessage) {
                continue; // Already handled above.
            }
            convertMessage(message, messages);
        }
        return params;
    }

    private boolean isOpenAiReasoningModel(Model model) {
        return "openai".equals(model.provider);
    }

    /** Map pi thinking levels to OpenAI {@code reasoning_effort} values. */
    static String mapReasoningEffort(ThinkingLevel level) {
        return switch (level) {
            case MINIMAL, LOW -> "low";
            case MEDIUM -> "medium";
            case HIGH, XHIGH, MAX -> "high";
            case OFF -> "low";
        };
    }

    private void convertMessage(Message message, ArrayNode messages) {
        if (message instanceof Message.UserMessage user) {
            ObjectNode node = messages.addObject();
            node.put("role", "user");
            Object content = user.content;
            if (content instanceof String s) {
                node.put("content", s);
            } else if (content instanceof List<?> list) {
                ArrayNode parts = node.putArray("content");
                for (Object part : list) {
                    if (part instanceof Content.TextContent text) {
                        parts.addObject().put("type", "text").put("text", text.text == null ? "" : text.text);
                    } else if (part instanceof Content.ImageContent image) {
                        String url = "data:" + image.mimeType + ";base64," + image.data;
                        parts.addObject().put("type", "image_url").putObject("image_url").put("url", url);
                    }
                }
            }
            return;
        }
        if (message instanceof Message.AssistantMessage assistant) {
            ObjectNode node = messages.addObject();
            node.put("role", "assistant");
            String text = Content.contentText(assistant.content == null ? List.<Content>of() : assistant.content, "");
            // Only text is sent back; thinking blocks are provider-private and tool calls go in tool_calls.
            node.put("content", text.isEmpty() ? null : text);
            List<Content.ToolCall> calls = assistant.toolCalls();
            if (!calls.isEmpty()) {
                ArrayNode toolCalls = node.putArray("tool_calls");
                for (Content.ToolCall call : calls) {
                    ObjectNode toolCall = toolCalls.addObject();
                    toolCall.put("id", call.id);
                    toolCall.put("type", "function");
                    ObjectNode function = toolCall.putObject("function");
                    function.put("name", call.name);
                    function.put("arguments", call.arguments == null ? "{}" : call.arguments.toString());
                }
            }
            return;
        }
        if (message instanceof Message.ToolResultMessage result) {
            ObjectNode node = messages.addObject();
            node.put("role", "tool");
            node.put("tool_call_id", result.toolCallId);
            String text = Content.contentText(result.content);
            node.put("content", text);
        }
    }

    private Map<String, String> buildHeaders(Model model, String apiKey, StreamOptions options) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("content-type", "application/json");
        headers.put("authorization", "Bearer " + apiKey);
        headers.put("user-agent", "pi-java-sdk/0.1.0");
        if (model.headers != null) {
            headers.putAll(model.headers);
        }
        if (options.headers != null) {
            headers.putAll(options.headers);
        }
        return headers;
    }

    // ---- SSE consumption ----

    private void consumeSse(Model model, String url, ObjectNode params, Map<String, String> headers,
                            Message.AssistantMessage output, AssistantMessageEventStream stream,
                            CancellationToken signal, Long timeoutMs,
                            Map<Integer, OpenToolCall> openToolCalls, StreamOptions options) throws Exception {
        PiHttp.sse(url, params, headers, signal, timeoutMs, sse -> {
            if (sse.data() == null || sse.data().isBlank()) {
                return;
            }
            if ("[DONE]".equals(sse.data().trim())) {
                return;
            }
            JsonNode chunk = Json.parse(sse.data());
            welsione.pi.sdk.ai.ProviderHooks.streamEvent(options, model, chunk);
            handleChunk(model, chunk, output, stream, openToolCalls);
        }, (status, responseHeaders) -> welsione.pi.sdk.ai.ProviderHooks.response(options, model, status, responseHeaders));
    }

    private void handleChunk(Model model, JsonNode chunk, Message.AssistantMessage output,
                             AssistantMessageEventStream stream, Map<Integer, OpenToolCall> openToolCalls) {
        // Usage arrives in a final chunk with empty choices when stream_options.include_usage is set.
        JsonNode usage = chunk.get("usage");
        if (usage != null && !usage.isNull()) {
            parseUsage(model, usage, output);
        }
        JsonNode choices = chunk.path("choices");
        if (!choices.isArray() || choices.size() == 0) {
            return;
        }
        JsonNode choice = choices.get(0);
        JsonNode delta = choice.path("delta");
        if (!delta.isMissingNode() && !delta.isNull()) {
            applyDelta(delta, output, stream, openToolCalls);
        }
        String finishReason = choice.path("finish_reason").asText(null);
        if (finishReason != null) {
            output.rawStopReason = finishReason;
            output.stopReason = mapStopReason(finishReason);
            // Finalize any tool calls still accumulating when the turn ends.
            if (!openToolCalls.isEmpty()) {
                finalizeOpenToolCalls(output, openToolCalls);
            }
        }
    }

    private void applyDelta(JsonNode delta, Message.AssistantMessage output, AssistantMessageEventStream stream,
                            Map<Integer, OpenToolCall> openToolCalls) {
        // Thinking deltas: deepseek sends reasoning_content, some gateways send reasoning.
        String reasoningPiece = firstText(delta, "reasoning_content", "reasoning");
        if (reasoningPiece != null && !reasoningPiece.isEmpty()) {
            Content.ThinkingContent lastThinking = lastBlockOfType(output, Content.ThinkingContent.class);
            if (lastThinking == null) {
                output.content.add(new Content.ThinkingContent(reasoningPiece));
                stream.push(new AssistantMessageEvent.ThinkingStart(output.content.size() - 1, output));
            } else {
                int index = output.content.indexOf(lastThinking);
                lastThinking.thinking = (lastThinking.thinking == null ? "" : lastThinking.thinking) + reasoningPiece;
                stream.push(new AssistantMessageEvent.ThinkingDelta(index, reasoningPiece, output));
            }
        }
        // Text deltas.
        String textPiece = delta.path("content").isTextual() ? delta.get("content").asText() : null;
        if (textPiece != null && !textPiece.isEmpty()) {
            Content.TextContent lastText = lastTextBlock(output);
            if (lastText == null) {
                output.content.add(new Content.TextContent(textPiece));
                stream.push(new AssistantMessageEvent.TextStart(output.content.size() - 1, output));
            } else {
                int index = output.content.indexOf(lastText);
                lastText.text = (lastText.text == null ? "" : lastText.text) + textPiece;
                stream.push(new AssistantMessageEvent.TextDelta(index, textPiece, output));
            }
        }
        // Tool call deltas.
        JsonNode toolCalls = delta.get("tool_calls");
        if (toolCalls != null && toolCalls.isArray()) {
            Map<Integer, OpenToolCall> open = openToolCalls;
            for (JsonNode toolCall : toolCalls) {
                int index = toolCall.path("index").asInt(0);
                OpenToolCall existing = open.get(index);
                if (existing == null) {
                    Content.ToolCall call = new Content.ToolCall();
                    call.id = toolCall.path("id").asText(null);
                    call.name = toolCall.path("function").path("name").asText(null);
                    output.content.add(call);
                    existing = new OpenToolCall(output.content.size() - 1, new StringBuilder());
                    open.put(index, existing);
                    stream.push(new AssistantMessageEvent.ToolcallStart(output.content.size() - 1, output));
                }
                String id = toolCall.path("id").asText(null);
                if (id != null && existing.content(output).id == null) {
                    existing.content(output).id = id;
                }
                String name = toolCall.path("function").path("name").asText(null);
                if (name != null && (existing.content(output).name == null || existing.content(output).name.isEmpty())) {
                    existing.content(output).name = name;
                }
                String arguments = toolCall.path("function").path("arguments").asText(null);
                if (arguments != null) {
                    existing.argumentBuffer.append(arguments);
                    stream.push(new AssistantMessageEvent.ToolcallDelta(existing.contentIndex, arguments, output));
                }
            }
        }
    }

    private void finalizeOpenToolCalls(Message.AssistantMessage output, Map<Integer, OpenToolCall> open) {
        for (OpenToolCall entry : open.values()) {
            if (entry.contentIndex < output.content.size() && output.content.get(entry.contentIndex) instanceof Content.ToolCall call) {
                welsione.pi.sdk.ai.ToolCallJson.finalizeArguments(call, entry.argumentBuffer.toString());
            }
        }
        open.clear();
    }

    private void parseUsage(Model model, JsonNode usage, Message.AssistantMessage output) {
        output.usage.input = usage.path("prompt_tokens").asLong(output.usage.input);
        output.usage.output = usage.path("completion_tokens").asLong(output.usage.output);
        output.usage.cacheRead = usage.path("prompt_tokens_details").path("cached_tokens").asLong(output.usage.cacheRead);
        JsonNode completionDetails = usage.path("completion_tokens_details");
        if (completionDetails.has("reasoning_tokens")) {
            output.usage.reasoning = completionDetails.get("reasoning_tokens").asLong();
        }
        output.usage.recomputeTotal();
        AnthropicApi.applyCost(model, output);
    }

    static StopReason mapStopReason(String finishReason) {
        return switch (finishReason) {
            case "stop" -> StopReason.STOP;
            case "length" -> StopReason.LENGTH;
            case "tool_calls", "tool_use" -> StopReason.TOOL_USE;
            case "content_filter" -> StopReason.ERROR;
            default -> StopReason.STOP;
        };
    }

    private static String firstText(JsonNode node, String... fields) {
        for (String field : fields) {
            JsonNode value = node.get(field);
            if (value != null && value.isTextual()) {
                return value.asText();
            }
        }
        return null;
    }

    private static Content.TextContent lastTextBlock(Message.AssistantMessage output) {
        for (int i = output.content.size() - 1; i >= 0; i--) {
            Content block = output.content.get(i);
            if (block instanceof Content.TextContent) {
                return (Content.TextContent) block;
            }
            if (block instanceof Content.ToolCall || block instanceof Content.ThinkingContent) {
                // A different block type ended the text run.
                return null;
            }
        }
        return null;
    }

    private static <T extends Content> T lastBlockOfType(Message.AssistantMessage output, Class<T> type) {
        for (int i = output.content.size() - 1; i >= 0; i--) {
            Content block = output.content.get(i);
            if (type.isInstance(block)) {
                return type.cast(block);
            }
            if (block instanceof Content.TextContent || block instanceof Content.ToolCall) {
                return null;
            }
        }
        return null;
    }

    /** Accumulating tool call: content index plus raw argument JSON fragments. */
    private static final class OpenToolCall {
        final int contentIndex;
        final StringBuilder argumentBuffer;

        OpenToolCall(int contentIndex, StringBuilder argumentBuffer) {
            this.contentIndex = contentIndex;
            this.argumentBuffer = argumentBuffer;
        }

        Content.ToolCall content(Message.AssistantMessage output) {
            return (Content.ToolCall) output.content.get(contentIndex);
        }
    }
}