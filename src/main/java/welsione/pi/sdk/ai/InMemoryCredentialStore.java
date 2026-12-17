package welsione.pi.sdk.ai;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** In-memory credential store keyed by provider id (pi-ai's {@code InMemoryCredentialStore}). */
public final class InMemoryCredentialStore {
    public record CredentialInfo(String providerId, String type) {
    }

    private final Map<String, Map<String, Object>> credentials = new LinkedHashMap<>();

    public synchronized Map<String, Object> read(String providerId) {
        Map<String, Object> value = credentials.get(providerId);
        return value == null ? null : new LinkedHashMap<>(value);
    }

    public synchronized List<CredentialInfo> list() {
        List<CredentialInfo> result = new ArrayList<>();
        for (Map.Entry<String, Map<String, Object>> entry : credentials.entrySet()) {
            result.add(new CredentialInfo(entry.getKey(), String.valueOf(entry.getValue().get("type"))));
        }
        return result;
    }

    public synchronized Map<String, Object> modify(String providerId,
                                                   java.util.function.Function<Map<String, Object>, Map<String, Object>> fn) {
        Map<String, Object> current = credentials.get(providerId);
        Map<String, Object> next = fn.apply(current == null ? null : new LinkedHashMap<>(current));
        if (next != null) credentials.put(providerId, new LinkedHashMap<>(next));
        return next != null ? new LinkedHashMap<>(next) : current;
    }

    public synchronized void delete(String providerId) {
        credentials.remove(providerId);
    }
}
