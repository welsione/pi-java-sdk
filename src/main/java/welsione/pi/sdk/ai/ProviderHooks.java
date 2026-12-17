package welsione.pi.sdk.ai;

import com.fasterxml.jackson.databind.JsonNode;
import welsione.pi.sdk.util.Json;

import java.util.LinkedHashMap;
import java.util.Map;

/** Applies provider request hooks ({@code transformHeaders/onPayload/onResponse/onProviderStreamEvent}). */
public final class ProviderHooks {
    private ProviderHooks() {
    }

    /** Apply {@code transformHeaders}, dropping null-valued headers (pi header deletion). */
    public static Map<String, String> headers(StreamOptions options, Model model, Map<String, String> headers) {
        Map<String, String> result = new LinkedHashMap<>();
        if (headers != null) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) result.put(entry.getKey(), entry.getValue());
            }
        }
        if (options != null && options.transformHeaders != null) {
            Map<String, String> transformed = options.transformHeaders.apply(result);
            if (transformed != null) {
                result = new LinkedHashMap<>();
                for (Map.Entry<String, String> entry : transformed.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null) {
                        result.put(entry.getKey(), entry.getValue());
                    }
                }
            }
        }
        return result;
    }

    /** Apply {@code onPayload}; null/undefined keeps the original payload. */
    public static Object payload(StreamOptions options, Model model, Object payload) {
        if (options == null || options.onPayload == null) return payload;
        Object replacement = options.onPayload.apply(payload, model);
        if (replacement == null) return payload;
        if (payload instanceof JsonNode && !(replacement instanceof JsonNode)) {
            return Json.valueToNode(replacement);
        }
        return replacement;
    }

    public static void response(StreamOptions options, Model model, int status, Map<String, String> headers) {
        if (options != null && options.onResponse != null) {
            options.onResponse.accept(new ProviderResponse(status, headers), model);
        }
    }

    public static void streamEvent(StreamOptions options, Model model, Object data) {
        if (options != null && options.onProviderStreamEvent != null) {
            options.onProviderStreamEvent.accept(data, model);
        }
    }
}
