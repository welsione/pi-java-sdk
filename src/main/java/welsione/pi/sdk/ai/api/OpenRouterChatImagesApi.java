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
import welsione.pi.sdk.util.Json;

import java.util.Map;

/** OpenRouter chat-completions image generation ({@code POST /chat/completions}). */
public final class OpenRouterChatImagesApi implements ImageApi {
    @Override
    public AssistantImages generateImages(Model model, ImagesContext context, ImagesOptions options) {
        AssistantImages output = new AssistantImages();
        output.api = model.api;
        output.provider = model.provider;
        output.model = model.id;
        ImagesOptions opts = options == null ? new ImagesOptions() : options;
        try {
            ArrayNode content = Json.MAPPER.createArrayNode();
            for (Content item : context.input) {
                if (item instanceof Content.TextContent text) {
                    content.addObject().put("type", "text").put("text", text.text == null ? "" : text.text);
                } else if (item instanceof Content.ImageContent image) {
                    ObjectNode node = content.addObject();
                    node.put("type", "image_url");
                    node.putObject("image_url").put("url", "data:" + image.mimeType + ";base64," + image.data);
                }
            }
            ObjectNode params = Json.MAPPER.createObjectNode();
            params.put("model", model.id);
            ObjectNode message = params.putArray("messages").addObject();
            message.put("role", "user");
            message.set("content", content);
            params.put("stream", false);
            ArrayNode modalities = params.putArray("modalities");
            modalities.add("image");
            if (model.output != null && model.output.contains("text")) {
                modalities.add("text");
            }
            if (opts.aspectRatio != null || opts.size != null) {
                ObjectNode config = params.putObject("image_config");
                if (opts.aspectRatio != null) config.put("aspect_ratio", opts.aspectRatio);
                if (opts.size != null) config.put("image_size", opts.size);
            }
            String apiKey = PiImageApi.apiKey(model, opts);
            Map<String, String> headers = PiImageApi.headers(apiKey, model, opts);
            JsonNode body = ImageHttp.postJson(model.baseUrl.replaceAll("/+$", "") + "/chat/completions", params, headers,
                    opts.timeoutMs != null ? opts.timeoutMs : 120_000L, opts.signal, model, opts.onPayload, opts.onResponse);
            if (body.path("id").isTextual()) output.responseId = body.get("id").asText();
            if (body.has("usage") && body.get("usage").isObject()) {
                output.usage = OpenRouterImagesApi.parseUsage(body.get("usage"), model);
            }
            JsonNode choices = body.path("choices");
            if (!choices.isArray() || choices.size() == 0) {
                throw new IllegalStateException("Provider returned no choices");
            }
            JsonNode choice = choices.get(0);
            if (choice.has("error") && !choice.get("error").isNull()) {
                throw new IllegalStateException(choice.get("error").toString());
            }
            JsonNode messageNode = choice.path("message");
            if (messageNode.path("content").isTextual() && !messageNode.get("content").asText().isEmpty()) {
                output.output.add(new Content.TextContent(messageNode.get("content").asText()));
            }
            JsonNode images = messageNode.path("images");
            if (images.isArray()) {
                for (JsonNode image : images) {
                    JsonNode urlNode = image.path("image_url");
                    String url = urlNode.isTextual() ? urlNode.asText() : urlNode.path("url").asText("");
                    if (url.isEmpty()) continue;
                    Content.DataUrlBlob blob = OpenRouterImagesApi.parseDataUrl(url);
                    if (blob != null) output.output.add(new Content.ImageContent(blob.data(), blob.mimeType()));
                }
            }
            return output;
        } catch (Exception e) {
            output.stopReason = opts.signal != null && opts.signal.isCancelled() ? "aborted" : "error";
            output.errorMessage = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return output;
        }
    }
}
