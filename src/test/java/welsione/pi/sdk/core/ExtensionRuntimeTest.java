package welsione.pi.sdk.core;

import com.fasterxml.jackson.databind.JsonNode;
import welsione.pi.sdk.agent.AgentContext;
import welsione.pi.sdk.agent.AgentTool;
import welsione.pi.sdk.agent.AgentToolResult;
import welsione.pi.sdk.agent.Hooks;
import welsione.pi.sdk.ai.AssistantMessageEvent;
import welsione.pi.sdk.ai.AssistantMessageEventStream;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.StopReason;
import welsione.pi.sdk.ai.ThinkingLevel;
import welsione.pi.sdk.ai.api.ApiRouter;
import welsione.pi.sdk.util.CancellationToken;
import welsione.pi.sdk.util.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Java-native extension factories: tools, event handlers, commands, and tool_call blocking. */
class ExtensionRuntimeTest {

    @Test
    void loadsFactoriesRegistersToolsEventsAndCommands(@TempDir Path tempDir) throws Exception {
        ApiRouter.register("ext-test", (model, context, options) -> {
            AssistantMessageEventStream stream = new AssistantMessageEventStream();
            Message.AssistantMessage partial = new Message.AssistantMessage("ext-test", "ext-test", "m1", System.currentTimeMillis());
            stream.push(new AssistantMessageEvent.Start(partial));
            Message.AssistantMessage finalMessage = new Message.AssistantMessage("ext-test", "ext-test", "m1", System.currentTimeMillis());
            finalMessage.content = List.of(new Content.TextContent("pong"));
            finalMessage.stopReason = StopReason.STOP;
            stream.push(new AssistantMessageEvent.Done(StopReason.STOP, finalMessage));
            stream.end(finalMessage);
            return stream;
        });
        Path agentDir = tempDir.resolve("agent");
        Path cwd = tempDir.resolve("work");
        Files.createDirectories(agentDir);
        Files.createDirectories(cwd);
        Files.writeString(agentDir.resolve("models.json"), """
                {"providers":{"ext-test":{"api":"ext-test","apiKey":"k","baseUrl":"http://127.0.0.1:1/v1",
                  "models":[{"id":"m1","name":"M1"}]}}}
                """);

        List<String> seenEvents = new ArrayList<>();
        AtomicReference<String> commandArgs = new AtomicReference<>();
        AgentTool echo = new AgentTool() {
            @Override
            public String name() {
                return "ext_echo";
            }

            @Override
            public String description() {
                return "Extension echo tool";
            }

            @Override
            public JsonNode parameters() {
                var schema = Json.mapper().createObjectNode();
                schema.put("type", "object");
                return schema;
            }

            @Override
            public AgentToolResult execute(String toolCallId, JsonNode args, CancellationToken signal,
                                           java.util.function.Consumer<AgentToolResult> onUpdate) {
                return AgentToolResult.text("echo:" + args.path("text").asText(""));
            }
        };
        ExtensionFactory factory = api -> {
            api.registerTool(echo);
            api.on("agent_start", e -> seenEvents.add("agent_start"));
            api.on("message_end", e -> seenEvents.add("message_end"));
            api.on("tool_call", e -> {
                seenEvents.add("tool_call:" + e.get("toolName"));
                if ("dangerous".equals(e.get("toolName"))) {
                    e.block = true;
                    e.reason = "blocked by extension";
                }
            });
            api.registerCommand("ping", ctx -> commandArgs.set(ctx.args()));
        };
        DefaultResourceLoader loader = new DefaultResourceLoader(new DefaultResourceLoader.Options()
                .cwd(cwd).agentDir(agentDir).extensionFactory(factory));
        CreateAgentSessionResult result = Pi.createAgentSession(new Pi.Options()
                .cwd(cwd).agentDir(agentDir).model("ext-test/m1")
                .thinkingLevel(ThinkingLevel.OFF)
                .resourceLoader(loader).tools(List.of("read")));
        AgentSession session = result.session;
        session.bindExtensions();
        assertNotNull(session.getExtensionRunner());
        assertTrue(session.getActiveToolNames().contains("ext_echo"));
        assertTrue(session.hasExtensionHandlers("tool_call"));
        session.bindExtensions(); // idempotent

        // Command handling: consumed without calling the model.
        session.prompt("/ping one two");
        assertEquals("one two", commandArgs.get());
        assertTrue(seenEvents.isEmpty());

        // Normal prompt fires extension events.
        session.prompt("hello");
        assertEquals("pong", session.getLastAssistantText());
        assertTrue(seenEvents.contains("agent_start"));
        assertTrue(seenEvents.contains("message_end"));

        // tool_call handler blocks the dangerous tool.
        Content.ToolCall call = new Content.ToolCall("c1", "dangerous", Json.parse("{}"));
        Hooks.BeforeToolCallContext context = new Hooks.BeforeToolCallContext(
                null, call, Json.parse("{}"), new AgentContext(session.getMessages(), session.getTools()));
        Hooks.BeforeToolCallResult hookResult = session.getAgent().beforeToolCall.apply(context);
        assertTrue(hookResult.block());
        assertEquals("blocked by extension", hookResult.reason());
        assertTrue(seenEvents.contains("tool_call:dangerous"));
        assertFalse(seenEvents.contains("tool_call:read"));
        session.dispose();
    }
    @Test
    void builtinToolSearchAndMcpExtensionFactories(@TempDir Path tempDir) throws Exception {
        // Local MCP HTTP server.
        com.sun.net.httpserver.HttpServer mcpServer = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        mcpServer.createContext("/mcp", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            var request = Json.parse(body);
            String method = request.path("method").asText("");
            if ("initialize".equals(method)) {
                exchange.getResponseHeaders().add("Mcp-Session-Id", "s1");
            }
            if ("notifications/initialized".equals(method)) {
                exchange.sendResponseHeaders(202, -1);
                exchange.close();
                return;
            }
            String response;
            if ("initialize".equals(method)) {
                response = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-03-26\","
                        + "\"capabilities\":{\"tools\":{}},\"serverInfo\":{\"name\":\"s\",\"version\":\"0.1\"}}}";
            } else if ("tools/list".equals(method)) {
                response = "{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[{\"name\":\"echo\","
                        + "\"description\":\"Echo\",\"inputSchema\":{\"type\":\"object\","
                        + "\"properties\":{\"text\":{\"type\":\"string\"}}}}]}}";
            } else {
                response = "{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"content\":[{\"type\":\"text\","
                        + "\"text\":\"mcp-ok\"}],\"isError\":false}}";
            }
            byte[] bytes = response.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (var out = exchange.getResponseBody()) { out.write(bytes); }
        });
        mcpServer.start();
        try {
            Path agentDir = tempDir.resolve("agent");
            Path cwd = tempDir.resolve("work");
            Files.createDirectories(agentDir);
            Files.createDirectories(cwd);
            Files.writeString(agentDir.resolve("models.json"), """
                    {"providers":{"ext-test":{"api":"ext-test","apiKey":"k","baseUrl":"http://127.0.0.1:1/v1",
                      "models":[{"id":"m1","name":"M1"}]}}}
                    """);
            Files.writeString(agentDir.resolve("mcp.json"), """
                    {"mcpServers":{"srv":{"url":"http://127.0.0.1:%d/mcp"}}}
                    """.formatted(mcpServer.getAddress().getPort()));
            ApiRouter.register("ext-test", (model, context, options) -> {
                welsione.pi.sdk.ai.AssistantMessageEventStream stream = new welsione.pi.sdk.ai.AssistantMessageEventStream();
                Message.AssistantMessage partial = new Message.AssistantMessage("ext-test", "ext-test", "m1", System.currentTimeMillis());
                stream.push(new welsione.pi.sdk.ai.AssistantMessageEvent.Start(partial));
                Message.AssistantMessage finalMessage = new Message.AssistantMessage("ext-test", "ext-test", "m1", System.currentTimeMillis());
                finalMessage.content = List.of(new Content.TextContent("pong"));
                finalMessage.stopReason = StopReason.STOP;
                stream.push(new welsione.pi.sdk.ai.AssistantMessageEvent.Done(StopReason.STOP, finalMessage));
                stream.end(finalMessage);
                return stream;
            });
            ExtensionFactory weather = api -> api.registerTool(welsione.pi.sdk.agent.AgentTools.defineTool(
                    "weather_forecast", "Forecast weather for a city",
                    Json.parse("{\"type\":\"object\"}"), args -> AgentToolResult.text("sunny")));
            DefaultResourceLoader loader = new DefaultResourceLoader(new DefaultResourceLoader.Options()
                    .cwd(cwd).agentDir(agentDir)
                    .extensionFactory(Extensions.createMcpExtension())
                    .extensionFactory(Extensions.createToolSearchExtension())
                    .extensionFactory(weather));
            AgentSession session = Pi.createAgentSession(new Pi.Options()
                    .cwd(cwd).agentDir(agentDir).model("ext-test/m1")
                    .thinkingLevel(ThinkingLevel.OFF)
                    .resourceLoader(loader).tools(List.of("read"))).session;
            session.bindExtensions();
            assertTrue(session.getActiveToolNames().contains("mcp__srv__echo"),
                    "tools=" + session.getActiveToolNames());
            assertTrue(session.getActiveToolNames().contains("tool_search"));
            AgentTool search = session.getTools().stream().filter(t -> t.name().equals("tool_search")).findFirst().orElseThrow();
            AgentToolResult found = search.execute("c1", Json.parse("{\"query\":\"weather\"}"),
                    CancellationToken.never(), null);
            assertTrue(Content.contentText(found.content).contains("weather_forecast"));
            AgentToolResult notFound = search.execute("c2", Json.parse("{\"query\":\"zzz-none\"}"),
                    CancellationToken.never(), null);
            assertEquals("No matching tools found", Content.contentText(notFound.content));
            AgentTool mcpEcho = session.getTools().stream().filter(t -> t.name().equals("mcp__srv__echo")).findFirst().orElseThrow();
            assertEquals("mcp-ok", Content.contentText(mcpEcho.execute("c3", Json.parse("{\"text\":\"x\"}"),
                    CancellationToken.never(), null).content));
            session.dispose();
        } finally {
            mcpServer.stop(0);
        }
    }

}
