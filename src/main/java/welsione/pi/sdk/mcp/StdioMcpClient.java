package welsione.pi.sdk.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import welsione.pi.sdk.util.Json;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** MCP client over stdio (newline-delimited JSON-RPC), matching pi's stdio transport. */
public final class StdioMcpClient implements McpClient {

    private static final String EOF = "\u0000EOF";
    private final McpConfig.ServerConfig config;
    private final AtomicInteger nextId = new AtomicInteger(1);
    private Process process;
    private BufferedWriter stdin;
    private BlockingQueue<String> stdoutQueue;
    private final StringBuilder stderrTail = new StringBuilder();

    public StdioMcpClient(McpConfig.ServerConfig config) {
        this.config = config;
    }

    @Override
    public void initialize() throws IOException {
        ProcessBuilder builder = new ProcessBuilder();
        List<String> command = new ArrayList<>();
        command.add(config.command);
        command.addAll(config.args);
        builder.command(command);
        if (config.env != null) {
            builder.environment().putAll(config.env);
        }
        process = builder.start();
        stdin = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
        stdoutQueue = new LinkedBlockingQueue<>();
        Thread stdoutReader = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (!line.isBlank()) {
                        stdoutQueue.offer(line);
                    }
                }
            } catch (IOException ignored) {
                // Process ended.
            } finally {
                stdoutQueue.offer(EOF);
            }
        }, "pi-mcp-stdio-" + config.name);
        stdoutReader.setDaemon(true);
        stdoutReader.start();
        Thread stderrReader = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    synchronized (stderrTail) {
                        if (stderrTail.length() > 4000) {
                            stderrTail.delete(0, stderrTail.length() - 2000);
                        }
                        stderrTail.append(line).append('\n');
                    }
                }
            } catch (IOException ignored) {
                // Ignore.
            }
        }, "pi-mcp-stderr-" + config.name);
        stderrReader.setDaemon(true);
        stderrReader.start();

        ObjectNode params = Json.MAPPER.createObjectNode();
        params.put("protocolVersion", "2025-03-26");
        params.putObject("capabilities");
        params.putObject("clientInfo").put("name", "pi-java-sdk").put("version", "0.1.0");
        request("initialize", params);
        notification("notifications/initialized", null);
    }

    @Override
    public List<McpTool> listTools() throws IOException {
        List<McpTool> tools = new ArrayList<>();
        String cursor = null;
        do {
            ObjectNode params = Json.MAPPER.createObjectNode();
            if (cursor != null) {
                params.put("cursor", cursor);
            }
            JsonNode result = request("tools/list", params);
            JsonNode toolsNode = result.path("tools");
            if (toolsNode.isArray()) {
                for (JsonNode tool : toolsNode) {
                    tools.add(new McpTool(tool.path("name").asText(""), tool.path("description").asText(""),
                            tool.has("inputSchema") ? tool.get("inputSchema") : Json.MAPPER.createObjectNode()));
                }
            }
            JsonNode next = result.path("nextCursor");
            cursor = next.isTextual() && !next.asText().isBlank() ? next.asText() : null;
        } while (cursor != null);
        return tools;
    }

    @Override
    public McpCallResult callTool(String name, JsonNode arguments) throws IOException {
        ObjectNode params = Json.MAPPER.createObjectNode();
        params.put("name", name);
        params.set("arguments", arguments == null ? Json.MAPPER.createObjectNode() : arguments);
        JsonNode result = request("tools/call", params);
        return HttpMcpClient.toCallResult(result);
    }

    private void notification(String method, JsonNode params) throws IOException {
        ObjectNode message = Json.MAPPER.createObjectNode();
        message.put("jsonrpc", "2.0");
        message.put("method", method);
        if (params != null) {
            message.set("params", params);
        }
        write(message);
    }

    private synchronized JsonNode request(String method, JsonNode params) throws IOException {
        int id = nextId.getAndIncrement();
        ObjectNode message = Json.MAPPER.createObjectNode();
        message.put("jsonrpc", "2.0");
        message.put("id", id);
        message.put("method", method);
        if (params != null) {
            message.set("params", params);
        }
        write(message);
        long deadline = System.currentTimeMillis() + 60_000;
        while (true) {
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0) {
                throw new IOException("MCP stdio request '" + method + "' timed out. stderr: " + stderrTail);
            }
            String line;
            try {
                line = stdoutQueue.poll(remaining, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted waiting for MCP response", e);
            }
            if (line == null) {
                throw new IOException("MCP stdio request '" + method + "' timed out");
            }
            if (EOF.equals(line)) {
                throw new IOException("MCP server exited. stderr: " + stderrTail);
            }
            JsonNode response;
            try {
                response = Json.parse(line);
            } catch (RuntimeException ignored) {
                continue; // Non-JSON log line from the server.
            }
            if (!response.has("id") || response.get("id").asInt(-1) != id) {
                continue; // Notification or stale response.
            }
            if (response.has("error") && !response.get("error").isNull()) {
                throw new IOException("MCP error: " + response.get("error").toString());
            }
            return response.path("result");
        }
    }

    private synchronized void write(ObjectNode message) throws IOException {
        stdin.write(message.toString());
        stdin.write('\n');
        stdin.flush();
    }

    @Override
    public void close() {
        try {
            if (stdin != null) {
                stdin.close();
            }
        } catch (IOException ignored) {
            // Ignore.
        }
        if (process != null) {
            if (process.isAlive()) {
                process.destroy();
                try {
                    if (!process.waitFor(2, TimeUnit.SECONDS)) {
                        process.destroyForcibly();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    process.destroyForcibly();
                }
            }
        }
    }
}
