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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Google Interactions API adapter, ported from pi-ai's {@code api/google-interactions.js}:
 * POSTs interaction steps to {@code <baseUrl>/interactions:createPerUserQuota} and maps
 * {@code step.*}/{@code interaction.completed} SSE events onto pi's assistant events.
 */
public final class GoogleInteractionsApi implements StreamFn {

    private static final String SKIP_THOUGHT_SIGNATURE = "skip_thought_signature_validator";

    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "pi-google-interactions");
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
            Map<String, String> headers = new LinkedHashMap<>();
            if (model.headers != null) headers.putAll(model.headers);
            if (options.headers != null) headers.putAll(options.headers);
            boolean hasAuthorization = headers.keySet().stream().anyMatch("authorization"::equalsIgnoreCase);
            if (!hasAuthorization) {
                String apiKey = options.apiKey;
                if (apiKey == null || apiKey.isBlank()) {
                    apiKey = welsione.pi.sdk.ai.Credentials.resolve(model.provider, null, options.env);
                }
                if (apiKey != null && !apiKey.isBlank()) {
                    headers.put("authorization", "Bearer " + apiKey);
                    hasAuthorization = true;
                }
            }
            if (!hasAuthorization) {
                throw new IllegalStateException("No credentials for provider: " + model.provider);
            }
            ObjectNode payload = buildRequest(model, context, options);
            Object overriddenPayload = welsione.pi.sdk.ai.ProviderHooks.payload(options, model, payload);
            if (overriddenPayload instanceof JsonNode node && node.isObject()) payload = (ObjectNode) node;
            headers = welsione.pi.sdk.ai.ProviderHooks.headers(options, model, headers);
            String url = model.baseUrl.replaceAll("/+$", "") + "/interactions:createPerUserQuota";

            stream.push(new AssistantMessageEvent.Start(output));
            StepConverter converter = new StepConverter(model, output, stream);
            PiHttp.sse(url, payload, headers, options.signal, options.timeoutMs, sse -> {
                if (sse.data() == null) {
                    return;
                }
                String data = sse.data().trim();
                if (data.isEmpty() || "[DONE]".equals(data)) {
                    return;
                }
                JsonNode parsed = Json.parse(data);
                welsione.pi.sdk.ai.ProviderHooks.streamEvent(options, model, parsed);
                converter.handle(parsed);
            }, (status, responseHeaders) -> welsione.pi.sdk.ai.ProviderHooks.response(options, model, status, responseHeaders));
            if (options.signal != null && options.signal.isCancelled()) {
                throw new CancellationToken.CancelledException("Request was aborted");
            }
            if (converter.status == null) {
                throw new IllegalStateException("Google stream ended before interaction.completed");
            }
            output.rawStopReason = converter.status;
            StopReason reason = mapStatus(converter.status);
            if (reason == StopReason.ERROR) {
                throw new IllegalStateException("Interaction ended with status " + converter.status);
            }
            output.stopReason = reason;
            stream.push(new AssistantMessageEvent.Done(reason, output));
            stream.end(output);
        } catch (Exception error) {
            output.stopReason = options.signal != null && options.signal.isCancelled()
                    ? StopReason.ABORTED : StopReason.ERROR;
            output.errorMessage = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
            stream.push(new AssistantMessageEvent.Error(output.stopReason, output));
            stream.end(output);
        }
    }

    static StopReason mapStatus(String status) {
        return switch (status == null ? "" : status) {
            case "completed" -> StopReason.STOP;
            case "requires_action" -> StopReason.TOOL_USE;
            case "incomplete" -> StopReason.LENGTH;
            default -> StopReason.ERROR;
        };
    }

    ObjectNode buildRequest(Model model, List<Message> context, StreamOptions options) {
        List<Message> normalized = Transcript.collapseSystemMessages(context);
        ObjectNode payload = Json.MAPPER.createObjectNode();
        payload.put("model", model.id);
        payload.put("store", false);
        payload.put("stream", true);
        Message.SystemMessage system = Transcript.getInitialSystemMessage(normalized);
        if (system != null) {
            String text = Transcript.getSystemMessageText(system);
            if (!text.isEmpty()) {
                payload.put("system_instruction", text);
            }
        }
        List<Tool> tools = Transcript.getCurrentTools(normalized);
        if (!tools.isEmpty()) {
            ArrayNode toolsNode = payload.putArray("tools");
            for (Tool tool : tools) {
                ObjectNode node = toolsNode.addObject();
                node.put("type", "function");
                node.put("name", tool.name);
                if (tool.description != null) {
                    node.put("description", tool.description);
                }
                node.set("parameters", tool.parameters == null ? Json.MAPPER.createObjectNode() : tool.parameters);
            }
        }
        ObjectNode generationConfig = Json.MAPPER.createObjectNode();
        ThinkingLevel level = options.reasoning == null ? ThinkingLevel.OFF : options.reasoning;
        if (level != ThinkingLevel.OFF && model.reasoning) {
            String mapped = model.thinkingLevelMap != null && model.thinkingLevelMap.containsKey(level.wire())
                    ? model.thinkingLevelMap.get(level.wire()) : level.wire();
            generationConfig.put("thinking_level", mapped == null ? level.wire() : mapped);
            generationConfig.put("thinking_summaries", "auto");
        }
        if (options.maxTokens != null) {
            generationConfig.put("max_output_tokens", options.maxTokens);
        }
        if (!tools.isEmpty() && options.toolChoice != null) {
            generationConfig.put("tool_choice", options.toolChoice);
        }
        if (generationConfig.size() > 0) {
            payload.set("generation_config", generationConfig);
        }
        payload.set("input", convertMessages(model, normalized));
        return payload;
    }

    private ArrayNode convertMessages(Model model, List<Message> normalized) {
        ArrayNode steps = Json.MAPPER.createArrayNode();
        for (Message message : normalized) {
            if (message instanceof Message.SystemMessage) {
                continue;
            }
            if (message instanceof Message.UserMessage user) {
                ArrayNode content = Json.MAPPER.createArrayNode();
                if (user.content instanceof String s) {
                    content.addObject().put("type", "text").put("text", s);
                } else if (user.content instanceof List<?> parts) {
                    for (Object part : parts) {
                        if (part instanceof Content.TextContent text) {
                            content.addObject().put("type", "text").put("text", text.text == null ? "" : text.text);
                        } else if (part instanceof Content.ImageContent image) {
                            content.addObject().put("type", "image")
                                    .put("mime_type", image.mimeType).put("data", image.data);
                        }
                    }
                }
                if (content.size() > 0) {
                    ObjectNode step = steps.addObject();
                    step.put("type", "user_input");
                    step.set("content", content);
                }
            } else if (message instanceof Message.AssistantMessage assistant) {
                boolean signed = false;
                for (Content block : assistant.content) {
                    if (block instanceof Content.ThinkingContent thinking) {
                        if (thinking.thinkingSignature != null && !thinking.thinkingSignature.isEmpty()) {
                            signed = true;
                        }
                        ObjectNode step = steps.addObject();
                        step.put("type", "thought");
                        if (thinking.thinkingSignature != null && !thinking.thinkingSignature.isEmpty()) {
                            step.put("signature", thinking.thinkingSignature);
                        }
                        if (thinking.thinking != null && !thinking.thinking.trim().isEmpty()) {
                            step.putArray("summary").addObject().put("type", "text").put("text", thinking.thinking);
                        }
                    } else if (block instanceof Content.TextContent text) {
                        if (text.text == null || text.text.isEmpty()) {
                            continue;
                        }
                        ObjectNode textPart = Json.MAPPER.createObjectNode();
                        textPart.put("type", "text").put("text", text.text);
                        JsonNode previous = steps.size() > 0 ? steps.get(steps.size() - 1) : null;
                        if (previous != null && "model_output".equals(previous.path("type").asText())) {
                            ((ArrayNode) previous.get("content")).add(textPart);
                        } else {
                            ObjectNode step = steps.addObject();
                            step.put("type", "model_output");
                            step.putArray("content").add(textPart);
                        }
                    } else if (block instanceof Content.ToolCall call) {
                        if (!signed) {
                            steps.addObject().put("type", "thought").put("signature", SKIP_THOUGHT_SIGNATURE);
                            signed = true;
                        }
                        ObjectNode step = steps.addObject();
                        step.put("type", "function_call");
                        if (call.id != null) step.put("id", call.id);
                        step.put("name", call.name);
                        step.set("arguments", call.arguments == null ? Json.MAPPER.createObjectNode() : call.arguments);
                    }
                }
            } else if (message instanceof Message.ToolResultMessage result) {
                ObjectNode step = steps.addObject();
                step.put("type", "function_result");
                if (result.toolCallId != null) step.put("call_id", result.toolCallId);
                if (result.toolName != null) step.put("name", result.toolName);
                List<String> texts = new ArrayList<>();
                List<Content.ImageContent> images = new ArrayList<>();
                for (Content block : result.content) {
                    if (block instanceof Content.TextContent text) {
                        texts.add(text.text == null ? "" : text.text);
                    } else if (block instanceof Content.ImageContent image) {
                        images.add(image);
                    }
                }
                String joined = String.join("\n", texts);
                if (images.isEmpty()) {
                    step.put("result", joined);
                } else {
                    ArrayNode resultArray = step.putArray("result");
                    if (!joined.isEmpty()) {
                        resultArray.addObject().put("type", "text").put("text", joined);
                    }
                    for (Content.ImageContent image : images) {
                        resultArray.addObject().put("type", "image")
                                .put("mime_type", image.mimeType).put("data", image.data);
                    }
                }
                if (result.isError) {
                    step.put("is_error", true);
                }
            }
        }
        return steps;
    }

    /** Builds the assistant message from step events and emits pi stream events. */
    private static final class StepConverter {
        private final Model model;
        private final Message.AssistantMessage output;
        private final AssistantMessageEventStream stream;
        private final Map<Integer, Integer> blocks = new LinkedHashMap<>();
        private final Map<Integer, StringBuilder> toolArguments = new LinkedHashMap<>();
        String status;

        StepConverter(Model model, Message.AssistantMessage output, AssistantMessageEventStream stream) {
            this.model = model;
            this.output = output;
            this.stream = stream;
        }

        void handle(JsonNode event) {
            String type = event.path("event_type").asText("");
            int index = event.path("index").asInt(0);
            switch (type) {
                case "step.start" -> start(index, event.path("step"));
                case "step.delta" -> delta(index, event.path("delta"));
                case "step.stop" -> stop(index);
                case "interaction.completed" -> {
                    JsonNode interaction = event.path("interaction");
                    if (interaction.path("id").isTextual() && output.responseId == null) {
                        output.responseId = interaction.get("id").asText();
                    }
                    if (interaction.has("usage") && interaction.get("usage").isObject()) {
                        setUsage(interaction.get("usage"));
                    }
                    status = interaction.path("status").asText(null);
                }
                case "error" -> throw new IllegalStateException(
                        event.path("error").path("message").asText("Google stream error"));
                default -> {
                    // Ignore unknown events.
                }
            }
        }

        private void start(int index, JsonNode step) {
            String type = step.path("type").asText("");
            if ("thought".equals(type)) {
                Content.ThinkingContent block = new Content.ThinkingContent("");
                if (step.has("signature") && step.get("signature").isTextual()) {
                    block.thinkingSignature = step.get("signature").asText();
                }
                output.content.add(block);
                blocks.put(index, output.content.size() - 1);
                stream.push(new AssistantMessageEvent.ThinkingStart(output.content.size() - 1, output));
            } else if ("model_output".equals(type)) {
                output.content.add(new Content.TextContent(""));
                blocks.put(index, output.content.size() - 1);
                stream.push(new AssistantMessageEvent.TextStart(output.content.size() - 1, output));
            } else if ("function_call".equals(type)) {
                Content.ToolCall block = new Content.ToolCall(
                        step.path("id").asText(null), step.path("name").asText(null),
                        Json.MAPPER.createObjectNode());
                output.content.add(block);
                blocks.put(index, output.content.size() - 1);
                toolArguments.put(index, new StringBuilder());
                stream.push(new AssistantMessageEvent.ToolcallStart(output.content.size() - 1, output));
            }
        }

        private void delta(int index, JsonNode delta) {
            Integer contentIndex = blocks.get(index);
            if (contentIndex == null) {
                return;
            }
            Content block = output.content.get(contentIndex);
            String deltaType = delta.path("type").asText("");
            if ("text".equals(deltaType) && block instanceof Content.TextContent text) {
                String piece = delta.path("text").asText("");
                text.text = (text.text == null ? "" : text.text) + piece;
                stream.push(new AssistantMessageEvent.TextDelta(contentIndex, piece, output));
            } else if ("thought_summary".equals(deltaType) && block instanceof Content.ThinkingContent thinking) {
                String piece = delta.path("content").path("text").asText("");
                if (piece.isEmpty()) {
                    return;
                }
                thinking.thinking = (thinking.thinking == null ? "" : thinking.thinking) + piece;
                stream.push(new AssistantMessageEvent.ThinkingDelta(contentIndex, piece, output));
            } else if ("thought_signature".equals(deltaType) && block instanceof Content.ThinkingContent thinking) {
                String sig = delta.path("signature").asText("");
                thinking.thinkingSignature = (thinking.thinkingSignature == null ? "" : thinking.thinkingSignature) + sig;
            } else if ("arguments_delta".equals(deltaType) && block instanceof Content.ToolCall) {
                String piece = delta.path("arguments").asText("");
                StringBuilder buffer = toolArguments.get(index);
                if (buffer != null && !piece.isEmpty()) {
                    buffer.append(piece);
                    stream.push(new AssistantMessageEvent.ToolcallDelta(contentIndex, piece, output));
                }
            }
        }

        private void stop(int index) {
            Integer contentIndex = blocks.remove(index);
            if (contentIndex == null) {
                return;
            }
            Content block = output.content.get(contentIndex);
            if (block instanceof Content.TextContent text) {
                stream.push(new AssistantMessageEvent.TextEnd(contentIndex,
                        text.text == null ? "" : text.text, output));
            } else if (block instanceof Content.ThinkingContent thinking) {
                stream.push(new AssistantMessageEvent.ThinkingEnd(contentIndex,
                        thinking.thinking == null ? "" : thinking.thinking, output));
            } else if (block instanceof Content.ToolCall call) {
                StringBuilder buffer = toolArguments.remove(index);
                ToolCallJson.finalizeArguments(call, buffer == null ? "" : buffer.toString());
                stream.push(new AssistantMessageEvent.ToolcallEnd(contentIndex, call, output));
            }
        }

        private void setUsage(JsonNode usage) {
            long cached = usage.path("total_cached_tokens").asLong(0);
            long thought = usage.path("total_thought_tokens").asLong(0);
            output.usage.input = Math.max(0, usage.path("total_input_tokens").asLong(0) - cached);
            output.usage.output = usage.path("total_output_tokens").asLong(0) + thought;
            output.usage.cacheRead = cached;
            output.usage.cacheWrite = 0;
            output.usage.reasoning = thought;
            output.usage.totalTokens = usage.path("total_tokens").asLong(0);
            AnthropicApi.applyCost(model, output);
        }
    }
}
