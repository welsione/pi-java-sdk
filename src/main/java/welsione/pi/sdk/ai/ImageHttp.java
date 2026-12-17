package welsione.pi.sdk.ai;

import com.fasterxml.jackson.databind.JsonNode;
import welsione.pi.sdk.ai.PiHttp.ProviderHttpError;
import welsione.pi.sdk.util.Json;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Non-streaming JSON POST helper for image/classifier APIs built on OkHttp. */
public final class ImageHttp {
    private ImageHttp() {
    }

    public static JsonNode postJson(String url, Object body, Map<String, String> headers, long timeoutMs,
                                    welsione.pi.sdk.util.CancellationToken signal) throws IOException {
        return postJson(url, body, headers, timeoutMs, signal, null, null, null);
    }

    public static JsonNode postJson(String url, Object body, Map<String, String> headers, long timeoutMs,
                                    welsione.pi.sdk.util.CancellationToken signal, Model model,
                                    java.util.function.BiFunction<Object, Model, Object> onPayload,
                                    java.util.function.BiConsumer<ProviderResponse, Model> onResponse) throws IOException {
        if (onPayload != null && model != null) {
            Object replacement = onPayload.apply(body, model);
            if (replacement != null) body = replacement;
        }
        OkHttpClient client = PiHttp.client().newBuilder()
                .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .build();
        Request.Builder builder = new Request.Builder()
                .url(url)
                .post(RequestBody.create(Json.stringify(body), MediaType.parse("application/json; charset=utf-8")))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json");
        if (headers != null) {
            for (Map.Entry<String, String> header : headers.entrySet()) {
                if (header.getKey() != null && header.getValue() != null) {
                    builder.header(header.getKey(), header.getValue());
                }
            }
        }
        okhttp3.Call call = client.newCall(builder.build());
        if (signal != null) {
            signal.onCancel(call::cancel);
        }
        try (Response response = call.execute()) {
            Map<String, String> responseHeaders = new java.util.LinkedHashMap<>();
            for (String name : response.headers().names()) responseHeaders.put(name, response.header(name));
            if (onResponse != null && model != null) {
                onResponse.accept(new ProviderResponse(response.code(), responseHeaders), model);
            }
            String text = response.body() == null ? "" : response.body().string();
            if (!response.isSuccessful()) {
                throw new ProviderHttpError(response.code(), text.length() > 4000
                        ? text.substring(0, 4000) + "..." : text, url);
            }
            if (text.isBlank()) {
                return Json.MAPPER.createObjectNode();
            }
            return Json.parse(text);
        }
    }
}
