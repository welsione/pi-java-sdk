package welsione.pi.sdk.mcp;

import welsione.pi.sdk.agent.AgentTool;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Connects MCP servers from {@code mcp.json} and exposes their tools to the agent. */
public final class McpManager implements AutoCloseable {

    private final List<McpClient> clients = new ArrayList<>();
    private final List<AgentTool> tools = new ArrayList<>();
    private final List<String> errors = new ArrayList<>();

    private McpManager() {
    }

    /** Connect all configured servers; failures are collected in {@link #errors()} and skipped. */
    public static McpManager connectDefaults(Path agentDir, Path cwd) {
        return connect(McpConfig.loadDefaults(agentDir, cwd));
    }

    /** Connect the given server configs. */
    public static McpManager connect(List<McpConfig.ServerConfig> configs) {
        McpManager manager = new McpManager();
        for (McpConfig.ServerConfig config : configs) {
            if (config.exposure != null && (config.exposure.equals("hidden") || config.exposure.startsWith("codemode"))) {
                continue;
            }
            McpClient client = config.isHttp() ? new HttpMcpClient(config) : new StdioMcpClient(config);
            try {
                client.initialize();
                List<McpClient.McpTool> serverTools = client.listTools();
                manager.clients.add(client);
                for (McpClient.McpTool tool : serverTools) {
                    manager.tools.add(new McpToolAdapter(client, config.name, tool));
                }
            } catch (IOException | RuntimeException e) {
                manager.errors.add(config.name + ": " + e.getMessage());
                client.close();
            }
        }
        return manager;
    }

    /** Tool adapters exposed by all connected servers. */
    public List<AgentTool> tools() {
        return List.copyOf(tools);
    }

    /** Connection diagnostics for servers that failed to start. */
    public List<String> errors() {
        return List.copyOf(errors);
    }

    @Override
    public void close() {
        for (McpClient client : clients) {
            try {
                client.close();
            } catch (RuntimeException ignored) {
                // Best-effort shutdown.
            }
        }
        clients.clear();
        tools.clear();
    }
}
