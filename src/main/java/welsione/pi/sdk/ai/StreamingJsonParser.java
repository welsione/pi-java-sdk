package welsione.pi.sdk.ai;

import com.fasterxml.jackson.databind.JsonNode;
import welsione.pi.sdk.util.Json;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Incremental tolerant JSON parsing of streamed text (pi's {@code StreamingJsonParser}).
 * {@link #snapshot()} returns plain JSON values representing the text read so far.
 */
public final class StreamingJsonParser {
    public record JsonChange(String kind, List<Object> path, JsonNode value, String text) {
    }

    private final StringBuilder text = new StringBuilder();
    private JsonNode snapshot;
    private boolean dirty;

    public List<JsonChange> append(String delta) {
        List<JsonChange> changes = new ArrayList<>();
        if (delta == null || delta.isEmpty()) return changes;
        JsonNode before = snapshot == null ? null : snapshot.deepCopy();
        text.append(delta);
        dirty = true;
        JsonNode after = computeSnapshot();
        snapshot = after;
        if (after != null) diff(before, after, new ArrayList<>(), changes);
        return changes;
    }

    public JsonNode snapshot() {
        if (dirty || (snapshot == null && text.length() > 0)) {
            snapshot = computeSnapshot();
            dirty = false;
        }
        return snapshot == null ? null : snapshot.deepCopy();
    }

    public String text() {
        return text.toString();
    }

    private JsonNode computeSnapshot() {
        if (text.length() == 0) return null;
        try {
            return Json.MAPPER.readTree(text.toString());
        } catch (Exception ignored) {
        }
        JsonNode parsed = JsonParse.parseStreamingJson(text.toString());
        if (parsed == null || parsed.isMissingNode()) return null;
        if (parsed.isObject() && parsed.isEmpty() && !text.toString().trim().startsWith("{")) return null;
        return parsed;
    }

    private static void diff(JsonNode before, JsonNode after, List<Object> path, List<JsonChange> changes) {
        if (after == null) return;
        if (before == null) {
            changes.add(new JsonChange("set", List.copyOf(path), after.deepCopy(), null));
            return;
        }
        if (before.equals(after)) return;
        if (before.isObject() && after.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = after.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                JsonNode old = before.get(entry.getKey());
                path.add(entry.getKey());
                if (old != null && old.isTextual() && entry.getValue().isTextual()
                        && entry.getValue().asText().startsWith(old.asText())) {
                    String appended = entry.getValue().asText().substring(old.asText().length());
                    if (!appended.isEmpty()) {
                        changes.add(new JsonChange("append", List.copyOf(path), null, appended));
                    }
                } else {
                    diff(old, entry.getValue(), path, changes);
                }
                path.remove(path.size() - 1);
            }
            return;
        }
        if (before.isArray() && after.isArray()) {
            for (int i = 0; i < after.size(); i++) {
                JsonNode old = i < before.size() ? before.get(i) : null;
                path.add(i);
                diff(old, after.get(i), path, changes);
                path.remove(path.size() - 1);
            }
            return;
        }
        if (before.isTextual() && after.isTextual() && after.asText().startsWith(before.asText())) {
            String appended = after.asText().substring(before.asText().length());
            if (!appended.isEmpty()) changes.add(new JsonChange("append", List.copyOf(path), null, appended));
            return;
        }
        changes.add(new JsonChange("set", List.copyOf(path), after.deepCopy(), null));
    }
}
