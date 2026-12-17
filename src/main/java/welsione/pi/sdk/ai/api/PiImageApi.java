package welsione.pi.sdk.ai.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import welsione.pi.sdk.ai.AssistantImages;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Credentials;
import welsione.pi.sdk.ai.ImageApi;
import welsione.pi.sdk.ai.ImageHttp;
import welsione.pi.sdk.ai.ImagesContext;
import welsione.pi.sdk.ai.ImagesOptions;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.Usage;
import welsione.pi.sdk.util.Json;

import java.util.LinkedHashMap;
import java.util.Map;

/** pi-image API: {@code POST <baseUrl>/image} with {@code {model, context, options}} (pi-image.js). */
public final class PiImageApi implements ImageApi {
    @Override
    public AssistantImages generateImages(Model model, ImagesContext context, ImagesOptions options) {
        AssistantImages output = new AssistantImages();
        output.api = model.api;
        output.provider = model.provider;
        output.model = model.id;
        ImagesOptions opts = options == null ? new ImagesOptions() : options;
        try {
            boolean hasInputImages = context.input.stream().anyMatch(c -> c instanceof Content.ImageContent);
            if (hasInputImages && (model.input == null || !model.input.contains("image"))) {
                throw new IllegalStateException("Pi Image model " + model.id + " does not support image input");
            }
            String apiKey = apiKey(model, opts);
            Map<String, String> headers = headers(apiKey, model, opts);
            ObjectNode body = Json.MAPPER.createObjectNode();
            body.put("model", model.id);
            ObjectNode ctx = body.putObject("context");
            ctx.set("input", Json.MAPPER.valueToTree(context.input));
            ObjectNode wireOptions = Json.MAPPER.createObjectNode();
            if (opts.aspectRatio != null) wireOptions.put("aspectRatio", opts.aspectRatio);
            if (opts.size != null) wireOptions.put("size", opts.size);
            if (opts.sessionId != null) wireOptions.put("sessionId", opts.sessionId);
            if (opts.metadata != null) wireOptions.set("metadata", Json.MAPPER.valueToTree(opts.metadata));
            if (wireOptions.size() > 0) body.set("options", wireOptions);
            String url = model.baseUrl.replaceAll("/+$", "") + "/image";
            JsonNode response = ImageHttp.postJson(url, body, headers,
                    opts.timeoutMs != null ? opts.timeoutMs : 120_000L, opts.signal, model, opts.onPayload, opts.onResponse);
            if (response.path("responseId").isTextual()) output.responseId = response.get("responseId").asText();
            if (response.has("usage") && response.get("usage").isObject()) {
                try {
                    Usage usage = Json.MAPPER.treeToValue(response.get("usage"), Usage.class);
                    if (usage != null) {
                        applyCost(usage, model);
                        output.usage = usage;
                    }
                } catch (Exception ignored) {
                    // Ignore malformed usage.
                }
            }
            JsonNode out = response.path("output");
            if (out.isArray()) {
                for (JsonNode item : out) {
                    if (item.isObject() && item.has("type")) {
                        output.output.add(Content.ContentDeserializer.contentFrom(item));
                    }
                }
            }
            return output;
        } catch (Exception e) {
            output.output.clear();
            output.stopReason = opts.signal != null && opts.signal.isCancelled() ? "aborted" : "error";
            output.errorMessage = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return output;
        }
    }

    private static void applyCost(Usage usage, Model model) {
        var cost = usage.cost;
        cost.input = usage.input / 1_000_000.0 * model.cost.input;
        cost.output = usage.output / 1_000_000.0 * model.cost.output;
        cost.cacheRead = usage.cacheRead / 1_000_000.0 * model.cost.cacheRead;
        cost.cacheWrite = usage.cacheWrite / 1_000_000.0 * model.cost.cacheWrite;
        cost.total = cost.input + cost.output + cost.cacheRead + cost.cacheWrite;
    }

    static String apiKey(Model model, ImagesOptions options) {
        if (options.apiKey != null && !options.apiKey.isBlank()) return options.apiKey;
        String resolved = Credentials.resolve(model.provider, null, options.env);
        if (resolved == null || resolved.isBlank()) {
            throw new IllegalStateException("No API key for provider " + model.provider);
        }
        return resolved;
    }

    static Map<String, String> headers(String apiKey, Model model, ImagesOptions options) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Authorization", "Bearer " + apiKey);
        if (model.headers != null) headers.putAll(model.headers);
        if (options.headers != null) headers.putAll(options.headers);
        return headers;
    }
}
