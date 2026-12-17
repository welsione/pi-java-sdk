package welsione.pi.sdk.ai;

import welsione.pi.sdk.util.CancellationToken;
import java.util.Map;

/** Options for classifier calls (pi's {@code ClassifierOptions}). */
public final class ClassifierOptions {
    public String apiKey;
    public Double temperature;
    public String sessionId;
    public CancellationToken signal;
    public Long timeoutMs;
    public Map<String, String> headers;
    public Map<String, String> env;
    /** Modify the request payload before sending; null keeps the payload unchanged. */
    public java.util.function.BiFunction<Object, Model, Object> onPayload;
    /** Provider HTTP response callback. */
    public java.util.function.BiConsumer<ProviderResponse, Model> onResponse;
}
