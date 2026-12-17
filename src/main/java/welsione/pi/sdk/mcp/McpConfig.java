package welsione.pi.sdk.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import welsione.pi.sdk.util.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Loads pi's {@code mcp.json} ({@code mcpServers} map) from user and project locations. */
public final class McpConfig {

    /** One server definition (stdio or streamable HTTP). */
    public static final class ServerConfig {
        public String name;
        public String command;
        public List<String> args = new ArrayList<>();
        public Map<String, String> env = new LinkedHashMap<>();
        public String url;
        public Map<String, String> headers = new LinkedHashMap<>();
        public String exposure;

        public boolean isHttp() {
            return url != null && !url.isBlank();
        }
    }

    private McpConfig() {
    }

    /** Load and merge MCP server configs: user {@code <agentDir>/mcp.json}, then project {@code <cwd>/.pi/mcp.json}. */
    public static List<ServerConfig> loadDefaults(Path agentDir, Path cwd) {
        Map<String, ServerConfig> servers = new LinkedHashMap<>();
        if (agentDir != null) {
            mergeFile(agentDir.resolve("mcp.json"), servers);
        }
        if (cwd != null) {
            mergeFile(cwd.resolve(".pi").resolve("mcp.json"), servers);
        }
        return new ArrayList<>(servers.values());
    }

    /** Load one mcp.json file into the server map. */
    public static void mergeFile(Path file, Map<String, ServerConfig> servers) {
        if (file == null || !Files.isRegularFile(file)) {
            return;
        }
        try {
            JsonNode root = Json.parse(Files.readString(file, StandardCharsets.UTF_8));
            JsonNode mcpServers = root.has("mcpServers") ? root.get("mcpServers") : root.path("servers");
            if (mcpServers == null || !mcpServers.isObject()) {
                return;
            }
            var fields = mcpServers.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                ServerConfig config = parseServer(entry.getKey(), entry.getValue());
                if (config != null) {
                    servers.put(config.name, config);
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // Invalid/unreadable config: skip like an optional extension diagnostic.
        }
    }

    private static ServerConfig parseServer(String name, JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        ServerConfig config = new ServerConfig();
        config.name = name;
        config.url = text(node, "url");
        config.command = text(node, "command");
        config.exposure = text(node, "exposure");
        if (node.path("args").isArray()) {
            for (JsonNode arg : node.get("args")) {
                config.args.add(arg.asText());
            }
        }
        if (node.path("env").isObject()) {
            var envFields = node.get("env").fields();
            while (envFields.hasNext()) {
                var field = envFields.next();
                config.env.put(field.getKey(), field.getValue().asText());
            }
        }
        if (node.path("headers").isObject()) {
            var headerFields = node.get("headers").fields();
            while (headerFields.hasNext()) {
                var field = headerFields.next();
                config.headers.put(field.getKey(), field.getValue().asText());
            }
        }
        if ((config.url == null || config.url.isBlank()) && (config.command == null || config.command.isBlank())) {
            return null;
        }
        return config;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isTextual() ? value.asText() : null;
    }
}
