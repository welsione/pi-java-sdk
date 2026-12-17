package welsione.pi.sdk.mcp;

import com.sun.net.httpserver.HttpServer;
import welsione.pi.sdk.agent.AgentTool;
import welsione.pi.sdk.agent.AgentToolResult;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.util.CancellationToken;
import welsione.pi.sdk.util.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** MCP client tests: Streamable HTTP (JSON responses + session header) and stdio transports. */
class McpTest {

    @Test
    void httpClientLoadsToolsAndCallsThem(@TempDir Path tempDir) throws Exception {
        AtomicReference<String> sessionOnCall = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mcp", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            var request = Json.parse(body);
            String method = request.path("method").asText("");
            if ("initialize".equals(method)) {
                exchange.getResponseHeaders().add("Mcp-Session-Id", "sess-1");
            }
            if ("notifications/initialized".equals(method)) {
                exchange.sendResponseHeaders(202, -1);
                exchange.close();
                return;
            }
            String response;
            if ("initialize".equals(method)) {
                response = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-03-26\","
                        + "\"capabilities\":{\"tools\":{}},\"serverInfo\":{\"name\":\"http-test\",\"version\":\"0.1.0\"}}}";
            } else if ("tools/list".equals(method)) {
                response = "{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[{\"name\":\"echo\","
                        + "\"description\":\"Echo text\",\"inputSchema\":{\"type\":\"object\","
                        + "\"properties\":{\"text\":{\"type\":\"string\"}},\"required\":[\"text\"]}}]}}";
            } else if ("tools/call".equals(method)) {
                sessionOnCall.set(exchange.getRequestHeaders().getFirst("Mcp-Session-Id"));
                String text = request.path("params").path("arguments").path("text").asText("");
                response = "{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"content\":[{\"type\":\"text\","
                        + "\"text\":\"http:" + text + "\"}],\"isError\":false}}";
            } else {
                response = "{\"jsonrpc\":\"2.0\",\"id\":4,\"error\":{\"code\":-32601,\"message\":\"nope\"}}";
            }
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        try {
            Files.writeString(tempDir.resolve("mcp.json"), """
                    {"mcpServers":{"srv":{"url":"http://127.0.0.1:%d/mcp","headers":{"X-Test":"1"}}}}
                    """.formatted(server.getAddress().getPort()));
            try (McpManager manager = McpManager.connectDefaults(tempDir, tempDir)) {
                assertTrue(manager.errors().isEmpty(), "errors: " + manager.errors());
                assertEquals(1, manager.tools().size());
                AgentTool tool = manager.tools().get(0);
                assertEquals("mcp__srv__echo", tool.name());
                AgentToolResult result = tool.execute("call-1", Json.parse("{\"text\":\"hi\"}"),
                        CancellationToken.never(), null);
                assertFalse(result.isError);
                assertEquals("http:hi", Content.contentText(result.content));
                assertEquals("sess-1", sessionOnCall.get());
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void stdioClientLoadsToolsAndCallsThem(@TempDir Path tempDir) throws Exception {
        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("java.class.path");
        Files.writeString(tempDir.resolve("mcp.json"), """
                {"mcpServers":{"local":{"command":"%s","args":["-cp","%s","welsione.pi.sdk.mcp.McpTestServerMain"]}}}
                """.formatted(javaBin.replace("\\", "\\\\"), classpath.replace("\\", "\\\\")));
        try (McpManager manager = McpManager.connectDefaults(tempDir, tempDir)) {
            assertTrue(manager.errors().isEmpty(), "errors: " + manager.errors());
            assertEquals(1, manager.tools().size());
            AgentTool tool = manager.tools().get(0);
            assertEquals("mcp__local__echo", tool.name());
            AgentToolResult result = tool.execute("call-1", Json.parse("{\"text\":\"hey\"}"),
                    CancellationToken.never(), null);
            assertFalse(result.isError);
            assertEquals("stdio:hey", Content.contentText(result.content));
        }
    }
}
