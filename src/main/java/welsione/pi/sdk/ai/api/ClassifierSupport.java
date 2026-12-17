package welsione.pi.sdk.ai.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.Usage;
import welsione.pi.sdk.util.Json;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/** Shared helpers for classifier API adapters. */
final class ClassifierSupport {
    private ClassifierSupport() {
    }

    static JsonNode post(String url, Object body, Model model, welsione.pi.sdk.ai.ClassifierOptions options) throws Exception {
        var opts = options == null ? new welsione.pi.sdk.ai.ClassifierOptions() : options;
        String apiKey = PiImageApi.apiKey(model, toImageOptions(opts));
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Authorization", "Bearer " + apiKey);
        if (model.headers != null) headers.putAll(model.headers);
        if (opts.headers != null) headers.putAll(opts.headers);
        return welsione.pi.sdk.ai.ImageHttp.postJson(url, body, headers,
                opts.timeoutMs != null ? opts.timeoutMs : 60_000L, opts.signal, model, opts.onPayload, opts.onResponse);
    }

    private static welsione.pi.sdk.ai.ImagesOptions toImageOptions(welsione.pi.sdk.ai.ClassifierOptions options) {
        welsione.pi.sdk.ai.ImagesOptions o = new welsione.pi.sdk.ai.ImagesOptions();
        o.apiKey = options.apiKey;
        o.env = options.env;
        o.headers = options.headers;
        o.signal = options.signal;
        o.timeoutMs = options.timeoutMs;
        return o;
    }

    static double requiredNumber(JsonNode value, String field) {
        if (value == null || !value.isNumber() || !Double.isFinite(value.asDouble())) {
            throw new IllegalStateException("Classifier returned an invalid " + field);
        }
        return value.asDouble();
    }

    static double unitInterval(JsonNode value, String field) {
        double n = requiredNumber(value, field);
        if (n < 0 || n > 1) throw new IllegalStateException("Classifier returned out-of-range " + field + ": " + n);
        return n;
    }

    static Map<String, Object> parseProbabilities(JsonNode probabilities, String id) {
        if (probabilities == null || !probabilities.isObject()) {
            throw new IllegalStateException("Classifier returned invalid probabilities for " + id);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        Iterator<Map.Entry<String, JsonNode>> it = probabilities.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> entry = it.next();
            out.put(entry.getKey(), requiredNumber(entry.getValue(), "probability for " + id + "." + entry.getKey()));
        }
        return out;
    }

    /** Parse snake_case {@code {input_tokens, output_tokens, input_tokens_details}} usage (OpenAI style). */
    static Usage parseSnakeUsage(JsonNode value, Model model) {
        if (value == null || !value.isObject()) return null;
        if (!value.has("input_tokens") && !value.has("output_tokens")) return null;
        return buildUsage(value.path("input_tokens").asLong(0), value.path("output_tokens").asLong(0),
                value.path("input_tokens_details").path("cached_tokens").asLong(0),
                value.path("input_tokens_details").path("cache_write_tokens").asLong(0), model);
    }

    /** Parse camelCase pi usage ({@code input, output, cacheRead, cacheWrite, cost}). */
    static Usage parsePiUsage(JsonNode value, Model model) {
        if (value == null || !value.isObject()) return null;
        boolean hasTokens = value.path("input").isNumber() || value.path("output").isNumber();
        JsonNode costNode = value.get("cost");
        boolean hasCost = costNode != null && costNode.isObject() && costNode.path("total").isNumber();
        if (!hasTokens && !hasCost) return null;
        Usage usage = new Usage(
                Math.max(0, value.path("input").asLong(0)),
                Math.max(0, value.path("output").asLong(0)),
                Math.max(0, value.path("cacheRead").asLong(0)),
                Math.max(0, value.path("cacheWrite").asLong(0)));
        usage.totalTokens = value.path("totalTokens").isNumber()
                ? Math.max(0, value.get("totalTokens").asLong())
                : usage.input + usage.output + usage.cacheRead + usage.cacheWrite;
        applyCost(usage, model);
        if (hasCost) {
            usage.cost.total = costNode.get("total").asDouble();
            usage.cost.totalFromProvider = true;
        }
        return usage;
    }

    private static Usage buildUsage(long totalInputRaw, long outputRaw, long cachedRaw, long writeRaw, Model model) {
        long totalInput = Math.max(0, totalInputRaw);
        long output = Math.max(0, outputRaw);
        long cacheRead = Math.min(Math.max(0, cachedRaw), totalInput);
        long cacheWrite = Math.min(Math.max(0, writeRaw), totalInput - cacheRead);
        Usage usage = new Usage(totalInput - cacheRead - cacheWrite, output, cacheRead, cacheWrite);
        usage.totalTokens = totalInput + output;
        applyCost(usage, model);
        return usage;
    }

    static void applyCost(Usage usage, Model model) {
        if (model.cost == null) return;
        usage.cost.input = usage.input / 1_000_000.0 * model.cost.input;
        usage.cost.output = usage.output / 1_000_000.0 * model.cost.output;
        usage.cost.cacheRead = usage.cacheRead / 1_000_000.0 * model.cost.cacheRead;
        usage.cost.cacheWrite = usage.cacheWrite / 1_000_000.0 * model.cost.cacheWrite;
        usage.cost.total = usage.cost.input + usage.cost.output + usage.cost.cacheRead + usage.cost.cacheWrite;
    }

    static welsione.pi.sdk.ai.ClassifierResult error(welsione.pi.sdk.ai.ClassifierResult result, int status, String message,
                                                welsione.pi.sdk.ai.ClassifierOptions options) {
        result.answers.clear();
        result.stopReason = options != null && options.signal != null && options.signal.isCancelled() ? "aborted" : "error";
        result.errorMessage = status > 0 ? "HTTP " + status + ": " + message : message;
        return result;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }

    static String stringOf(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v != null && v.isTextual() ? v.asText() : null;
    }

    static ObjectNode newResultNode() {
        return Json.MAPPER.createObjectNode();
    }
}
