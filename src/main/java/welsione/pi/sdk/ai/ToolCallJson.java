package welsione.pi.sdk.ai;

import com.fasterxml.jackson.databind.JsonNode;
import welsione.pi.sdk.util.Json;

/**
 * Finalizes streamed tool-call arguments: the provider sends argument JSON in fragments;
 * when the call completes, the fragments are parsed. pi's Anthropic adapter salvages
 * truncated JSON with a repair parser; this port records an {@code argumentsError} instead,
 * which makes argument validation fail with the model's text (pi's contract for
 * {@code ToolCall.argumentsError}).
 */
public final class ToolCallJson {

    private ToolCallJson() {
    }

    /** Parse accumulated argument JSON into the call; set {@code argumentsError} when invalid. */
    public static void finalizeArguments(Content.ToolCall call, String json) {
        String trimmed = json == null ? "" : json.trim();
        if (trimmed.isEmpty()) {
            call.arguments = Json.MAPPER.createObjectNode();
            return;
        }
        try {
            JsonNode parsed = Json.parse(trimmed);
            if (parsed.isObject()) {
                call.arguments = parsed;
            } else {
                call.arguments = Json.MAPPER.createObjectNode();
                call.argumentsError = "Tool arguments were not a JSON object";
            }
        } catch (RuntimeException e) {
            call.arguments = Json.MAPPER.createObjectNode();
            call.argumentsError = "Tool arguments were not valid JSON: " + trimmed;
        }
    }
}