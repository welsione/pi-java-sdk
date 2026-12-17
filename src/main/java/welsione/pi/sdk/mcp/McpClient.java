package welsione.pi.sdk.mcp;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.util.List;

/** Minimal MCP client abstraction used by the MCP tool bridge. */
public interface McpClient extends AutoCloseable {
    record McpTool(String name, String description, JsonNode inputSchema) {
    }

    record McpCallResult(List<welsione.pi.sdk.ai.Content> content, boolean isError) {
    }

    void initialize() throws IOException;

    List<McpTool> listTools() throws IOException;

    McpCallResult callTool(String name, JsonNode arguments) throws IOException;

    @Override
    void close();
}
