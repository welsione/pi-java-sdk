package welsione.pi.sdk.ai;

import welsione.pi.sdk.util.CancellationToken;

import java.util.Map;

/** Options for image generation (pi's {@code ImagesOptions}). */
public final class ImagesOptions {
    public String apiKey;
    public String aspectRatio;
    public String size;
    public String sessionId;
    public Map<String, Object> metadata;
    public CancellationToken signal;
    public Long timeoutMs;
    public Map<String, String> headers;
    public Map<String, String> env;
    public Integer maxRetries;
    /** Modify the request payload before sending; null keeps the payload unchanged. */
    public java.util.function.BiFunction<Object, Model, Object> onPayload;
    /** Provider HTTP response callback. */
    public java.util.function.BiConsumer<ProviderResponse, Model> onResponse;
}
