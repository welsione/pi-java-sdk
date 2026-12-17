package welsione.pi.sdk.core;

import com.fasterxml.jackson.databind.JsonNode;

/** Description of a configured tool, aligned with pi's {@code ToolInfo}. */
public record ToolInfo(String name, String description, JsonNode parameters) {
}
