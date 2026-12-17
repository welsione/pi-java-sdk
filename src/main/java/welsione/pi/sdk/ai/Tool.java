package welsione.pi.sdk.ai;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * A tool the model may call, ported from pi's {@code Tool}. {@code parameters} is the
 * JSON Schema of its arguments.
 */
public final class Tool {

    public String name;
    public String description;
    public JsonNode parameters;
    /** Optional provider-side constrained sampling config; kept opaque in this port. */
    public JsonNode constrainedSampling;

    public Tool() {
    }

    public Tool(String name, String description, JsonNode parameters) {
        this.name = name;
        this.description = description;
        this.parameters = parameters;
    }

    /** Deep copy through JSON round-trip, like pi's {@code toToolDeclaration} (drops executable fields). */
    public Tool declarationCopy() {
        Tool copy = new Tool();
        copy.name = name;
        copy.description = description;
        copy.parameters = parameters == null ? null : welsione.pi.sdk.util.Json.canonical(parameters);
        copy.constrainedSampling = constrainedSampling == null ? null : welsione.pi.sdk.util.Json.canonical(constrainedSampling);
        return copy;
    }

    @Override
    public String toString() {
        return "Tool{" + name + "}";
    }
}