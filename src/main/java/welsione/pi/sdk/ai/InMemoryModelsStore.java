package welsione.pi.sdk.ai;

import welsione.pi.sdk.util.Json;

import java.util.LinkedHashMap;

/** In-memory persisted model catalog store (pi-ai's {@code InMemoryModelsStore}). */
public final class InMemoryModelsStore {
    public static final class ModelsEntry {
        public java.util.List<Model> models;
        public long checkedAt;
    }

    private final java.util.Map<String, Object> entries = new LinkedHashMap<>();

    public synchronized ModelsEntry readEntry(String providerId) {
        Object value = entries.get(providerId);
        if (!(value instanceof java.util.Map<?, ?> map)) return null;
        ModelsEntry entry = new ModelsEntry();
        Object models = map.get("models");
        if (models instanceof java.util.List<?> list) {
            java.util.List<Model> result = new java.util.ArrayList<>();
            for (Object item : list) {
                try {
                    result.add(welsione.pi.sdk.util.Json.MAPPER.convertValue(item, Model.class));
                } catch (RuntimeException ignored) {
                }
            }
            entry.models = result;
        }
        Object checkedAt = map.get("checkedAt");
        if (checkedAt instanceof Number n) entry.checkedAt = n.longValue();
        return entry;
    }

    public synchronized Object read(String providerId) {
        Object value = entries.get(providerId);
        if (value == null) return null;
        return Json.MAPPER.convertValue(value, Object.class);
    }

    public synchronized void write(String providerId, Object entry) {
        entries.put(providerId, entry == null ? null
                : Json.MAPPER.convertValue(entry, Object.class));
    }

    public synchronized void delete(String providerId) {
        entries.remove(providerId);
    }
}
