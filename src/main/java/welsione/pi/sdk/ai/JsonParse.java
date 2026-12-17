package welsione.pi.sdk.ai;

import com.fasterxml.jackson.databind.JsonNode;
import welsione.pi.sdk.util.Json;

import java.util.Set;

/** Tolerant JSON repair/parsing helpers matching pi-ai's {@code utils/json-parse.js}. */
public final class JsonParse {
    private static final Set<Character> VALID_ESCAPES = Set.of('"', '\\', '/', 'b', 'f', 'n', 'r', 't');

    private JsonParse() {
    }

    /** Repair malformed JSON string literals: escape raw control characters and invalid escapes. */
    public static String repairJson(String json) {
        if (json == null) return null;
        StringBuilder repaired = new StringBuilder();
        boolean inString = false;
        for (int i = 0; i < json.length(); i++) {
            char c = json.charAt(i);
            if (!inString) {
                repaired.append(c);
                if (c == '"') inString = true;
                continue;
            }
            if (c == '"') {
                repaired.append(c);
                inString = false;
                continue;
            }
            if (c == '\\') {
                if (i + 1 >= json.length()) {
                    repaired.append("\\\\");
                    continue;
                }
                char next = json.charAt(i + 1);
                if (next == 'u') {
                    String unicode = i + 2 <= json.length() - 4 ? json.substring(i + 2, i + 6) : "";
                    if (unicode.matches("[0-9a-fA-F]{4}")) {
                        repaired.append("\\u").append(unicode);
                        i += 5;
                        continue;
                    }
                }
                if (VALID_ESCAPES.contains(next)) {
                    repaired.append('\\').append(next);
                    i += 1;
                    continue;
                }
                repaired.append("\\\\");
                continue;
            }
            if (c <= 0x1f) {
                switch (c) {
                    case '\b' -> repaired.append("\\b");
                    case '\f' -> repaired.append("\\f");
                    case '\n' -> repaired.append("\\n");
                    case '\r' -> repaired.append("\\r");
                    case '\t' -> repaired.append("\\t");
                    default -> repaired.append(String.format("\\u%04x", (int) c));
                }
            } else {
                repaired.append(c);
            }
        }
        return repaired.toString();
    }

    public static JsonNode parseJsonWithRepair(String json) {
        try {
            return Json.parse(json);
        } catch (RuntimeException error) {
            String repaired = repairJson(json);
            if (!repaired.equals(json)) return Json.parse(repaired);
            throw error;
        }
    }

    public record ToolCallArgumentParse(JsonNode arguments, String argumentsError) {
    }

    /** Parse finished tool-call arguments; malformed text becomes empty arguments plus an error string. */
    public static ToolCallArgumentParse parseToolCallArguments(String json) {
        if (json == null || json.trim().isEmpty()) {
            return new ToolCallArgumentParse(Json.MAPPER.createObjectNode(), null);
        }
        try {
            JsonNode parsed = parseJsonWithRepair(json);
            if (parsed == null || !parsed.isObject()) {
                throw new IllegalArgumentException("Tool arguments must be a JSON object");
            }
            return new ToolCallArgumentParse(parsed, null);
        } catch (Exception e) {
            String error = (e.getMessage() == null ? e.toString() : e.getMessage())
                    + "\n\nReceived arguments:\n" + json;
            return new ToolCallArgumentParse(Json.MAPPER.createObjectNode(), error);
        }
    }

    /** Parse potentially incomplete JSON during streaming, returning an empty object on failure. */
    public static JsonNode parseStreamingJson(String partialJson) {
        if (partialJson == null || partialJson.trim().isEmpty()) return Json.MAPPER.createObjectNode();
        try {
            return parseJsonWithRepair(partialJson);
        } catch (Exception ignored) {
        }
        String repaired = repairJson(partialJson);
        JsonNode closed = closeIncomplete(repaired);
        if (closed != null) return closed;
        return Json.MAPPER.createObjectNode();
    }

    static JsonNode closeIncomplete(String text) {
        if (text == null || text.trim().isEmpty()) return null;
        String trimmed = text.stripTrailing();
        // Trim partial trailing literals/numbers that cannot yet be closed.
        trimmed = trimIncompleteToken(trimmed);
        StringBuilder out = new StringBuilder();
        java.util.ArrayDeque<Character> stack = new java.util.ArrayDeque<>();
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            out.append(c);
            if (inString) {
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') inString = false;
                continue;
            }
            if (c == '"') inString = true;
            else if (c == '{') stack.push('}');
            else if (c == '[') stack.push(']');
            else if (c == '}' || c == ']') {
                if (!stack.isEmpty() && stack.peek() == c) stack.pop();
            }
        }
        if (inString) {
            if (escaped) out.append('\\');
            out.append('"');
        }
        String current = out.toString().stripTrailing();
        // Remove dangling comma, colon-and-pending-key, or key without value before closing.
        while (true) {
            if (current.endsWith(",")) {
                current = current.substring(0, current.length() - 1).stripTrailing();
                continue;
            }
            if (current.endsWith(":")) {
                current = current.substring(0, current.length() - 1).stripTrailing();
                current = removeTrailingStringKey(current);
                if (current.endsWith(",")) current = current.substring(0, current.length() - 1).stripTrailing();
                continue;
            }
            break;
        }
        StringBuilder closed = new StringBuilder(current);
        for (char closer : stack) closed.append(closer);
        try {
            return Json.parse(closed.toString());
        } catch (Exception ignored) {
        }
        try {
            return parseJsonWithRepair(closed.toString());
        } catch (Exception ignored) {
            return null;
        }
    }


    private static String removeTrailingStringKey(String text) {
        if (!text.endsWith("\"")) return text;
        int end = text.length() - 1;
        int i = end - 1;
        while (i >= 0) {
            char c = text.charAt(i);
            if (c == '"') {
                int backslashes = 0;
                int j = i - 1;
                while (j >= 0 && text.charAt(j) == '\\') {
                    backslashes++;
                    j--;
                }
                if (backslashes % 2 == 0) return text.substring(0, i).stripTrailing();
            }
            i--;
        }
        return text;
    }

    private static String trimIncompleteToken(String text) {
        if (text.isEmpty()) return text;
        char last = text.charAt(text.length() - 1);
        if (last == 'e' || last == 'E' || last == '-' || last == '+' || last == '.') {
            int end = text.length() - 1;
            boolean hasDigit = Character.isDigit(last);
            while (end > 0) {
                char c = text.charAt(end - 1);
                if (Character.isDigit(c) || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E') {
                    if (Character.isDigit(c)) hasDigit = true;
                    end--;
                } else break;
            }
            if (hasDigit && end < text.length() - 1) {
                // Avoid trimming a quoted string ending in e.g. "he"; only trim when the token is numeric.
                char beforeToken = end > 0 ? text.charAt(end - 1) : ' ';
                if (beforeToken == ':' || beforeToken == '[' || beforeToken == ',' || beforeToken == ' ' || end == 0
                        || Character.isDigit(beforeToken)) {
                    return text.substring(0, end);
                }
            }
            return text;
        }
        for (String literal : new String[]{"true", "false", "null"}) {
            for (int len = 1; len < literal.length(); len++) {
                if (text.endsWith(literal.substring(0, len))) {
                    String prefix = literal.substring(0, len);
                    int start = text.length() - len;
                    if (start == 0 || !Character.isLetterOrDigit(text.charAt(start - 1))) {
                        return text.substring(0, start);
                    }
                }
            }
        }
        return text;
    }
}
