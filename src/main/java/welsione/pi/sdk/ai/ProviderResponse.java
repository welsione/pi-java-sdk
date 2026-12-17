package welsione.pi.sdk.ai;

import java.util.LinkedHashMap;
import java.util.Map;

/** Provider HTTP response metadata passed to {@code onResponse} hooks (pi's {@code ProviderResponse}). */
public final class ProviderResponse {
    public final int status;
    public final Map<String, String> headers;

    public ProviderResponse(int status, Map<String, String> headers) {
        this.status = status;
        this.headers = headers == null ? new LinkedHashMap<>() : new LinkedHashMap<>(headers);
    }
}
