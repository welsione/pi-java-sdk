package welsione.pi.sdk.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import welsione.pi.sdk.agent.AgentTool;
import welsione.pi.sdk.util.Json;

import java.util.List;
import java.util.function.BiFunction;

/**
 * A named tool with its declaration and factory, the Java counterpart of pi's
 * {@code ToolDefinition}. Built-in tools are created per working directory.
 */
public final class ToolDefinition {

    public final String name;
    public final String description;
    public final JsonNode parameters;
    /** One-line snippet for the system prompt's tools section. */
    public final String promptSnippet;
    /** Guideline bullets contributed to the system prompt's rules section. */
    public final List<String> promptGuidelines;
    private final BiFunction<java.nio.file.Path, java.util.Map<String, Object>, AgentTool> factory;

    public ToolDefinition(String name, String description, JsonNode parameters, String promptSnippet,
                          List<String> promptGuidelines,
                          BiFunction<java.nio.file.Path, java.util.Map<String, Object>, AgentTool> factory) {
        this.name = name;
        this.description = description;
        this.parameters = parameters;
        this.promptSnippet = promptSnippet;
        this.promptGuidelines = promptGuidelines;
        this.factory = factory;
    }

    /** Create the executable tool for a working directory. */
    public AgentTool createTool(java.nio.file.Path cwd) {
        return factory.apply(cwd, java.util.Map.of());
    }

    /** Create the executable tool for a working directory with options. */
    public AgentTool createTool(java.nio.file.Path cwd, java.util.Map<String, Object> options) {
        return factory.apply(cwd, options);
    }

    // ---- schema building helpers ----

    /** Start an object schema. */
    public static ObjectNode objectSchema() {
        ObjectNode schema = Json.MAPPER.createObjectNode();
        schema.put("type", "object");
        return schema;
    }

    /** Add a property to an object schema; marks it required unless optional. */
    public static void property(ObjectNode schema, String name, JsonNode propertySchema, boolean required, String description) {
        ObjectNode prop = propertySchema.isObject() ? (ObjectNode) propertySchema : Json.MAPPER.createObjectNode();
        if (description != null) {
            prop.put("description", description);
        }
        ((ObjectNode) schema.with("properties")).set(name, prop);
        if (required) {
            ((ArrayNode) schema.withArray("required")).add(name);
        }
    }

    /** Shorthand: a required string property. */
    public static void stringProperty(ObjectNode schema, String name, String description, boolean required) {
        ObjectNode prop = Json.MAPPER.createObjectNode();
        prop.put("type", "string");
        prop.put("description", description);
        ((ObjectNode) schema.with("properties")).set(name, prop);
        if (required) {
            ((ArrayNode) schema.withArray("required")).add(name);
        }
    }

    /** Shorthand: an optional number property. */
    public static void numberProperty(ObjectNode schema, String name, String description) {
        ObjectNode prop = Json.MAPPER.createObjectNode();
        prop.put("type", "number");
        prop.put("description", description);
        ((ObjectNode) schema.with("properties")).set(name, prop);
    }

    /** Shorthand: an optional boolean property. */
    public static void booleanProperty(ObjectNode schema, String name, String description) {
        ObjectNode prop = Json.MAPPER.createObjectNode();
        prop.put("type", "boolean");
        prop.put("description", description);
        ((ObjectNode) schema.with("properties")).set(name, prop);
    }
}