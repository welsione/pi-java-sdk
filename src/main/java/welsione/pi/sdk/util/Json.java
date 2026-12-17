package welsione.pi.sdk.util;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Map;

/**
 * Shared Jackson configuration for the SDK.
 *
 * <p>Ported surface: pi uses {@code JSON.parse(JSON.stringify(...))} round-trips for
 * tool-declaration comparison; {@link #canonicalJson} provides the same guarantee in Java
 * (drops nothing, stable key order is not required — equality is by parsed tree).</p>
 */
public final class Json {

    /** Mapper used for SDK wire types: unknown fields tolerated, nulls omitted on write. */
    public static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .setSerializationInclusion(JsonInclude.Include.NON_NULL);

    /** Writer that omits nulls (session entries and provider payloads must stay compact). */
    public static final ObjectWriter WRITER = MAPPER.writerFor(JsonNode.class);

    static {
        // Wire-type deserializers switch on pi's discriminator fields (role/type). They are
        // registered here rather than via interface annotations, which Jackson would inherit
        // into every implementing class and recurse through.
        try {
            com.fasterxml.jackson.databind.module.SimpleModule module = new com.fasterxml.jackson.databind.module.SimpleModule();
            module.addDeserializer(welsione.pi.sdk.ai.Message.class, new welsione.pi.sdk.ai.Message.MessageDeserializer());
            module.addDeserializer(welsione.pi.sdk.ai.Content.class, new welsione.pi.sdk.ai.Content.ContentDeserializer());
            MAPPER.registerModule(module);
        } catch (RuntimeException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private Json() {
    }

    public static ObjectMapper mapper() {
        return MAPPER;
    }

    /** Parse a JSON document. Throws {@link JsonException} with context on failure. */
    public static JsonNode parse(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new JsonException("Invalid JSON: " + e.getMessage(), e);
        }
    }

    /** Parse a JSON document into a typed value. */
    public static <T> T parse(String json, TypeReference<T> type) {
        try {
            return MAPPER.readValue(json, type);
        } catch (Exception e) {
            throw new JsonException("Invalid JSON: " + e.getMessage(), e);
        }
    }

    /** Serialize any value to a JSON string (nulls omitted). */
    public static String stringify(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (Exception e) {
            throw new JsonException("Could not serialize value: " + e.getMessage(), e);
        }
    }

    /** Serialize any value to pretty JSON. */
    public static String prettyStringify(Object value) {
        try {
            return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(value);
        } catch (Exception e) {
            throw new JsonException("Could not serialize value: " + e.getMessage(), e);
        }
    }

    /** Deep-copy a JSON node through serialization, like the TS {@code JSON.parse(JSON.stringify(x))} idiom. */
    public static JsonNode canonical(JsonNode node) {
        if (node == null || node.isNull()) {
            return MAPPER.nullNode();
        }
        return parse(node.toString());
    }

    /** Convert a Java value to a JSON node. */
    public static JsonNode valueToNode(Object value) {
        return MAPPER.valueToTree(value);
    }

    /** Convert a JSON node to a plain {@code Map}/{@code List} structure. */
    public static Object toPlain(Object node) {
        return MAPPER.convertValue(node, Object.class);
    }

    /** Read a JSONL file's lines as parsed nodes, skipping blank lines. */
    public static List<JsonNode> parseJsonl(String content) {
        List<JsonNode> result = new java.util.ArrayList<>();
        for (String line : content.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            result.add(parse(trimmed));
        }
        return result;
    }

    /** Convenience: create an empty object node. */
    public static ObjectNode objectNode() {
        return MAPPER.createObjectNode();
    }

    /** Runtime exception wrapper for JSON failures. */
    public static class JsonException extends RuntimeException {
        public JsonException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** Unused-import guard for Map (kept for future helpers). */
    @SuppressWarnings("unused")
    private static Map<String, String> unused;
}