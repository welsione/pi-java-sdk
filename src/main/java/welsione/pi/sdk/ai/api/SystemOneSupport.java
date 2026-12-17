package welsione.pi.sdk.ai.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import welsione.pi.sdk.ai.ClassifierContext;
import welsione.pi.sdk.ai.ClassifierOptions;
import welsione.pi.sdk.ai.ClassifierResult;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.ImageHttp;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.Usage;
import welsione.pi.sdk.util.Json;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Shared System One transport logic (typesafe-system-one & cloudflare-workers-ai-system-one). */
final class SystemOneSupport {
    private SystemOneSupport() {
    }

    static ClassifierResult classify(String label, String api, boolean cloudflare, Model model,
                                     ClassifierContext context, ClassifierOptions options) {
        ClassifierResult output = new ClassifierResult();
        output.api = model.api;
        output.provider = model.provider;
        output.model = model.id;
        ClassifierOptions opts = options == null ? new ClassifierOptions() : options;
        try {
            if (!api.equals(model.api)) throw new IllegalStateException("Unsupported classifier API: " + model.api);
            ObjectNode request = wireRequest(context);
            Map<String, String> extraHeaders = null;
            List<Content.ImageContent> images = context.images == null ? List.of() : context.images;
            if (!images.isEmpty()) {
                if (model.input == null || !model.input.contains("image")) {
                    throw new IllegalStateException(label + " does not support image input for " + model.id);
                }
                boolean openRouter = !cloudflare && (model.provider != null && model.provider.toLowerCase().contains("openrouter")
                        || model.baseUrl != null && model.baseUrl.contains("openrouter.ai"));
                String detectedImageInput;
                boolean detectedOptInHeader;
                if (cloudflare) {
                    detectedImageInput = model.id.startsWith("@cf/cloudflare/clef") ? "images" : "assets";
                    detectedOptInHeader = false;
                } else if (openRouter) {
                    detectedImageInput = "state-image-urls";
                    detectedOptInHeader = false;
                } else {
                    detectedImageInput = "assets";
                    detectedOptInHeader = true;
                }
                String imageInput = detectedImageInput;
                if (model.compat != null && model.compat.get("imageInput") != null) {
                    imageInput = String.valueOf(model.compat.get("imageInput"));
                }
                boolean optInHeader = detectedOptInHeader;
                if (model.compat != null && model.compat.get("sendImageOptInHeader") instanceof Boolean b) {
                    optInHeader = b;
                }
                addImages(label, model, imageInput, images, request);
                if (optInHeader) {
                    extraHeaders = new LinkedHashMap<>();
                    extraHeaders.put("TypeSafe-Danger-Zone-Images", "true");
                }
            }
            if (extraHeaders == null && model.headers != null) {
                extraHeaders = new LinkedHashMap<>();
            }
            String apiKey = PiImageApi.apiKey(model, toImageOptions(opts));
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("Authorization", "Bearer " + apiKey);
            if (model.headers != null) headers.putAll(model.headers);
            if (opts.headers != null) headers.putAll(opts.headers);
            if (extraHeaders != null) {
                for (Map.Entry<String, String> e : extraHeaders.entrySet()) {
                    headers.putIfAbsent(e.getKey(), e.getValue());
                }
            }
            ObjectNode payload = Json.MAPPER.createObjectNode();
            payload.put("model", model.id);
            if (cloudflare) {
                payload.set("input", request);
            } else {
                payload.setAll(request);
            }
            String suffix = cloudflare ? "/run" : "/systemone";
            JsonNode body = ImageHttp.postJson(model.baseUrl.replaceAll("/+$", "") + suffix, payload, headers,
                    opts.timeoutMs != null ? opts.timeoutMs : 60_000L, opts.signal, model, opts.onPayload, opts.onResponse);
            if (!body.isObject()) throw new IllegalStateException(label + " returned an unexpected response");
            JsonNode result = cloudflare ? unwrapCloudflare(label, body) : body;
            String id = ClassifierSupport.stringOf(result, "id");
            if (id != null && !id.isEmpty()) output.responseId = id;
            JsonNode usageNode = result.get("usage");
            Usage usage = ClassifierSupport.parseSnakeUsage(usageNode, model);
            if (usage != null) {
                if (usageNode != null && usageNode.path("cost").isNumber()) {
                    usage.cost.total = usageNode.get("cost").asDouble();
                    usage.cost.totalFromProvider = true;
                }
                output.usage = usage;
            }
            output.answers = parseAnswers(label, result.get("answers"), context);
            return output;
        } catch (Exception e) {
            output.answers.clear();
            output.stopReason = opts.signal != null && opts.signal.isCancelled() ? "aborted" : "error";
            output.errorMessage = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return output;
        }
    }

    private static welsione.pi.sdk.ai.ImagesOptions toImageOptions(ClassifierOptions options) {
        var o = new welsione.pi.sdk.ai.ImagesOptions();
        o.apiKey = options.apiKey;
        o.env = options.env;
        o.headers = options.headers;
        o.signal = options.signal;
        o.timeoutMs = options.timeoutMs;
        return o;
    }

    private static ObjectNode wireRequest(ClassifierContext context) {
        ObjectNode request = Json.MAPPER.createObjectNode();
        if (context.state != null) request.set("state", Json.MAPPER.valueToTree(context.state));
        ObjectNode questions = request.putObject("questions");
        for (Map.Entry<String, Map<String, Object>> entry : context.questions.entrySet()) {
            ObjectNode q = Json.MAPPER.valueToTree(entry.getValue());
            if ("bool".equals(String.valueOf(entry.getValue().get("type")))) q.put("type", "noul");
            questions.set(entry.getKey(), q);
        }
        return request;
    }

    private static void addImages(String label, Model model, String inputMode, List<Content.ImageContent> images,
                                  ObjectNode request) {
        if ("images".equals(inputMode)) {
            if (images.size() > 4) {
                throw new IllegalStateException(label + " accepts at most 4 images for " + model.id + ", got " + images.size());
            }
            ArrayNode arr = model.baseUrl == null ? request.putArray("images") : request.putArray("images");
            for (Content.ImageContent image : images) {
                if (!List.of("image/png", "image/jpeg", "image/webp").contains(image.mimeType)) {
                    throw new IllegalStateException(label + " accepts PNG, JPEG, and WebP images for " + model.id
                            + ", got " + image.mimeType);
                }
                arr.add("data:" + image.mimeType + ";base64," + image.data);
            }
            return;
        }
        if ("state-image-urls".equals(inputMode)) {
            ArrayNode state = Json.MAPPER.createArrayNode();
            for (Content.ImageContent image : images) {
                ObjectNode part = state.addObject();
                part.put("type", "image_url");
                part.putObject("image_url").put("url", "data:" + image.mimeType + ";base64," + image.data);
            }
            if (request.has("state")) state.add(request.get("state"));
            request.set("state", state);
            return;
        }
        ObjectNode assets = Json.MAPPER.createObjectNode();
        ArrayNode names = Json.MAPPER.createArrayNode();
        for (int i = 0; i < images.size(); i++) {
            Content.ImageContent image = images.get(i);
            String format;
            if ("image/png".equals(image.mimeType)) format = "png";
            else if ("image/jpeg".equals(image.mimeType)) format = "jpeg";
            else throw new IllegalStateException(label + " accepts PNG and JPEG images for " + model.id
                        + ", got " + image.mimeType);
            String name = "<image-" + (i + 1) + ">";
            names.add(name);
            ObjectNode asset = assets.putObject(name);
            asset.put("type", "image");
            asset.put("format", format);
            asset.put("data_base64", image.data);
        }
        request.set("assets", assets);
        ArrayNode state = Json.MAPPER.createArrayNode();
        state.addAll(names);
        if (request.has("state")) state.add(request.get("state"));
        request.set("state", state);
    }

    private static JsonNode unwrapCloudflare(String label, JsonNode body) {
        if (body.path("success").isBoolean() && !body.get("success").asBoolean()) {
            StringBuilder message = new StringBuilder();
            JsonNode errors = body.get("errors");
            if (errors != null && errors.isArray()) {
                for (JsonNode error : errors) {
                    if (error.isObject() && error.path("message").isTextual()) {
                        if (message.length() > 0) message.append("; ");
                        message.append(error.get("message").asText());
                    }
                }
            }
            throw new IllegalStateException(label + " error: " + (message.length() > 0 ? message : "request failed"));
        }
        JsonNode result = body.get("result");
        if (result == null || !result.isObject()) throw new IllegalStateException(label + " returned an unexpected response");
        if (result.has("answers")) return result;
        if (!"Completed".equals(result.path("state").asText())) {
            throw new IllegalStateException(label + " run did not complete (state: " + result.path("state").asText("unknown") + ")");
        }
        JsonNode nested = result.get("result");
        if (nested == null || !nested.isObject()) throw new IllegalStateException(label + " returned an unexpected response");
        return nested;
    }

    private static Map<String, Object> parseAnswers(String label, JsonNode value, ClassifierContext context) {
        if (value == null || !value.isObject()) throw new IllegalStateException(label + " returned an unexpected response");
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Object>> entry : context.questions.entrySet()) {
            String id = entry.getKey();
            JsonNode answer = value.get(id);
            if (answer == null || !answer.isObject()) throw new IllegalStateException(label + " did not return an answer for " + id);
            String type = String.valueOf(entry.getValue().get("type"));
            Map<String, Object> parsed = new LinkedHashMap<>();
            if ("choice".equals(type)) {
                String choice = ClassifierSupport.stringOf(answer, "choice");
                if (!"choice".equals(answer.path("type").asText()) || choice == null) {
                    throw new IllegalStateException(label + " did not return a choice answer for " + id);
                }
                parsed.put("type", "choice");
                parsed.put("choice", choice);
                parsed.put("probabilities", ClassifierSupport.parseProbabilities(answer.get("probabilities"), id));
                parsed.put("confidence", ClassifierSupport.requiredNumber(answer.get("confidence"), "confidence for " + id));
            } else if ("score".equals(type)) {
                if (!"score".equals(answer.path("type").asText())) {
                    throw new IllegalStateException(label + " did not return a score answer for " + id);
                }
                parsed.put("type", "score");
                parsed.put("score", ClassifierSupport.requiredNumber(answer.get("score"), "score for " + id));
                parsed.put("confidence", ClassifierSupport.requiredNumber(answer.get("confidence"), "confidence for " + id));
            } else {
                if (!"noul".equals(answer.path("type").asText())) {
                    throw new IllegalStateException(label + " did not return a bool answer for " + id);
                }
                parsed.put("type", "bool");
                parsed.put("probability", ClassifierSupport.requiredNumber(answer.get("noul"), "probability for " + id));
            }
            out.put(id, parsed);
        }
        return out;
    }
}
