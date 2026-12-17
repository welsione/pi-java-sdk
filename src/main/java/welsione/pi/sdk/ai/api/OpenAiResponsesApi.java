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
import welsione.pi.sdk.ai.Usage;
import welsione.pi.sdk.util.CancellationToken;
import welsione.pi.sdk.util.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * OpenAI Responses API streaming adapter, ported from pi-ai's
 * {@code api/openai-responses.js} and {@code api/openai-responses-shared.js}.
 *
 * <p>Serves OpenAI reasoning models, Codex-style gateways, and OpenAI-compatible
 * Responses endpoints. Converts the transcript into Responses input items
 * ({@code message}/{@code function_call}/{@code function_call_output}), sends flattened
 * function tools, and maps Responses SSE events onto pi's assistant-message events.</p>
 */
public final class OpenAiResponsesApi implements StreamFn {

    private static final int MIN_OUTPUT_TOKENS = 16;

    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "pi-openai-responses-stream");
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
            CancellationToken signal = options.signal;
            String apiKey = options.apiKey;
            if (apiKey == null || apiKey.isBlank()) {
                apiKey = welsione.pi.sdk.ai.Credentials.resolve(model.provider, null, options.env);
            }
            if ((apiKey == null || apiKey.isBlank()) && !hasHeader(model.headers, "authorization")) {
                throw new IllegalStateException("No API key for provider " + model.provider
                        + ". Set " + String.join(" or ", welsione.pi.sdk.ai.Credentials.envVarNames(model.provider))
                        + " or configure ~/.pi/agent/auth.json");
            }

            Compat compat = Compat.from(model);
            boolean azure = "azure-openai-responses".equals(model.api);
            ObjectNode params = buildParams(model, context, options, compat);
            Object overriddenPayload = welsione.pi.sdk.ai.ProviderHooks.payload(options, model, params);
            if (overriddenPayload instanceof JsonNode node && node.isObject()) params = (ObjectNode) node;
            if (azure) {
                params.put("model", resolveAzureDeployment(model, options));
            }
            Map<String, String> headers = welsione.pi.sdk.ai.ProviderHooks.headers(options, model,
                    buildHeaders(model, apiKey, options, compat, azure));
            String baseUrl = azure ? resolveAzureBaseUrl(model, options)
                    : (model.baseUrl == null ? "" : model.baseUrl.replaceAll("/+$", ""));
            String url = baseUrl + "/responses";

            stream.push(new AssistantMessageEvent.Start(output));
            ResponsesState state = new ResponsesState(model, output, stream);
            PiHttp.sse(url, params, headers, signal, options.timeoutMs, sse -> {
                if (sse.data() == null || sse.data().isBlank()) {
                    return;
                }
                JsonNode event = Json.parse(sse.data());
                welsione.pi.sdk.ai.ProviderHooks.streamEvent(options, model, event);
                state.handle(event);
            }, (status, responseHeaders) -> welsione.pi.sdk.ai.ProviderHooks.response(options, model, status, responseHeaders));
            state.finish();

            if (signal != null && signal.isCancelled()) {
                throw new CancellationToken.CancelledException("Request was aborted");
            }
            if (output.stopReason == StopReason.PENDING) {
                throw new IllegalStateException("OpenAI Responses stream ended without a stop reason");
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

    // ---- compat ----

    static final class Compat {
        boolean supportsDeveloperRole = true;
        boolean supportsMidConvoSystemMessages = false;
        String sessionAffinityFormat = "openai";
        String promptCacheKeyMode = "auto";
        boolean supportsLongCacheRetention = true;
        boolean supportsStrictMode = false;
        boolean supportsMaxOutputTokens = true;

        static Compat from(Model model) {
            Compat compat = new Compat();
            if (model.provider.equals("openrouter")
                    || (model.baseUrl != null && model.baseUrl.contains("openrouter.ai"))) {
                compat.sessionAffinityFormat = "openrouter";
            }
            if (model.compat != null) {
                compat.supportsDeveloperRole = bool(model.compat, "supportsDeveloperRole", true);
                compat.supportsMidConvoSystemMessages = bool(model.compat, "supportsMidConvoSystemMessages", false);
                String format = str(model.compat, "sessionAffinityFormat");
                if (format != null) {
                    compat.sessionAffinityFormat = format;
                }
                String cacheMode = str(model.compat, "promptCacheKeyMode");
                if (cacheMode != null) {
                    compat.promptCacheKeyMode = cacheMode;
                }
                compat.supportsLongCacheRetention = bool(model.compat, "supportsLongCacheRetention", true);
                compat.supportsStrictMode = bool(model.compat, "supportsStrictMode", false);
                compat.supportsMaxOutputTokens = bool(model.compat, "supportsMaxOutputTokens", true);
            }
            return compat;
        }

        private static boolean bool(Map<String, Object> map, String key, boolean fallback) {
            Object value = map.get(key);
            return value instanceof Boolean b ? b : fallback;
        }

        private static String str(Map<String, Object> map, String key) {
            Object value = map.get(key);
            return value instanceof String s ? s : null;
        }
    }

    private boolean hasHeader(Map<String, String> headers, String name) {
        if (headers == null) {
            return false;
        }
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(name) && entry.getValue() != null && !entry.getValue().isBlank()) {
                return true;
            }
        }
        return false;
    }

    private Map<String, String> buildHeaders(Model model, String apiKey, StreamOptions options, Compat compat, boolean azure) {
        Map<String, String> headers = new LinkedHashMap<>();
        if (apiKey != null && !apiKey.isBlank()) {
            if (azure) {
                headers.put("api-key", apiKey);
            } else {
                headers.put("Authorization", "Bearer " + apiKey);
            }
        }
        if (model.headers != null) {
            headers.putAll(model.headers);
        }
        if (options.headers != null) {
            headers.putAll(options.headers);
        }
        String cacheRetention = options.cacheRetention;
        boolean sendSession = options.sessionId != null && !options.sessionId.isBlank()
                && !"none".equals(cacheRetention);
        if (sendSession) {
            if ("openrouter".equals(compat.sessionAffinityFormat)) {
                headers.put("x-session-id", options.sessionId);
            } else {
                headers.put("session-id", options.sessionId);
                headers.put("x-client-request-id", options.sessionId);
            }
        }
        return headers;
    }

    // ---- azure config (pi's api/azure-openai-config.js) ----

    private static String resolveAzureDeployment(Model model, StreamOptions options) {
        String map = envValue("AZURE_OPENAI_DEPLOYMENT_NAME_MAP", options);
        if (map != null && !map.isBlank()) {
            for (String entry : map.split(",")) {
                String[] parts = entry.trim().split("=", 2);
                if (parts.length == 2 && parts[0].trim().equals(model.id)) {
                    return parts[1].trim();
                }
            }
        }
        return model.id;
    }

    private static String resolveAzureBaseUrl(Model model, StreamOptions options) {
        String baseUrl = envValue("AZURE_OPENAI_BASE_URL", options);
        if (baseUrl == null || baseUrl.isBlank()) {
            String resource = envValue("AZURE_OPENAI_RESOURCE_NAME", options);
            if (resource != null && !resource.isBlank()) {
                baseUrl = "https://" + resource + ".openai.azure.com/openai/v1";
            } else if (model.baseUrl != null && !model.baseUrl.isBlank()) {
                baseUrl = model.baseUrl;
            }
        }
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalStateException("Azure OpenAI base URL is required. Set AZURE_OPENAI_BASE_URL or AZURE_OPENAI_RESOURCE_NAME.");
        }
        String trimmed = baseUrl.trim().replaceAll("/+$", "");
        try {
            java.net.URI uri = java.net.URI.create(trimmed);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            String path = uri.getPath() == null ? "" : uri.getPath().replaceAll("/+$", "");
            boolean azureHost = host.endsWith(".openai.azure.com")
                    || host.endsWith(".cognitiveservices.azure.com") || host.endsWith(".ai.azure.com");
            if (azureHost && (path.isEmpty() || "/".equals(path) || "/openai".equals(path)
                    || "/openai/v1/responses".equals(path))) {
                return uri.getScheme() + "://" + uri.getRawAuthority() + "/openai/v1";
            }
            return trimmed;
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("Invalid Azure OpenAI base URL: " + baseUrl, e);
        }
    }

    private static String envValue(String name, StreamOptions options) {
        if (options.env != null && options.env.containsKey(name)) {
            return options.env.get(name);
        }
        return System.getenv(name);
    }

    // ---- request construction ----

    ObjectNode buildParams(Model model, List<Message> context, StreamOptions options, Compat compat) {
        ObjectNode params = Json.MAPPER.createObjectNode();
        params.put("model", model.id);
        ArrayNode input = params.putArray("input");
        List<Message> collapsed = Transcript.collapseSystemMessages(context);
        String instructionRole = model.reasoning && compat.supportsDeveloperRole ? "developer" : "system";
        int msgIndex = 0;
        for (Message message : collapsed) {
            if (message instanceof Message.SystemMessage system) {
                String text = Transcript.getSystemMessageText(system);
                if (text != null && !text.isBlank()) {
                    ObjectNode item = input.addObject();
                    item.put("role", instructionRole);
                    item.put("content", text);
                }
            } else if (message instanceof Message.UserMessage user) {
                appendUserMessage(input, user);
            } else if (message instanceof Message.AssistantMessage assistant) {
                appendAssistantMessage(input, assistant, model, msgIndex);
                msgIndex++;
            } else if (message instanceof Message.ToolResultMessage result) {
                appendToolResult(input, result, model);
            }
        }
        params.put("stream", true);
        params.put("store", false);
        if (options.sessionId != null && !options.sessionId.isBlank()
                && !"none".equals(options.cacheRetention)
                && !"disabled".equals(compat.promptCacheKeyMode)) {
            params.put("prompt_cache_key", options.sessionId);
        }
        if (options.maxTokens != null && options.maxTokens > 0 && compat.supportsMaxOutputTokens) {
            params.put("max_output_tokens", Math.max(MIN_OUTPUT_TOKENS, options.maxTokens));
        }
        if (options.temperature != null) {
            params.put("temperature", options.temperature);
        }
        List<Tool> tools = Transcript.getCurrentTools(collapsed);
        if (!tools.isEmpty()) {
            ArrayNode toolsNode = params.putArray("tools");
            for (Tool tool : tools) {
                ObjectNode toolNode = toolsNode.addObject();
                toolNode.put("type", "function");
                toolNode.put("name", tool.name);
                if (tool.description != null) {
                    toolNode.put("description", tool.description);
                }
                toolNode.set("parameters", tool.parameters == null ? Json.MAPPER.createObjectNode() : tool.parameters);
                if (compat.supportsStrictMode) {
                    toolNode.put("strict", false);
                }
            }
        }
        if (options.toolChoice != null && !options.toolChoice.isBlank()) {
            params.put("tool_choice", options.toolChoice);
        }
        if (model.reasoning) {
            ThinkingLevel level = options.reasoning == null ? ThinkingLevel.OFF : options.reasoning;
            if (level != ThinkingLevel.OFF) {
                String mapped = model.thinkingLevelMap != null && model.thinkingLevelMap.containsKey(level.wire())
                        ? model.thinkingLevelMap.get(level.wire()) : level.wire();
                if (mapped != null) {
                    ObjectNode reasoning = params.putObject("reasoning");
                    reasoning.put("effort", mapped);
                    reasoning.put("summary", "auto");
                    params.putArray("include").add("reasoning.encrypted_content");
                }
            } else if (!"github-copilot".equals(model.provider)
                    && (model.thinkingLevelMap == null || model.thinkingLevelMap.get("off") != null)) {
                String offValue = model.thinkingLevelMap == null || !model.thinkingLevelMap.containsKey("off")
                        ? "none" : model.thinkingLevelMap.get("off");
                if (offValue != null) {
                    params.putObject("reasoning").put("effort", offValue);
                }
            }
        }
        if (model.samplingParams != null) {
            for (Map.Entry<String, Object> entry : model.samplingParams.entrySet()) {
                params.set(entry.getKey(), Json.MAPPER.valueToTree(entry.getValue()));
            }
        }
        return params;
    }

    private void appendUserMessage(ArrayNode input, Message.UserMessage user) {
        Object content = user.content;
        if (content instanceof String text) {
            ObjectNode item = input.addObject();
            item.put("role", "user");
            item.putArray("content").addObject().put("type", "input_text").put("text", text);
            return;
        }
        if (content instanceof List<?> parts) {
            ArrayNode contentArray = Json.MAPPER.createArrayNode();
            for (Object part : parts) {
                if (part instanceof Content.TextContent text) {
                    contentArray.addObject().put("type", "input_text").put("text", text.text == null ? "" : text.text);
                } else if (part instanceof Content.ImageContent image) {
                    ObjectNode imageNode = contentArray.addObject();
                    imageNode.put("type", "input_image");
                    imageNode.put("detail", "auto");
                    imageNode.put("image_url", "data:" + image.mimeType + ";base64," + image.data);
                }
            }
            if (contentArray.size() > 0) {
                ObjectNode item = input.addObject();
                item.put("role", "user");
                item.set("content", contentArray);
            }
        }
    }

    private void appendAssistantMessage(ArrayNode input, Message.AssistantMessage assistant, Model model, int msgIndex) {
        boolean sameProviderAndApi = assistant.provider != null && assistant.api != null
                && assistant.provider.equals(model.provider) && assistant.api.equals(model.api);
        boolean sameModel = sameProviderAndApi && model.id.equals(assistant.model);
        int textBlockIndex = 0;
        List<ObjectNode> outputItems = new ArrayList<>();
        for (Content block : assistant.content) {
            if (block instanceof Content.ThinkingContent thinking) {
                if (thinking.thinkingSignature != null && thinking.thinkingSignature.stripLeading().startsWith("{")) {
                    try {
                        JsonNode item = Json.parse(thinking.thinkingSignature);
                        if (item.isObject()) {
                            outputItems.add((ObjectNode) item);
                        }
                    } catch (RuntimeException ignored) {
                        // Malformed or foreign reasoning signature: not replayable.
                    }
                }
            } else if (block instanceof Content.TextContent text) {
                TextSignature signature = parseTextSignature(text.textSignature);
                String fallbackId = textBlockIndex == 0
                        ? "msg_pi_" + msgIndex : "msg_pi_" + msgIndex + "_" + textBlockIndex;
                textBlockIndex++;
                String msgId = signature != null && signature.id() != null ? signature.id() : fallbackId;
                if (msgId.length() > 64) {
                    msgId = "msg_" + Integer.toHexString(msgId.hashCode());
                }
                ObjectNode item = Json.MAPPER.createObjectNode();
                item.put("type", "message");
                item.put("role", "assistant");
                ObjectNode part = item.putArray("content").addObject();
                part.put("type", "output_text");
                part.put("text", text.text == null ? "" : text.text);
                part.putArray("annotations");
                item.put("status", "completed");
                item.put("id", msgId);
                if (signature != null && signature.phase() != null) {
                    item.put("phase", signature.phase());
                }
                outputItems.add(item);
            } else if (block instanceof Content.ToolCall call) {
                String[] idParts = call.id == null ? new String[]{null, null} : splitToolCallId(call.id);
                String callId = idParts[0] == null ? call.id : idParts[0];
                String itemId = idParts.length > 1 ? idParts[1] : null;
                ObjectNode item = Json.MAPPER.createObjectNode();
                item.put("type", "function_call");
                if (sameModel && itemId != null && itemId.startsWith("fc_") && itemId.length() <= 64) {
                    item.put("id", itemId);
                }
                item.put("call_id", callId);
                item.put("name", call.name);
                item.put("arguments", call.arguments == null ? "{}" : Json.stringify(call.arguments));
                item.put("status", "completed");
                if (sameModel && call.namespace != null) {
                    item.put("namespace", call.namespace);
                }
                outputItems.add(item);
            }
        }
        for (ObjectNode item : outputItems) {
            input.add(item);
        }
    }

    private void appendToolResult(ArrayNode input, Message.ToolResultMessage result, Model model) {
        String[] idParts = result.toolCallId == null ? new String[]{null} : splitToolCallId(result.toolCallId);
        String callId = idParts[0] != null ? idParts[0] : result.toolCallId;
        ObjectNode item = input.addObject();
        item.put("type", "function_call_output");
        item.put("call_id", callId);

        StringBuilder textBuilder = new StringBuilder();
        List<Content.ImageContent> images = new ArrayList<>();
        for (Content content : result.content) {
            if (content instanceof Content.TextContent text) {
                if (textBuilder.length() > 0) {
                    textBuilder.append('\n');
                }
                textBuilder.append(text.text == null ? "" : text.text);
            } else if (content instanceof Content.ImageContent image) {
                images.add(image);
            }
        }
        String text = textBuilder.toString();
        boolean hasText = !text.trim().isEmpty();
        boolean acceptsImages = model.input != null && model.input.contains("image");
        if (images.isEmpty() || !acceptsImages) {
            item.put("output", hasText ? text : images.isEmpty() ? "(no tool output)" : "(see attached image)");
        } else {
            ArrayNode output = item.putArray("output");
            if (hasText) {
                output.addObject().put("type", "input_text").put("text", text);
            }
            for (Content.ImageContent image : images) {
                ObjectNode imageNode = output.addObject();
                imageNode.put("type", "input_image");
                imageNode.put("detail", "auto");
                imageNode.put("image_url", "data:" + image.mimeType + ";base64," + image.data);
            }
        }
    }

    private static String[] splitToolCallId(String id) {
        int bar = id.indexOf('|');
        if (bar <= 0) {
            return new String[]{id, null};
        }
        return new String[]{id.substring(0, bar), id.substring(bar + 1)};
    }

    // ---- text signatures ----

    private record TextSignature(String id, String phase) {
    }

    private static TextSignature parseTextSignature(String signature) {
        if (signature == null || signature.isEmpty()) {
            return null;
        }
        if (signature.startsWith("{")) {
            try {
                JsonNode parsed = Json.parse(signature);
                if (parsed.path("v").asInt(0) == 1 && parsed.path("id").isTextual()) {
                    String phase = parsed.path("phase").asText(null);
                    if (phase != null && !phase.equals("commentary") && !phase.equals("final_answer")) {
                        phase = null;
                    }
                    return new TextSignature(parsed.get("id").asText(), phase);
                }
            } catch (RuntimeException ignored) {
                // Legacy plain-string signature.
            }
        }
        return new TextSignature(signature, null);
    }

    private static String encodeTextSignatureV1(String id, String phase) {
        ObjectNode payload = Json.MAPPER.createObjectNode();
        payload.put("v", 1);
        payload.put("id", id);
        if (phase != null && !phase.isEmpty()) {
            payload.put("phase", phase);
        }
        return payload.toString();
    }

    // ---- response stream processing ----

    private static final class Slot {
        String kind; // "text" | "thinking" | "toolCall"
        int contentIndex;
        Content block;
        StringBuilder argumentBuffer;
    }

    static final class ResponsesState {
        private final Model model;
        private final Message.AssistantMessage output;
        private final AssistantMessageEventStream stream;
        private final Map<Integer, Slot> slots = new LinkedHashMap<>();
        private final List<Content.ToolCall> unfinishedToolCalls = new ArrayList<>();
        private boolean sawTerminalEvent;

        ResponsesState(Model model, Message.AssistantMessage output, AssistantMessageEventStream stream) {
            this.model = model;
            this.output = output;
            this.stream = stream;
        }

        void handle(JsonNode event) {
            String type = event.path("type").asText("");
            switch (type) {
                case "response.created" -> {
                    String id = event.path("response").path("id").asText(null);
                    if (id != null) {
                        output.responseId = id;
                    }
                }
                case "response.output_item.added" -> createSlot(event.path("output_index").asInt(0), event.path("item"));
                case "response.output_text.delta", "response.refusal.delta" -> appendTextDelta(
                        event.path("output_index").asInt(0), event.path("delta").asText(""));
                case "response.reasoning_summary_text.delta", "response.reasoning_text.delta" ->
                        appendThinkingDelta(event.path("output_index").asInt(0), event.path("delta").asText(""));
                case "response.reasoning_summary_part.done" -> appendThinkingDelta(
                        event.path("output_index").asInt(0), "\n\n");
                case "response.function_call_arguments.delta" -> appendToolArgumentsDelta(
                        event.path("output_index").asInt(0), event.path("delta").asText(""));
                case "response.function_call_arguments.done" -> {
                    Slot slot = slots.get(event.path("output_index").asInt(0));
                    if (slot != null && "toolCall".equals(slot.kind) && slot.argumentBuffer != null) {
                        String arguments = event.path("arguments").asText(null);
                        if (arguments != null) {
                            String previous = slot.argumentBuffer.toString();
                            slot.argumentBuffer.setLength(0);
                            slot.argumentBuffer.append(arguments);
                            if (arguments.startsWith(previous) && arguments.length() > previous.length()) {
                                pushToolDelta(slot, arguments.substring(previous.length()));
                            } else if (!arguments.equals(previous)) {
                                pushToolDelta(slot, arguments);
                            }
                        }
                    }
                }
                case "response.custom_tool_call_input.delta", "response.custom_tool_call_input.done" -> {
                    // Constrained grammar tools are not generated by this SDK; ignore custom input
                    // items unless they were added as tool calls below.
                }
                case "response.output_item.done" -> finishItem(event.path("output_index").asInt(0), event.path("item"));
                case "response.completed", "response.incomplete" -> finalizeResponse(event.path("response"));
                case "response.failed" -> {
                    sawTerminalEvent = true;
                    JsonNode response = event.path("response");
                    output.rawStopReason = response.path("status").asText(null);
                    JsonNode error = response.path("error");
                    String message;
                    if (!error.isMissingNode() && !error.isNull()) {
                        message = error.path("code").asText("unknown") + ": " + error.path("message").asText("no message");
                    } else {
                        String reason = response.path("incomplete_details").path("reason").asText(null);
                        message = reason != null ? "incomplete: " + reason : "Unknown error (no error details in response)";
                    }
                    throw new IllegalStateException(message);
                }
                case "error" -> {
                    String code = event.path("code").asText("");
                    String message = event.path("message").asText("");
                    throw new IllegalStateException(("Error Code " + code + ": " + message).trim());
                }
                default -> {
                    // Ignore other delta/keepalive events.
                }
            }
        }

        private void createSlot(int outputIndex, JsonNode item) {
            String itemType = item.path("type").asText("");
            Slot slot = new Slot();
            if ("reasoning".equals(itemType)) {
                Content.ThinkingContent block = new Content.ThinkingContent("");
                output.content.add(block);
                slot.kind = "thinking";
                slot.block = block;
                slot.contentIndex = output.content.size() - 1;
                slots.put(outputIndex, slot);
                stream.push(new AssistantMessageEvent.ThinkingStart(slot.contentIndex, output));
            } else if ("message".equals(itemType)) {
                applyMessagePhaseStopReason(item);
                Content.TextContent block = new Content.TextContent("");
                output.content.add(block);
                slot.kind = "text";
                slot.block = block;
                slot.contentIndex = output.content.size() - 1;
                slots.put(outputIndex, slot);
                stream.push(new AssistantMessageEvent.TextStart(slot.contentIndex, output));
            } else if ("function_call".equals(itemType) || "custom_tool_call".equals(itemType)) {
                String callId = item.path("call_id").asText(null);
                String itemId = item.path("id").asText(null);
                String combinedId = itemId != null ? callId + "|" + itemId : callId;
                Content.ToolCall block = new Content.ToolCall(combinedId, item.path("name").asText(null),
                        Json.MAPPER.createObjectNode());
                if (item.has("namespace") && item.get("namespace").isTextual()) {
                    block.namespace = item.get("namespace").asText();
                }
                output.content.add(block);
                slot.kind = "toolCall";
                slot.block = block;
                slot.contentIndex = output.content.size() - 1;
                slot.argumentBuffer = new StringBuilder();
                if ("custom_tool_call".equals(itemType)) {
                    // Represent custom-tool input as {"input": ...}; grammar tools are not emitted by us,
                    // but replayed transcripts from pi can contain them.
                    String input = item.path("input").asText("");
                    slot.argumentBuffer.append(input);
                    ((Content.ToolCall) block).arguments = Json.MAPPER.createObjectNode().put("input", input);
                } else {
                    String args = item.path("arguments").asText("");
                    slot.argumentBuffer.append(args);
                    if (!args.isEmpty()) {
                        ToolCallJson.finalizeArguments(block, args);
                    }
                }
                slots.put(outputIndex, slot);
                unfinishedToolCalls.add(block);
                stream.push(new AssistantMessageEvent.ToolcallStart(slot.contentIndex, output));
            }
        }

        private void applyMessagePhaseStopReason(JsonNode item) {
            if ("message".equals(item.path("type").asText()) && "final_answer".equals(item.path("phase").asText())) {
                output.stopReason = StopReason.STOP;
            }
        }

        private void appendTextDelta(int outputIndex, String delta) {
            Slot slot = slots.get(outputIndex);
            if (slot == null || !"text".equals(slot.kind) || delta.isEmpty()) {
                return;
            }
            Content.TextContent block = (Content.TextContent) slot.block;
            block.text = (block.text == null ? "" : block.text) + delta;
            stream.push(new AssistantMessageEvent.TextDelta(slot.contentIndex, delta, output));
        }

        private void appendThinkingDelta(int outputIndex, String delta) {
            Slot slot = slots.get(outputIndex);
            if (slot == null || !"thinking".equals(slot.kind) || delta.isEmpty()) {
                return;
            }
            Content.ThinkingContent block = (Content.ThinkingContent) slot.block;
            block.thinking = (block.thinking == null ? "" : block.thinking) + delta;
            stream.push(new AssistantMessageEvent.ThinkingDelta(slot.contentIndex, delta, output));
        }

        private void appendToolArgumentsDelta(int outputIndex, String delta) {
            Slot slot = slots.get(outputIndex);
            if (slot == null || !"toolCall".equals(slot.kind) || slot.argumentBuffer == null || delta.isEmpty()) {
                return;
            }
            slot.argumentBuffer.append(delta);
            pushToolDelta(slot, delta);
        }

        private void pushToolDelta(Slot slot, String delta) {
            if (delta.isEmpty()) {
                return;
            }
            stream.push(new AssistantMessageEvent.ToolcallDelta(slot.contentIndex, delta, output));
        }

        private void finishItem(int outputIndex, JsonNode item) {
            String itemType = item.path("type").asText("");
            applyMessagePhaseStopReason(item);
            Slot slot = slots.get(outputIndex);
            if (slot == null) {
                createSlot(outputIndex, item);
                slot = slots.get(outputIndex);
            }
            if (slot == null) {
                return;
            }
            if ("reasoning".equals(itemType) && "thinking".equals(slot.kind)) {
                String summary = joinText(item.path("summary"));
                String content = joinText(item.path("content"));
                Content.ThinkingContent block = (Content.ThinkingContent) slot.block;
                if (!summary.isEmpty() || !content.isEmpty()) {
                    block.thinking = !summary.isEmpty() ? summary : content;
                }
                block.thinkingSignature = item.toString();
                slots.remove(outputIndex);
                stream.push(new AssistantMessageEvent.ThinkingEnd(slot.contentIndex,
                        block.thinking == null ? "" : block.thinking, output));
            } else if ("message".equals(itemType) && "text".equals(slot.kind)) {
                Content.TextContent block = (Content.TextContent) slot.block;
                String text = joinMessageContent(item.path("content"));
                if (!text.isEmpty() || block.text == null || block.text.isEmpty()) {
                    block.text = text;
                }
                block.textSignature = encodeTextSignatureV1(item.path("id").asText(""), item.path("phase").asText(null));
                slots.remove(outputIndex);
                stream.push(new AssistantMessageEvent.TextEnd(slot.contentIndex,
                        block.text == null ? "" : block.text, output));
            } else if ("function_call".equals(itemType) && "toolCall".equals(slot.kind)) {
                Content.ToolCall block = (Content.ToolCall) slot.block;
                if (block.arguments == null) {
                    block.arguments = Json.MAPPER.createObjectNode();
                }
                String finalArguments = item.path("arguments").asText(null);
                if (finalArguments != null && !finalArguments.isEmpty()) {
                    ToolCallJson.finalizeArguments(block, finalArguments);
                } else if (!slot.argumentBuffer.isEmpty()) {
                    ToolCallJson.finalizeArguments(block, slot.argumentBuffer.toString());
                } else {
                    block.arguments = Json.MAPPER.createObjectNode();
                }
                if (item.has("namespace") && item.get("namespace").isTextual()) {
                    block.namespace = item.get("namespace").asText();
                }
                unfinishedToolCalls.remove(block);
                slots.remove(outputIndex);
                stream.push(new AssistantMessageEvent.ToolcallEnd(slot.contentIndex, block, output));
            } else if ("custom_tool_call".equals(itemType) && "toolCall".equals(slot.kind)) {
                Content.ToolCall block = (Content.ToolCall) slot.block;
                String input = item.path("input").asText(slot.argumentBuffer == null ? "" : slot.argumentBuffer.toString());
                block.arguments = Json.MAPPER.createObjectNode().put("input", input);
                if (item.has("namespace") && item.get("namespace").isTextual()) {
                    block.namespace = item.get("namespace").asText();
                }
                unfinishedToolCalls.remove(block);
                slots.remove(outputIndex);
                stream.push(new AssistantMessageEvent.ToolcallEnd(slot.contentIndex, block, output));
            }
        }

        private void finalizeResponse(JsonNode response) {
            sawTerminalEvent = true;
            if (response.path("id").isTextual()) {
                output.responseId = response.get("id").asText();
            }
            JsonNode usage = response.path("usage");
            if (usage.isObject()) {
                long inputTokens = usage.path("input_tokens").asLong(0);
                long cached = usage.path("input_tokens_details").path("cached_tokens").asLong(0);
                long cacheWrite = usage.path("input_tokens_details").path("cache_write_tokens").asLong(0);
                output.usage.input = Math.max(0, inputTokens - cached - cacheWrite);
                output.usage.output = usage.path("output_tokens").asLong(0);
                output.usage.cacheRead = cached;
                output.usage.cacheWrite = cacheWrite;
                JsonNode reasoningTokens = usage.path("output_tokens_details").path("reasoning_tokens");
                if (!reasoningTokens.isMissingNode() && !reasoningTokens.isNull()) {
                    output.usage.reasoning = reasoningTokens.asLong(0);
                }
                output.usage.recomputeTotal();
                AnthropicApi.applyCost(model, output);
            }
            String status = response.path("status").asText(null);
            String incompleteReason = response.path("incomplete_details").path("reason").asText(null);
            output.rawStopReason = incompleteReason != null ? status + "." + incompleteReason : status;
            if (status == null) {
                output.stopReason = StopReason.STOP;
            } else {
                switch (status) {
                    case "completed" -> output.stopReason = StopReason.STOP;
                    case "incomplete" -> {
                        if ("max_output_tokens".equals(incompleteReason)) {
                            output.stopReason = StopReason.LENGTH;
                        } else {
                            output.stopReason = StopReason.ERROR;
                            output.errorMessage = incompleteReason != null
                                    ? "Response incomplete: " + incompleteReason
                                    : "Response incomplete without a provider reason";
                        }
                    }
                    case "failed", "cancelled" -> output.stopReason = StopReason.ERROR;
                    case "in_progress", "queued" -> output.stopReason = StopReason.STOP;
                    default -> throw new IllegalStateException("Unhandled stop reason: " + status);
                }
            }
            if (output.stopReason == StopReason.STOP
                    && output.content.stream().anyMatch(c -> c instanceof Content.ToolCall)) {
                output.stopReason = StopReason.TOOL_USE;
            }
        }

        void finish() {
            if (!sawTerminalEvent) {
                throw new IllegalStateException("OpenAI Responses stream ended before a terminal response event");
            }
            if (output.stopReason == StopReason.TOOL_USE && !unfinishedToolCalls.isEmpty()) {
                Content.ToolCall call = unfinishedToolCalls.get(0);
                throw new IllegalStateException("OpenAI Responses stream completed with an unfinished tool call: "
                        + call.name + " (" + call.id + ")");
            }
        }

        private static String joinText(JsonNode array) {
            if (array == null || !array.isArray()) {
                return "";
            }
            List<String> pieces = new ArrayList<>();
            for (JsonNode part : array) {
                if (part.path("text").isTextual()) {
                    pieces.add(part.get("text").asText());
                }
            }
            return String.join("\n\n", pieces);
        }

        private static String joinMessageContent(JsonNode array) {
            if (array == null || !array.isArray()) {
                return "";
            }
            StringBuilder sb = new StringBuilder();
            for (JsonNode part : array) {
                String type = part.path("type").asText("");
                if ("output_text".equals(type)) {
                    sb.append(part.path("text").asText(""));
                } else if ("refusal".equals(type)) {
                    sb.append(part.path("refusal").asText(""));
                }
            }
            return sb.toString();
        }
    }
}
