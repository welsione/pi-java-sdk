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
import welsione.pi.sdk.ai.ToolCallJson;
import welsione.pi.sdk.ai.Usage;
import welsione.pi.sdk.util.CancellationToken;
import welsione.pi.sdk.util.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * pi-messages protocol adapter, ported from pi-ai's {@code api/pi-messages.js}: POSTs
 * {@code {model, context, options}} to {@code <baseUrl>/messages} and consumes the SSE
 * stream of serialized assistant-message events.
 */
public final class PiMessagesApi implements StreamFn {

    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "pi-messages-stream");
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
            if (apiKey == null) {
                apiKey = welsione.pi.sdk.ai.Credentials.resolve(model.provider, null, options.env);
            }
            if (apiKey == null || apiKey.isBlank()) {
                throw new IllegalStateException("No API key provided for provider \"" + model.provider + "\"");
            }
            ObjectNode payload = buildPayload(model, context, options);
            Object overriddenPayload = welsione.pi.sdk.ai.ProviderHooks.payload(options, model, payload);
            if (overriddenPayload instanceof JsonNode node && node.isObject()) payload = (ObjectNode) node;
            Map<String, String> headers = welsione.pi.sdk.ai.ProviderHooks.headers(options, model,
                    buildHeaders(model, apiKey, options));
            String url = model.baseUrl.replaceAll("/+$", "") + "/messages";

            stream.push(new AssistantMessageEvent.Start(output));
            ConversionState state = new ConversionState(model, output, stream);
            PiHttp.sse(url, payload, headers, options.signal, options.timeoutMs, sse -> {
                if (sse.data() == null) {
                    return;
                }
                String text = sse.data().trim();
                if (text.isEmpty() || "[DONE]".equals(text)) {
                    return;
                }
                JsonNode event = Json.parse(text);
                welsione.pi.sdk.ai.ProviderHooks.streamEvent(options, model, event);
                state.handle(event);
            }, (status, responseHeaders) -> welsione.pi.sdk.ai.ProviderHooks.response(options, model, status, responseHeaders));

            if (options.signal != null && options.signal.isCancelled()) {
                throw new CancellationToken.CancelledException("Request was aborted");
            }
            if (output.stopReason == StopReason.PENDING) {
                throw new IllegalStateException(model.provider + " stream ended without a terminal event");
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

    private ObjectNode buildPayload(Model model, List<Message> context, StreamOptions options) {
        ObjectNode payload = Json.MAPPER.createObjectNode();
        payload.put("model", model.id);
        ObjectNode ctx = payload.putObject("context");
        ctx.set("messages", Json.MAPPER.valueToTree(context));
        ObjectNode opts = payload.putObject("options");
        if (options.temperature != null) opts.put("temperature", options.temperature);
        if (options.maxTokens != null) opts.put("maxTokens", options.maxTokens);
        if (options.reasoning != null && options.reasoning != welsione.pi.sdk.ai.ThinkingLevel.OFF) {
            opts.put("reasoning", options.reasoning.wire());
        }
        if (options.cacheRetention != null) opts.put("cacheRetention", options.cacheRetention);
        if (options.sessionId != null) opts.put("sessionId", options.sessionId);
        if (options.toolChoice != null) opts.put("toolChoice", options.toolChoice);
        return payload;
    }

    private Map<String, String> buildHeaders(Model model, String apiKey, StreamOptions options) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("authorization", "Bearer " + apiKey);
        headers.put("accept", "text/event-stream");
        if (model.headers != null) headers.putAll(model.headers);
        if (options.headers != null) headers.putAll(options.headers);
        return headers;
    }

    /** Applies pi-messages wire events onto the in-progress assistant message. */
    private static final class ConversionState {
        private final Model model;
        private final Message.AssistantMessage output;
        private final AssistantMessageEventStream stream;
        private final Map<Integer, StringBuilder> toolArguments = new LinkedHashMap<>();

        ConversionState(Model model, Message.AssistantMessage output, AssistantMessageEventStream stream) {
            this.model = model;
            this.output = output;
            this.stream = stream;
        }

        void handle(JsonNode event) {
            String type = event.path("type").asText("");
            int index = event.path("contentIndex").asInt(-1);
            switch (type) {
                case "start" -> {
                    // Output already started before consuming the stream.
                }
                case "text_start" -> {
                    ensureSize(index + 1);
                    output.content.set(index, new Content.TextContent(""));
                    stream.push(new AssistantMessageEvent.TextStart(index, output));
                }
                case "text_delta" -> {
                    ensureSize(index + 1);
                    Content.TextContent block = (Content.TextContent) output.content.get(index);
                    String delta = event.path("delta").asText("");
                    block.text = (block.text == null ? "" : block.text) + delta;
                    stream.push(new AssistantMessageEvent.TextDelta(index, delta, output));
                }
                case "text_end" -> {
                    ensureSize(index + 1);
                    Content.TextContent block = (Content.TextContent) output.content.get(index);
                    block.text = event.path("content").asText(block.text == null ? "" : block.text);
                    if (event.has("contentSignature") && event.get("contentSignature").isTextual()) {
                        block.textSignature = event.get("contentSignature").asText();
                    }
                    stream.push(new AssistantMessageEvent.TextEnd(index, block.text, output));
                }
                case "thinking_start" -> {
                    ensureSize(index + 1);
                    output.content.set(index, new Content.ThinkingContent(""));
                    stream.push(new AssistantMessageEvent.ThinkingStart(index, output));
                }
                case "thinking_delta" -> {
                    ensureSize(index + 1);
                    Content.ThinkingContent block = (Content.ThinkingContent) output.content.get(index);
                    String delta = event.path("delta").asText("");
                    block.thinking = (block.thinking == null ? "" : block.thinking) + delta;
                    stream.push(new AssistantMessageEvent.ThinkingDelta(index, delta, output));
                }
                case "thinking_end" -> {
                    ensureSize(index + 1);
                    Content.ThinkingContent block = (Content.ThinkingContent) output.content.get(index);
                    block.thinking = event.path("content").asText(block.thinking == null ? "" : block.thinking);
                    if (event.has("contentSignature") && event.get("contentSignature").isTextual()) {
                        block.thinkingSignature = event.get("contentSignature").asText();
                    }
                    if (event.path("redacted").asBoolean(false)) {
                        block.redacted = true;
                    }
                    stream.push(new AssistantMessageEvent.ThinkingEnd(index, block.thinking, output));
                }
                case "toolcall_start" -> {
                    ensureSize(index + 1);
                    Content.ToolCall call = new Content.ToolCall(
                            event.path("id").asText(null),
                            event.path("toolName").asText(event.path("name").asText(null)),
                            Json.MAPPER.createObjectNode());
                    if (event.has("namespace") && event.get("namespace").isTextual()) {
                        call.namespace = event.get("namespace").asText();
                    }
                    output.content.set(index, call);
                    toolArguments.put(index, new StringBuilder());
                    stream.push(new AssistantMessageEvent.ToolcallStart(index, output));
                }
                case "toolcall_delta" -> {
                    Content.ToolCall call = (Content.ToolCall) output.content.get(index);
                    String delta = event.path("delta").asText("");
                    StringBuilder buffer = toolArguments.computeIfAbsent(index, k -> new StringBuilder());
                    buffer.append(delta);
                    stream.push(new AssistantMessageEvent.ToolcallDelta(index, delta, output));
                }
                case "toolcall_end" -> {
                    ensureSize(index + 1);
                    Content.ToolCall call = (Content.ToolCall) output.content.get(index);
                    JsonNode wireCall = event.path("toolCall");
                    if (wireCall.isObject()) {
                        if (wireCall.has("id") && wireCall.get("id").isTextual()) {
                            call.id = wireCall.get("id").asText();
                        }
                        if (wireCall.has("name") && wireCall.get("name").isTextual()) {
                            call.name = wireCall.get("name").asText();
                        }
                        if (wireCall.has("namespace") && wireCall.get("namespace").isTextual()) {
                            call.namespace = wireCall.get("namespace").asText();
                        }
                        JsonNode argsNode = wireCall.get("arguments");
                        if (argsNode != null && argsNode.isObject()) {
                            call.arguments = argsNode;
                        } else if (argsNode != null && argsNode.isTextual()) {
                            ToolCallJson.finalizeArguments(call, argsNode.asText());
                        } else {
                            StringBuilder buffer = toolArguments.get(index);
                            ToolCallJson.finalizeArguments(call, buffer == null ? "" : buffer.toString());
                        }
                        if (wireCall.has("argumentsError") && wireCall.get("argumentsError").isTextual()) {
                            call.argumentsError = wireCall.get("argumentsError").asText();
                        }
                    } else {
                        StringBuilder buffer = toolArguments.get(index);
                        ToolCallJson.finalizeArguments(call, buffer == null ? "" : buffer.toString());
                    }
                    toolArguments.remove(index);
                    stream.push(new AssistantMessageEvent.ToolcallEnd(index, call, output));
                }
                case "done" -> {
                    output.stopReason = StopReason.fromWire(event.path("reason").asText("stop"));
                    applyUsage(event.path("usage"));
                    applyMetadata(event);
                    stream.push(new AssistantMessageEvent.Done(output.stopReason, output));
                }
                case "error" -> {
                    output.stopReason = StopReason.fromWire(event.path("reason").asText("error"));
                    output.errorMessage = event.path("errorMessage").asText("An unknown error occurred");
                    applyUsage(event.path("usage"));
                    applyMetadata(event);
                    stream.push(new AssistantMessageEvent.Error(output.stopReason, output));
                }
                default -> {
                    // Unknown events are ignored for forward compatibility.
                }
            }
        }

        private void applyMetadata(JsonNode event) {
            if (event.has("responseId") && event.get("responseId").isTextual()) {
                output.responseId = event.get("responseId").asText();
            }
            if (event.has("responseModel") && event.get("responseModel").isTextual()) {
                output.responseModel = event.get("responseModel").asText();
            }
            if (event.has("providerThinkingLevel") && event.get("providerThinkingLevel").isTextual()) {
                output.providerThinkingLevel = event.get("providerThinkingLevel").asText();
            }
        }

        private void applyUsage(JsonNode usageNode) {
            if (usageNode == null || !usageNode.isObject()) {
                return;
            }
            try {
                Usage usage = Json.MAPPER.treeToValue(usageNode, Usage.class);
                if (usage != null) {
                    output.usage = usage;
                }
            } catch (Exception ignored) {
                // Tolerate partial usage payloads from older backends.
            }
        }

        private void ensureSize(int size) {
            while (output.content.size() < size) {
                output.content.add(new Content.TextContent(""));
            }
        }
    }
}
