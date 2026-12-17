package welsione.pi.sdk.ai;

import com.fasterxml.jackson.databind.node.ObjectNode;
import welsione.pi.sdk.util.Json;

import java.util.List;

/** Schema helper creating a string enum compatible with Google APIs (pi-ai's {@code StringEnum}). */
public final class StringEnum {
    private StringEnum() {
    }

    public static ObjectNode of(List<String> values) {
        return of(values, null, null);
    }

    public static ObjectNode of(List<String> values, String description) {
        return of(values, description, null);
    }

    public static ObjectNode of(List<String> values, String description, String defaultValue) {
        ObjectNode schema = Json.MAPPER.createObjectNode();
        schema.put("type", "string");
        var array = schema.putArray("enum");
        if (values != null) for (String value : values) array.add(value);
        if (description != null && !description.isEmpty()) schema.put("description", description);
        if (defaultValue != null && !defaultValue.isEmpty()) schema.put("default", defaultValue);
        return schema;
    }
}
