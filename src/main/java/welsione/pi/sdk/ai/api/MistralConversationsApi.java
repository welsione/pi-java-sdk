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
import welsione.pi.sdk.ai.ToolCallJson;
import welsione.pi.sdk.ai.Transcript;
import welsione.pi.sdk.util.CancellationToken;
import welsione.pi.sdk.util.Json;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.CRC32;

/**
 * Mistral native Chat Completions adapter, ported from pi-ai's
 * {@code api/mistral-conversations.js}.
 */
public final class MistralConversationsApi implements StreamFn {

    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "pi-mistral-stream");
        thread.setDaemon(true);
        return thread;
    });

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
        try {
            String apiKey = options.apiKey;
            if (apiKey == null || apiKey.isBlank()) {
                apiKey = welsione.pi.sdk.ai.Credentials.resolve(model.provider, null, options.env);
            }
            if (apiKey == null || apiKey.isBlank()) {
                throw new IllegalStateException("No API key for provider: " + model.provider);
            }
            ObjectNode payload = buildChatPayload(model, context, options);
            Object overriddenPayload = welsione.pi.sdk.ai.ProviderHooks.payload(options, model, payload);
            if (overriddenPayload instanceof JsonNode node && node.isObject()) payload = (ObjectNode) node;
            Map<String, String> headers = welsione.pi.sdk.ai.ProviderHooks.headers(options, model,
                    buildHeaders(model, apiKey, options));
            String baseUrl = model.baseUrl.replaceAll("/+$", "");
            String url = baseUrl + "/v1/chat/completions";

            stream.push(new AssistantMessageEvent.Start(output));
            StreamState state = new StreamState(model, output, stream);
            PiHttp.sse(url, payload, headers, options.signal, options.timeoutMs, sse -> {
                if (sse.data() == null) {
                    return;
                }
                String data = sse.data().trim();
                if (data.isEmpty()) {
                    return;
                }
                if ("[DONE]".equals(data)) {
                    state.done = true;
                    return;
                }
                JsonNode parsed = Json.parse(data);
                welsione.pi.sdk.ai.ProviderHooks.streamEvent(options, model, parsed);
                state.handle(parsed);
            }, (status, responseHeaders) -> welsione.pi.sdk.ai.ProviderHooks.response(options, model, status, responseHeaders));
            state.finishBlocks();
            if (options.signal != null && options.signal.isCancelled()) {
                throw new CancellationToken.CancelledException("Request was aborted");
            }
            if (output.stopReason == StopReason.PENDING) {
                throw new IllegalStateException("Mistral stream ended without a finish reason");
            }
            if (output.stopReason == StopReason.ERROR || output.stopReason == StopReason.ABORTED) {
                throw new IllegalStateException(output.errorMessage == null ? "An unknown error occurred" : output.errorMessage);
            }
            stream.push(new AssistantMessageEvent.Done(output.stopReason, output));
            stream.end(output);
        } catch (Exception error) {
            output.stopReason = options.signal != null && options.signal.isCancelled()
                    ? StopReason.ABORTED : StopReason.ERROR;
            output.errorMessage = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
            stream.push(new AssistantMessageEvent.Error(output.stopReason, output));
            stream.end(output);
        }
    }

    private Map<String, String> buildHeaders(Model model, String apiKey, StreamOptions options) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("accept", "text/event-stream");
        headers.put("authorization", "Bearer " + apiKey);
        headers.put("content-type", "application/json");
        if (model.headers != null) applyHeaderOverrides(headers, model.headers);
        if (options.headers != null) applyHeaderOverrides(headers, options.headers);
        boolean hasAffinity = hasHeader(headers, "x-affinity");
        if (options.sessionId != null && !options.sessionId.isBlank()
                && !"none".equals(options.cacheRetention) && !hasAffinity) {
            headers.put("x-affinity", options.sessionId);
        }
        return headers;
    }

    private static void applyHeaderOverrides(Map<String, String> headers, Map<String, String> overrides) {
        for (Map.Entry<String, String> entry : overrides.entrySet()) {
            if (entry.getValue() == null) {
                headers.keySet().removeIf(key -> key.equalsIgnoreCase(entry.getKey()));
            } else {
                headers.put(entry.getKey(), entry.getValue());
            }
        }
    }

    private static boolean hasHeader(Map<String, String> headers, String target) {
        return headers.keySet().stream().anyMatch(key -> key.equalsIgnoreCase(target));
    }

    ObjectNode buildChatPayload(Model model, List<Message> context, StreamOptions options) {
        List<Message> collapsed = Transcript.collapseSystemMessages(context);
        boolean supportsImages = model.input != null && model.input.contains("image");
        ObjectNode payload = Json.MAPPER.createObjectNode();
        payload.put("model", model.id);
        payload.put("stream", true);
        ArrayNode messages = payload.putArray("messages");
        toChatMessages(collapsed, supportsImages, messages);

        List<Tool> tools = Transcript.getCurrentTools(collapsed);
        if (!tools.isEmpty()) {
            boolean supportsStrict = model.compat != null && Boolean.TRUE.equals(model.compat.get("supportsStrictMode"));
            ArrayNode toolsNode = payload.putArray("tools");
            for (Tool tool : tools) {
                ObjectNode toolNode = toolsNode.addObject();
                toolNode.put("type", "function");
                ObjectNode function = toolNode.putObject("function");
                function.put("name", tool.name);
                if (tool.description != null) function.put("description", tool.description);
                function.set("parameters", tool.parameters == null ? Json.MAPPER.createObjectNode() : tool.parameters);
                function.put("strict", false);
            }
        }
        if (options.temperature != null) payload.put("temperature", options.temperature);
        if (options.maxTokens != null) payload.put("max_tokens", options.maxTokens);
        if (options.toolChoice != null && !options.toolChoice.isBlank()) {
            String choice = options.toolChoice;
            if (List.of("auto", "none", "any", "required").contains(choice)) {
                payload.put("tool_choice", choice);
            } else {
                payload.putObject("tool_choice").put("type", "function").putObject("function").put("name", choice);
            }
        }
        ThinkingLevel level = options.reasoning == null ? ThinkingLevel.OFF : options.reasoning;
        if (model.reasoning) {
            if (model.thinkingLevelMap != null) {
                if (level == ThinkingLevel.OFF) {
                    String off = model.thinkingLevelMap.get("off");
                    if (off != null) payload.put("reasoning_effort", off);
                } else {
                    String mapped = model.thinkingLevelMap.get(level.wire());
                    payload.put("reasoning_effort", mapped == null ? "high" : mapped);
                }
            } else if (level != ThinkingLevel.OFF) {
                payload.put("prompt_mode", "reasoning");
            }
        }
        if (options.sessionId != null && !options.sessionId.isBlank()
                && !"none".equals(options.cacheRetention)) {
            payload.put("prompt_cache_key", options.sessionId);
        }
        return payload;
    }

    private void toChatMessages(List<Message> messages, boolean supportsImages, ArrayNode result) {
        int index = 0;
        for (Message message : messages) {
            boolean leading = index == 0;
            index++;
            if (message instanceof Message.SystemMessage system) {
                String text = Transcript.getSystemMessageText(system);
                if (text != null && !text.isEmpty()) {
                    result.addObject().put("role", "system").put("content", text);
                }
            } else if (message instanceof Message.UserMessage user) {
                if (user.content instanceof String s) {
                    result.addObject().put("role", "user").put("content", s);
                    continue;
                }
                boolean hadImages = false;
                ArrayNode content = Json.MAPPER.createArrayNode();
                if (user.content instanceof List<?> parts) {
                    for (Object part : parts) {
                        if (part instanceof Content.TextContent text) {
                            ObjectNode item = content.addObject();
                            item.put("type", "text");
                            item.put("text", text.text == null ? "" : text.text);
                        } else if (part instanceof Content.ImageContent image) {
                            hadImages = true;
                            if (supportsImages) {
                                ObjectNode item = content.addObject();
                                item.put("type", "image_url");
                                item.put("image_url", "data:" + image.mimeType + ";base64," + image.data);
                            }
                        }
                    }
                }
                if (content.size() > 0) {
                    ObjectNode node = result.addObject();
                    node.put("role", "user");
                    node.set("content", content);
                } else if (hadImages && !supportsImages) {
                    result.addObject().put("role", "user").put("content", "(image omitted: model does not support images)");
                }
            } else if (message instanceof Message.AssistantMessage assistant) {
                ArrayNode contentParts = Json.MAPPER.createArrayNode();
                ArrayNode toolCalls = Json.MAPPER.createArrayNode();
                for (Content block : assistant.content) {
                    if (block instanceof Content.TextContent text) {
                        if (text.text != null && !text.text.trim().isEmpty()) {
                            contentParts.addObject().put("type", "text").put("text", text.text);
                        }
                    } else if (block instanceof Content.ThinkingContent thinking) {
                        if (thinking.thinking != null && !thinking.thinking.trim().isEmpty()) {
                            ObjectNode part = contentParts.addObject();
                            part.put("type", "thinking");
                            part.putArray("thinking").addObject().put("type", "text").put("text", thinking.thinking);
                        }
                    } else if (block instanceof Content.ToolCall call) {
                        ObjectNode tc = toolCalls.addObject();
                        tc.put("id", call.id);
                        tc.put("type", "function");
                        ObjectNode function = tc.putObject("function");
                        function.put("name", call.name);
                        function.put("arguments", call.arguments == null ? "{}" : Json.stringify(call.arguments));
                        tc.put("index", 0);
                    }
                }
                if (contentParts.size() > 0 || toolCalls.size() > 0) {
                    ObjectNode node = result.addObject();
                    node.put("role", "assistant");
                    node.put("prefix", false);
                    if (contentParts.size() > 0) node.set("content", contentParts);
                    if (toolCalls.size() > 0) node.set("tool_calls", toolCalls);
                }
            } else if (message instanceof Message.ToolResultMessage toolResult) {
                ArrayNode toolContent = Json.MAPPER.createArrayNode();
                StringBuilder textBuilder = new StringBuilder();
                boolean hasImages = false;
                for (Content block : toolResult.content) {
                    if (block instanceof Content.TextContent text) {
                        if (textBuilder.length() > 0) textBuilder.append('\n');
                        textBuilder.append(text.text == null ? "" : text.text);
                    } else if (block instanceof Content.ImageContent) {
                        hasImages = true;
                    }
                }
                String text = buildToolResultText(textBuilder.toString(), hasImages, supportsImages, toolResult.isError);
                toolContent.addObject().put("type", "text").put("text", text);
                if (supportsImages) {
                    for (Content block : toolResult.content) {
                        if (block instanceof Content.ImageContent image) {
                            ObjectNode item = toolContent.addObject();
                            item.put("type", "image_url");
                            item.put("image_url", "data:" + image.mimeType + ";base64," + image.data);
                        }
                    }
                }
                ObjectNode node = result.addObject();
                node.put("role", "tool");
                node.put("tool_call_id", toolResult.toolCallId);
                node.put("name", toolResult.toolName);
                node.set("content", toolContent);
            }
        }
    }

    private static String buildToolResultText(String text, boolean hasImages, boolean supportsImages, boolean isError) {
        String trimmed = text.trim();
        String errorPrefix = isError ? "[tool error] " : "";
        if (!trimmed.isEmpty()) {
            String imageSuffix = hasImages && !supportsImages
                    ? "\n[tool image omitted: model does not support images]" : "";
            return errorPrefix + trimmed + imageSuffix;
        }
        if (hasImages) {
            if (supportsImages) {
                return isError ? "[tool error] (see attached image)" : "(see attached image)";
            }
            return isError ? "[tool error] (image omitted: model does not support images)"
                    : "(image omitted: model does not support images)";
        }
        return isError ? "[tool error] (no tool output)" : "(no tool output)";
    }

    // ---- stream consumption ----

    private static final class StreamState {
        private final Model model;
        private final Message.AssistantMessage output;
        private final AssistantMessageEventStream stream;
        private Content.TextContent currentText;
        private Content.ThinkingContent currentThinking;
        private final Map<Integer, OpenToolCall> openToolCalls = new LinkedHashMap<>();
        boolean done;

        StreamState(Model model, Message.AssistantMessage output, AssistantMessageEventStream stream) {
            this.model = model;
            this.output = output;
            this.stream = stream;
        }

        void handle(JsonNode chunk) {
            if (output.responseId == null && chunk.path("id").isTextual() && !chunk.get("id").asText().isEmpty()) {
                output.responseId = chunk.get("id").asText();
            }
            JsonNode usage = chunk.get("usage");
            if (usage != null && usage.isObject()) {
                long promptTokens = usage.path("prompt_tokens").asLong(usage.path("promptTokens").asLong(0));
                long cached = cachedTokens(usage, promptTokens);
                output.usage.input = Math.max(0, promptTokens - cached);
                output.usage.output = usage.path("completion_tokens").asLong(usage.path("completionTokens").asLong(0));
                output.usage.cacheRead = cached;
                output.usage.cacheWrite = 0;
                output.usage.totalTokens = usage.path("total_tokens").asLong(
                        output.usage.input + output.usage.output + output.usage.cacheRead);
                AnthropicApi.applyCost(model, output);
            }
            JsonNode choices = chunk.path("choices");
            if (!choices.isArray() || choices.size() == 0) {
                return;
            }
            JsonNode choice = choices.get(0);
            String finishReason = choice.path("finish_reason").asText(null);
            if (finishReason == null) {
                finishReason = choice.path("finishReason").asText(null);
            }
            if (finishReason != null && !finishReason.isBlank()) {
                output.rawStopReason = finishReason;
                switch (finishReason) {
                    case "stop" -> output.stopReason = StopReason.STOP;
                    case "length", "model_length" -> output.stopReason = StopReason.LENGTH;
                    case "tool_calls" -> output.stopReason = StopReason.TOOL_USE;
                    default -> {
                        output.stopReason = StopReason.ERROR;
                        output.errorMessage = "Provider stopped with: " + finishReason;
                    }
                }
            }
            JsonNode delta = choice.path("delta");
            if (delta.isMissingNode()) {
                return;
            }
            JsonNode content = delta.get("content");
            if (content != null && !content.isNull()) {
                if (content.isTextual()) {
                    appendText(content.asText());
                } else if (content.isArray()) {
                    for (JsonNode item : content) {
                        if (item.isTextual()) {
                            appendText(item.asText());
                        } else if ("thinking".equals(item.path("type").asText())) {
                            StringBuilder sb = new StringBuilder();
                            for (JsonNode part : item.path("thinking")) {
                                sb.append(part.path("text").asText(""));
                            }
                            appendThinking(sb.toString());
                        } else if ("text".equals(item.path("type").asText())) {
                            appendText(item.path("text").asText(""));
                        }
                    }
                }
            }
            JsonNode toolCalls = delta.get("tool_calls");
            if (toolCalls != null && toolCalls.isArray()) {
                for (JsonNode toolCall : toolCalls) {
                    if (currentText != null) {
                        stream.push(new AssistantMessageEvent.TextEnd(output.content.size() - 1, currentText.text, output));
                        currentText = null;
                    }
                    if (currentThinking != null) {
                        stream.push(new AssistantMessageEvent.ThinkingEnd(output.content.size() - 1,
                                currentThinking.thinking, output));
                        currentThinking = null;
                    }
                    int index = toolCall.path("index").asInt(0);
                    String rawId = toolCall.path("id").asText(null);
                    String callId = rawId == null || rawId.isEmpty() || "null".equals(rawId)
                            ? deriveToolCallId("toolcall:" + index, 0)
                            : rawId;
                    OpenToolCall open = openToolCalls.get(index);
                    if (open == null) {
                        Content.ToolCall call = new Content.ToolCall(callId,
                                toolCall.path("function").path("name").asText(null), Json.MAPPER.createObjectNode());
                        output.content.add(call);
                        open = new OpenToolCall(output.content.size() - 1, new StringBuilder());
                        openToolCalls.put(index, open);
                        stream.push(new AssistantMessageEvent.ToolcallStart(open.contentIndex, output));
                    }
                    JsonNode argsNode = toolCall.path("function").get("arguments");
                    String argsDelta = argsNode == null || argsNode.isNull() ? ""
                            : argsNode.isTextual() ? argsNode.asText() : argsNode.toString();
                    if (!argsDelta.isEmpty()) {
                        open.buffer.append(argsDelta);
                        stream.push(new AssistantMessageEvent.ToolcallDelta(open.contentIndex, argsDelta, output));
                    }
                }
            }
        }

        private void appendText(String piece) {
            if (piece.isEmpty()) {
                return;
            }
            if (currentThinking != null) {
                stream.push(new AssistantMessageEvent.ThinkingEnd(output.content.size() - 1,
                        currentThinking.thinking, output));
                currentThinking = null;
            }
            if (currentText == null) {
                currentText = new Content.TextContent("");
                output.content.add(currentText);
                stream.push(new AssistantMessageEvent.TextStart(output.content.size() - 1, output));
            }
            currentText.text += piece;
            stream.push(new AssistantMessageEvent.TextDelta(output.content.size() - 1, piece, output));
        }

        private void appendThinking(String piece) {
            if (piece.isEmpty()) {
                return;
            }
            if (currentText != null) {
                stream.push(new AssistantMessageEvent.TextEnd(output.content.size() - 1, currentText.text, output));
                currentText = null;
            }
            if (currentThinking == null) {
                currentThinking = new Content.ThinkingContent("");
                output.content.add(currentThinking);
                stream.push(new AssistantMessageEvent.ThinkingStart(output.content.size() - 1, output));
            }
            currentThinking.thinking += piece;
            stream.push(new AssistantMessageEvent.ThinkingDelta(output.content.size() - 1, piece, output));
        }

        void finishBlocks() {
            if (currentText != null) {
                stream.push(new AssistantMessageEvent.TextEnd(output.content.size() - 1, currentText.text, output));
                currentText = null;
            }
            if (currentThinking != null) {
                stream.push(new AssistantMessageEvent.ThinkingEnd(output.content.size() - 1,
                        currentThinking.thinking, output));
                currentThinking = null;
            }
            for (OpenToolCall open : openToolCalls.values()) {
                Content.ToolCall call = (Content.ToolCall) output.content.get(open.contentIndex);
                ToolCallJson.finalizeArguments(call, open.buffer.toString());
                stream.push(new AssistantMessageEvent.ToolcallEnd(open.contentIndex, call, output));
            }
            openToolCalls.clear();
        }

        private static long cachedTokens(JsonNode usage, long promptTokens) {
            JsonNode node = usage.path("prompt_tokens_details").path("cached_tokens");
            if (node.isMissingNode() || node.isNull()) {
                node = usage.path("promptTokensDetails").path("cachedTokens");
            }
            if (node.isMissingNode() || node.isNull()) {
                node = usage.path("num_cached_tokens");
            }
            if (node.isMissingNode() || node.isNull()) {
                node = usage.path("numCachedTokens");
            }
            long value = node.asLong(0);
            return Math.min(promptTokens, Math.max(0, value));
        }

        private static String deriveToolCallId(String seed, int attempt) {
            String normalized = seed.replaceAll("[^a-zA-Z0-9]", "");
            CRC32 crc = new CRC32();
            crc.update((attempt == 0 ? seed : seed + ":" + attempt).getBytes(StandardCharsets.UTF_8));
            String hash = Long.toHexString(crc.getValue());
            String raw = (normalized.isEmpty() ? "" : normalized) + hash;
            if (raw.length() < 9) {
                raw = (raw + "000000000").substring(0, 9);
            }
            return raw.substring(0, 9);
        }

        private static final class OpenToolCall {
            final int contentIndex;
            final StringBuilder buffer;

            OpenToolCall(int contentIndex, StringBuilder buffer) {
                this.contentIndex = contentIndex;
                this.buffer = buffer;
            }
        }
    }
}
