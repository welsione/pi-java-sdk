package welsione.pi.sdk.ai.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import welsione.pi.sdk.ai.AssistantImages;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.ImageApi;
import welsione.pi.sdk.ai.ImageHttp;
import welsione.pi.sdk.ai.ImagesContext;
import welsione.pi.sdk.ai.ImagesOptions;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.Usage;
import welsione.pi.sdk.util.Json;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** OpenRouter {@code POST /images} image generation (ai/openrouter-images.js). */
public final class OpenRouterImagesApi implements ImageApi {
    @Override
    public AssistantImages generateImages(Model model, ImagesContext context, ImagesOptions options) {
        AssistantImages output = new AssistantImages();
        output.api = model.api;
        output.provider = model.provider;
        output.model = model.id;
        ImagesOptions opts = options == null ? new ImagesOptions() : options;
        try {
            List<String> promptParts = new ArrayList<>();
            ArrayNode references = Json.MAPPER.createArrayNode();
            for (Content item : context.input) {
                if (item instanceof Content.TextContent text) {
                    promptParts.add(text.text == null ? "" : text.text);
                } else if (item instanceof Content.ImageContent image) {
                    ObjectNode ref = references.addObject();
                    ref.put("type", "image_url");
                    ref.putObject("image_url").put("url", "data:" + image.mimeType + ";base64," + image.data);
                }
            }
            String prompt = String.join("\n\n", promptParts).trim();
            if (prompt.isEmpty()) {
                throw new IllegalStateException("Image generation request requires a text prompt");
            }
            ObjectNode params = Json.MAPPER.createObjectNode();
            params.put("model", model.id);
            params.put("prompt", prompt);
            params.put("response_format", "b64_json");
            if (opts.aspectRatio != null) params.put("aspect_ratio", opts.aspectRatio);
            if (opts.size != null) params.put("resolution", opts.size);
            if (references.size() > 0) params.set("input_references", references);
            String apiKey = PiImageApi.apiKey(model, opts);
            Map<String, String> headers = PiImageApi.headers(apiKey, model, opts);
            JsonNode body = ImageHttp.postJson(model.baseUrl.replaceAll("/+$", "") + "/images", params, headers,
                    opts.timeoutMs != null ? opts.timeoutMs : 120_000L, opts.signal, model, opts.onPayload, opts.onResponse);
            if (body.has("usage") && body.get("usage").isObject()) {
                output.usage = parseUsage(body.get("usage"), model);
            }
            if (body.has("error") && !body.get("error").isNull()) {
                JsonNode err = body.get("error");
                throw new IllegalStateException(err.path("message").asText(err.toString()));
            }
            JsonNode data = body.path("data");
            if (!data.isArray() || data.size() == 0) {
                throw new IllegalStateException("Provider returned no images");
            }
            for (JsonNode item : data) {
                String b64 = item.path("b64_json").asText("");
                if (b64.isEmpty()) continue;
                Content.DataUrlBlob blob = parseDataUrl(b64);
                if (blob != null) {
                    output.output.add(new Content.ImageContent(blob.data(), blob.mimeType()));
                } else {
                    String mime = item.path("media_type").asText("");
                    if (mime.isEmpty()) throw new IllegalStateException("Provider returned an image without a media type");
                    output.output.add(new Content.ImageContent(b64, mime));
                }
            }
            if (output.output.isEmpty()) {
                throw new IllegalStateException("Provider returned no inline image data");
            }
            return output;
        } catch (Exception e) {
            output.stopReason = opts.signal != null && opts.signal.isCancelled() ? "aborted" : "error";
            output.errorMessage = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return output;
        }
    }

    static Content.DataUrlBlob parseDataUrl(String value) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^data:([^;]+);base64,(.+)$", java.util.regex.Pattern.DOTALL).matcher(value);
        if (!m.matches()) return null;
        return new Content.DataUrlBlob(m.group(1), m.group(2));
    }

    static Usage parseUsage(JsonNode value, Model model) {
        long prompt = Math.max(0, value.path("prompt_tokens").asLong(0));
        long completion = Math.max(0, value.path("completion_tokens").asLong(0));
        long cached = Math.max(0, value.path("prompt_tokens_details").path("cached_tokens").asLong(0));
        long cacheWrite = Math.max(0, value.path("prompt_tokens_details").path("cache_write_tokens").asLong(0));
        long cacheRead = cacheWrite > 0 ? Math.max(0, cached - cacheWrite) : cached;
        Usage usage = new Usage(Math.max(0, prompt - cacheRead - cacheWrite), completion, cacheRead, cacheWrite);
        usage.totalTokens = Math.max(usage.input + usage.output + usage.cacheRead + usage.cacheWrite,
                value.path("total_tokens").asLong(0));
        AnthropicApi.applyCost(model, assistantWithUsage(usage));
        if (value.path("cost").isNumber()) {
            usage.cost.total = value.get("cost").asDouble();
            usage.cost.totalFromProvider = true;
        }
        return usage;
    }

    private static welsione.pi.sdk.ai.Message.AssistantMessage assistantWithUsage(Usage usage) {
        var message = new welsione.pi.sdk.ai.Message.AssistantMessage();
        message.usage = usage;
        return message;
    }
}
