package welsione.pi.sdk.ai;

import java.util.List;
import java.util.Map;

/** Env/stored api-key auth descriptor (pi-ai's {@code envApiKeyAuth}). */
public final class ApiKeyAuth {
    public final String name;
    public final List<String> envVars;

    public ApiKeyAuth(String name, List<String> envVars) {
        this.name = name;
        this.envVars = envVars == null ? List.of() : List.copyOf(envVars);
    }

    public Map<String, Object> resolve(ProviderAuthContext ctx, Map<String, Object> credential) {
        if (credential != null && credential.get("key") instanceof String key && !key.isBlank()) {
            Map<String, Object> out = new java.util.LinkedHashMap<>();
            out.put("apiKey", key);
            out.put("source", "stored credential");
            return out;
        }
        for (String envVar : envVars) {
            String value = ctx == null ? System.getenv(envVar) : ctx.env(envVar);
            if (value != null && !value.isBlank()) {
                Map<String, Object> out = new java.util.LinkedHashMap<>();
                out.put("apiKey", value);
                out.put("source", envVar);
                return out;
            }
        }
        return null;
    }
}
