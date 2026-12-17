package welsione.pi.sdk.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import welsione.pi.sdk.agent.AgentTool;
import welsione.pi.sdk.agent.AgentToolResult;
import welsione.pi.sdk.util.CancellationToken;
import welsione.pi.sdk.util.Json;

import java.io.IOException;
import java.util.List;
import java.util.function.Consumer;

/** Exposes one MCP tool to the agent as {@code mcp__<server>__<tool>}. */
public final class McpToolAdapter implements AgentTool {

    private final McpClient client;
    private final String serverName;
    private final McpClient.McpTool tool;
    private final String exposedName;

    public McpToolAdapter(McpClient client, String serverName, McpClient.McpTool tool) {
        this.client = client;
        this.serverName = serverName;
        this.tool = tool;
        this.exposedName = "mcp__" + sanitize(serverName) + "__" + sanitize(tool.name());
    }

    /** MCP tool names are used verbatim after server/tool sanitization, like pi's mcp extension. */
    public static String sanitize(String value) {
        return value.replaceAll("[^a-zA-Z0-9_-]", "_");
    }

    @Override
    public String name() {
        return exposedName;
    }

    @Override
    public String description() {
        return tool.description() == null ? "" : tool.description();
    }

    @Override
    public JsonNode parameters() {
        JsonNode schema = tool.inputSchema();
        if (schema == null || !schema.isObject()) {
            ObjectNode fallback = Json.MAPPER.createObjectNode();
            fallback.put("type", "object");
            fallback.putObject("properties");
            return fallback;
        }
        ObjectNode copy = (ObjectNode) schema.deepCopy();
        if (!copy.path("type").isTextual()) {
            copy.put("type", "object");
        }
        if (!copy.path("properties").isObject()) {
            copy.putObject("properties");
        }
        return copy;
    }

    @Override
    public AgentToolResult execute(String toolCallId, JsonNode args, CancellationToken signal,
                                   Consumer<AgentToolResult> onUpdate) {
        try {
            McpClient.McpCallResult result = client.callTool(tool.name(), args);
            ObjectNode details = Json.MAPPER.createObjectNode();
            details.put("server", serverName);
            details.put("tool", tool.name());
            AgentToolResult toolResult = new AgentToolResult(
                    List.copyOf(result.content()), details);
            toolResult.isError = result.isError();
            return toolResult;
        } catch (IOException e) {
            return AgentToolResult.error("MCP tool " + exposedName + " failed: " + e.getMessage());
        }
    }
}
