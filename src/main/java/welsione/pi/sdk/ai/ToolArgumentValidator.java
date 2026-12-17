package welsione.pi.sdk.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Tool argument validation, ported from pi's {@code utils/validation.js}.
 *
 * <p>pi compiles each tool's JSON Schema once and validates with coercion: models often send
 * {@code "42"} for a number, a single value for an array, or {@code null} for an omitted
 * optional property. This port implements the same coercion surface for the schema features
 * the built-in tools use ({@code type}, {@code required}, {@code properties}, {@code items},
 * {@code enum}) plus generic recursion for custom tools.</p>
 */
public final class ToolArgumentValidator {

    private ToolArgumentValidator() {
    }

    /**
     * Validate (and coerce) tool call arguments against the tool's schema.
     *
     * @throws IllegalArgumentException when the arguments do not match the schema
     */
    public static JsonNode validateToolArguments(Tool tool, Content.ToolCall toolCall) {
        if (toolCall.argumentsError != null && !toolCall.argumentsError.isEmpty()) {
            throw new IllegalArgumentException("Invalid arguments for tool \"" + toolCall.name + "\": " + toolCall.argumentsError);
        }
        JsonNode schema = tool.parameters;
        JsonNode args = toolCall.arguments == null ? welsione.pi.sdk.util.Json.MAPPER.createObjectNode() : toolCall.arguments;
        List<String> errors = new ArrayList<>();
        JsonNode coerced = coerceAndValidate(schema, args, "", errors);
        if (!errors.isEmpty()) {
            StringBuilder sb = new StringBuilder("Validation failed for tool \"").append(toolCall.name).append("\":\n");
            for (String error : errors) {
                sb.append("  - ").append(error).append("\n");
            }
            sb.append("\nReceived arguments:\n").append(welsione.pi.sdk.util.Json.prettyStringify(args));
            throw new IllegalArgumentException(sb.toString());
        }
        return coerced;
    }

    /** Find a tool by name and validate a tool call's arguments. */
    public static JsonNode validateToolCall(List<Tool> tools, Content.ToolCall toolCall) {
        String name = toolCall == null ? null : toolCall.name;
        Tool tool = null;
        if (tools != null) {
            for (Tool candidate : tools) {
                if (candidate != null && java.util.Objects.equals(candidate.name, name)) {
                    tool = candidate;
                    break;
                }
            }
        }
        if (tool == null) throw new IllegalArgumentException("Tool \"" + name + "\" not found");
        return validateToolArguments(tool, toolCall);
    }

    /** Validate against a raw schema node (for callers holding only a schema). */
    public static JsonNode validate(JsonNode schema, JsonNode args, String toolName) {
        List<String> errors = new ArrayList<>();
        JsonNode coerced = coerceAndValidate(schema, args, "", errors);
        if (!errors.isEmpty()) {
            StringBuilder sb = new StringBuilder("Validation failed for tool \"").append(toolName).append("\":\n");
            for (String error : errors) {
                sb.append("  - ").append(error).append("\n");
            }
            throw new IllegalArgumentException(sb.toString());
        }
        return coerced;
    }

    /** Validate by tool name and raw schema (used by the agent loop for {@code AgentTool}s). */
    public static JsonNode validateToolArguments(String toolName, JsonNode schema, Content.ToolCall toolCall) {
        Tool placeholder = new Tool();
        placeholder.name = toolName;
        placeholder.parameters = schema;
        return validateToolArguments(placeholder, toolCall);
    }

    private static JsonNode coerceAndValidate(JsonNode schema, JsonNode value, String path, List<String> errors) {
        if (schema == null || schema.isNull() || schema.isMissingNode()) {
            return value;
        }
        String type = schema.path("type").asText("");
        if (!type.isEmpty() && !matchesType(type, value)) {
            JsonNode coerced = coerce(type, value);
            if (coerced == null) {
                errors.add(displayPath(path) + ": expected " + type + ", got " + describe(value));
                return value;
            }
            value = coerced;
        }
        if (schema.has("enum")) {
            JsonNode enumNode = schema.get("enum");
            boolean allowed = false;
            for (JsonNode candidate : enumNode) {
                if (candidate.equals(value)) {
                    allowed = true;
                    break;
                }
            }
            if (!allowed) {
                errors.add(displayPath(path) + ": value " + value + " is not one of the allowed values");
            }
        }
        if ("object".equals(type) && value.isObject()) {
            ObjectNode result = (ObjectNode) value;
            JsonNode required = schema.get("required");
            if (required != null && required.isArray()) {
                for (JsonNode field : required) {
                    String fieldName = field.asText();
                    if (!result.has(fieldName) || result.get(fieldName).isNull()) {
                        errors.add(displayPath(joinPath(path, fieldName)) + ": required field is missing");
                    }
                }
            }
            JsonNode properties = schema.get("properties");
            if (properties != null && properties.isObject()) {
                List<String> fieldNames = new ArrayList<>();
                result.fieldNames().forEachRemaining(fieldNames::add);
                for (String fieldName : fieldNames) {
                    JsonNode fieldSchema = properties.get(fieldName);
                    JsonNode fieldValue = result.get(fieldName);
                    if (fieldValue == null || fieldValue.isNull()) {
                        // Coerce null away for optional fields; required nulls fail the check above.
                        boolean isRequired = false;
                        if (required != null && required.isArray()) {
                            for (JsonNode node : required) {
                                if (node.asText().equals(fieldName)) {
                                    isRequired = true;
                                    break;
                                }
                            }
                        }
                        if (!isRequired) {
                            result.remove(fieldName);
                        }
                        continue;
                    }
                    JsonNode validated = coerceAndValidate(fieldSchema, fieldValue, joinPath(path, fieldName), errors);
                    result.set(fieldName, validated);
                }
            }
            return result;
        }
        if ("array".equals(type) && value.isArray()) {
            ArrayNode result = (ArrayNode) value;
            JsonNode items = schema.get("items");
            if (items != null && items.isObject()) {
                for (int i = 0; i < result.size(); i++) {
                    result.set(i, coerceAndValidate(items, result.get(i), path + "/" + i, errors));
                }
            }
            return result;
        }
        return value;
    }

    /** Coerce common model mistakes: {@code "42"} to numbers, scalars to arrays, numbers to strings. */
    private static JsonNode coerce(String type, JsonNode value) {
        if (value == null || value.isNull()) {
            return null;
        }
        switch (type) {
            case "string":
                if (value.isNumber() || value.isBoolean()) {
                    return welsione.pi.sdk.util.Json.MAPPER.getNodeFactory().textNode(value.asText());
                }
                return null;
            case "number":
            case "integer": {
                if (value.isTextual()) {
                    try {
                        double parsed = Double.parseDouble(value.asText().trim());
                        if ("integer".equals(type) && parsed != Math.floor(parsed)) {
                            return null;
                        }
                        return "integer".equals(type)
                                ? welsione.pi.sdk.util.Json.MAPPER.getNodeFactory().numberNode((long) parsed)
                                : welsione.pi.sdk.util.Json.MAPPER.getNodeFactory().numberNode(parsed);
                    } catch (NumberFormatException e) {
                        return null;
                    }
                }
                return value.isNumber() ? value : null;
            }
            case "boolean": {
                if (value.isTextual()) {
                    String text = value.asText().trim().toLowerCase();
                    if (text.equals("true")) {
                        return welsione.pi.sdk.util.Json.MAPPER.getNodeFactory().booleanNode(true);
                    }
                    if (text.equals("false")) {
                        return welsione.pi.sdk.util.Json.MAPPER.getNodeFactory().booleanNode(false);
                    }
                }
                return value.isBoolean() ? value : null;
            }
            case "array": {
                if (!value.isArray()) {
                    ArrayNode wrapped = welsione.pi.sdk.util.Json.MAPPER.createArrayNode();
                    wrapped.add(value);
                    return wrapped;
                }
                return null;
            }
            case "object": {
                return value.isObject() ? null : null;
            }
            default:
                return null;
        }
    }

    private static boolean matchesType(String type, JsonNode value) {
        if (value == null || value.isNull()) {
            return false;
        }
        switch (type) {
            case "string":
                return value.isTextual();
            case "number":
                return value.isNumber();
            case "integer":
                return value.isNumber() && value.asDouble() == Math.floor(value.asDouble());
            case "boolean":
                return value.isBoolean();
            case "object":
                return value.isObject();
            case "array":
                return value.isArray();
            default:
                return true;
        }
    }

    private static String displayPath(String path) {
        return path.isEmpty() ? "root" : path.replace('/', '.');
    }

    private static String joinPath(String path, String field) {
        return path.isEmpty() ? "/" + field : path + "/" + field;
    }

    private static String describe(JsonNode value) {
        if (value == null || value.isNull()) {
            return "null";
        }
        if (value.isTextual()) {
            return "string";
        }
        if (value.isNumber()) {
            return "number";
        }
        if (value.isBoolean()) {
            return "boolean";
        }
        if (value.isArray()) {
            return "array";
        }
        if (value.isObject()) {
            return "object";
        }
        return value.toString();
    }
}