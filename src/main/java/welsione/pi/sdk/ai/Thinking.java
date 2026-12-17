package welsione.pi.sdk.ai;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Thinking-level capability helpers matching pi-ai's exported functions. */
public final class Thinking {
    private static final List<ThinkingLevel> EXTENDED = List.of(
            ThinkingLevel.OFF, ThinkingLevel.MINIMAL, ThinkingLevel.LOW, ThinkingLevel.MEDIUM,
            ThinkingLevel.HIGH, ThinkingLevel.XHIGH, ThinkingLevel.MAX);

    private Thinking() {
    }

    public static List<String> getSupportedThinkingLevels(Model model) {
        List<String> levels = new ArrayList<>();
        if (model == null || !model.reasoning) {
            levels.add("off");
            return levels;
        }
        for (ThinkingLevel level : EXTENDED) {
            String key = level.wire();
            boolean excluded = false;
            if (model.thinkingLevelMap != null) {
                if (model.thinkingLevelMap.containsKey(key) && model.thinkingLevelMap.get(key) == null) {
                    excluded = true;
                }
                if (level == ThinkingLevel.XHIGH || level == ThinkingLevel.MAX) {
                    Object mapped = model.thinkingLevelMap.get(key);
                    if (mapped == null) excluded = true;
                }
            } else if (level == ThinkingLevel.XHIGH || level == ThinkingLevel.MAX) {
                excluded = true;
            }
            if (!excluded) levels.add(key);
        }
        return levels;
    }

    public static String clampThinkingLevel(Model model, String level) {
        List<String> available = getSupportedThinkingLevels(model);
        if (available.contains(level)) return level;
        int requested = -1;
        for (int i = 0; i < EXTENDED.size(); i++) {
            if (EXTENDED.get(i).wire().equals(level)) {
                requested = i;
                break;
            }
        }
        if (requested == -1) return available.isEmpty() ? "off" : available.get(0);
        for (int i = requested; i < EXTENDED.size(); i++) {
            if (available.contains(EXTENDED.get(i).wire())) return EXTENDED.get(i).wire();
        }
        for (int i = requested - 1; i >= 0; i--) {
            if (available.contains(EXTENDED.get(i).wire())) return EXTENDED.get(i).wire();
        }
        return available.isEmpty() ? "off" : available.get(0);
    }

    public static boolean modelsAreEqual(Model a, Model b) {
        if (a == null || b == null) return false;
        return getModelType(a).equals(getModelType(b)) && String.valueOf(a.id).equals(String.valueOf(b.id))
                && String.valueOf(a.provider).equals(String.valueOf(b.provider));
    }

    public static String getModelType(Model model) {
        return model == null || model.type == null || model.type.isBlank() ? "chat" : model.type;
    }

    public static boolean isModelType(Model model, String type) {
        return getModelType(model).equals(type);
    }

    /** Parse a wire thinking-level string to enum, returning null for unknown/blank values. */
    public static ThinkingLevel parseThinkingLevel(String value) {
        if (value == null || value.isBlank()) return null;
        for (ThinkingLevel level : ThinkingLevel.values()) {
            if (level.wire().equalsIgnoreCase(value)) return level;
        }
        return null;
    }
}
