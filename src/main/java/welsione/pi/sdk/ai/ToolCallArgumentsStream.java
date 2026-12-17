package welsione.pi.sdk.ai;

import com.fasterxml.jackson.databind.JsonNode;
import welsione.pi.sdk.util.Json;

/** Tracks streamed arguments of one tool call (pi's {@code ToolCallArgumentsStream}). */
public final class ToolCallArgumentsStream {
    private String text = "";
    private StreamingJsonParser parser = new StreamingJsonParser();
    private JsonNode snapshot;
    private JsonNode arguments = Json.MAPPER.createObjectNode();

    public String text() {
        return text;
    }

    /** Append a piece of argument text and return the partial arguments object. */
    public JsonNode append(String delta) {
        text += delta;
        parser.append(delta);
        return partial();
    }

    public record ReplaceResult(String delta, JsonNode arguments) {
    }

    /** Replace the accumulated text with a provider snapshot; returns added delta when it extends. */
    public ReplaceResult replace(String nextText) {
        if (nextText.startsWith(text)) {
            String delta = nextText.substring(text.length());
            return new ReplaceResult(delta, delta.isEmpty() ? partial() : append(delta));
        }
        text = "";
        parser = new StreamingJsonParser();
        snapshot = null;
        arguments = Json.MAPPER.createObjectNode();
        return new ReplaceResult(null, append(nextText));
    }

    public JsonParse.ToolCallArgumentParse finish() {
        return JsonParse.parseToolCallArguments(text);
    }

    private JsonNode partial() {
        JsonNode next = parser.snapshot();
        if (next == snapshot) return arguments;
        snapshot = next == null ? null : next.deepCopy();
        arguments = snapshot != null && snapshot.isObject() ? snapshot : Json.MAPPER.createObjectNode();
        return arguments;
    }
}
