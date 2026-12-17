package welsione.pi.sdk.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;

/** Frontmatter parsing helpers (pi's {@code parseFrontmatter} / {@code stripFrontmatter}). */
public final class Frontmatter {

    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());

    public record Parsed(JsonNode frontmatter, String body) {
    }

    private Frontmatter() {
    }

    /** Parse YAML frontmatter between leading {@code ---} markers; returns empty frontmatter when absent. */
    public static Parsed parse(String content) {
        String text = content == null ? "" : content;
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        String trimmed = text.stripLeading();
        if (!trimmed.startsWith("---")) {
            return new Parsed(null, text);
        }
        int firstLineEnd = trimmed.indexOf('\n');
        if (firstLineEnd < 0) {
            return new Parsed(null, text);
        }
        int closing = trimmed.indexOf("\n---", firstLineEnd);
        if (closing < 0) {
            return new Parsed(null, text);
        }
        String yaml = trimmed.substring(firstLineEnd + 1, closing);
        String body = trimmed.substring(closing + 4);
        if (body.startsWith("\n")) {
            body = body.substring(1);
        }
        try {
            JsonNode parsed = YAML.readTree(yaml);
            return new Parsed(parsed, body);
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid frontmatter: " + e.getMessage(), e);
        }
    }

    /** Alias matching pi's exported {@code parseFrontmatter}. */
    public static Parsed parseFrontmatter(String content) {
        return parse(content);
    }

    /** Remove frontmatter from content (pi's {@code stripFrontmatter}). */
    public static String strip(String content) {
        return parse(content).body();
    }

    /** Alias matching pi's exported {@code stripFrontmatter}. */
    public static String stripFrontmatter(String content) {
        return strip(content);
    }
}
