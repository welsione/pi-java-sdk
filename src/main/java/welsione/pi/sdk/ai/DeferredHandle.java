package welsione.pi.sdk.ai;

import com.fasterxml.jackson.databind.JsonNode;

/** Handle for a provider deferred response (pi's {@code DeferredHandle}). */
public final class DeferredHandle {
    public String provider;
    public String modelId;
    public String api;
    public String id;
    public Long expiresAt;
    public Long pollAfterMs;
    public JsonNode data;
}
