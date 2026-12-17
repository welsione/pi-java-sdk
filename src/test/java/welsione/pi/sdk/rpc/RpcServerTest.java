package welsione.pi.sdk.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import welsione.pi.sdk.ai.AssistantMessageEvent;
import welsione.pi.sdk.ai.AssistantMessageEventStream;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Models;
import welsione.pi.sdk.ai.StopReason;
import welsione.pi.sdk.ai.ThinkingLevel;
import welsione.pi.sdk.ai.api.ApiRouter;
import welsione.pi.sdk.core.AgentSession;
import welsione.pi.sdk.core.AgentSessionRuntime;
import welsione.pi.sdk.core.AgentSessionServices;
import welsione.pi.sdk.core.CreateAgentSessionResult;
import welsione.pi.sdk.core.CreateAgentSessionRuntimeResult;
import welsione.pi.sdk.core.CreateAgentSessionRuntimeFactory;
import welsione.pi.sdk.core.Pi;
import welsione.pi.sdk.util.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Headless JSONL RPC server tests. */
class RpcServerTest {

    @Test
    void dispatchesCoreRpcCommandsAndStreamsEvents(@TempDir Path tempDir) throws Exception {
        ApiRouter.register("rpc-test", (model, context, options) -> {
            AssistantMessageEventStream stream = new AssistantMessageEventStream();
            Message.AssistantMessage partial = new Message.AssistantMessage(
                    "rpc-test", "rpc-test", "m1", System.currentTimeMillis());
            stream.push(new AssistantMessageEvent.Start(partial));
            Message.AssistantMessage finalMessage = new Message.AssistantMessage(
                    "rpc-test", "rpc-test", "m1", System.currentTimeMillis());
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
                {"providers":{"rpc-test":{"api":"rpc-test","apiKey":"k","baseUrl":"http://127.0.0.1:1/v1",
                  "models":[{"id":"m1","name":"M1","reasoning":true,
                    "thinkingLevelMap":{"off":null,"low":"low","high":"high"}}]}}}
                """);
        Files.createDirectories(agentDir.resolve("prompts"));
        Files.writeString(agentDir.resolve("prompts").resolve("review.md"), "---\ndescription: Review\n---\nReview $1");

        AgentSessionServices services = Pi.createAgentSessionServices(
                new Pi.ServicesOptions().cwd(cwd).agentDir(agentDir));
        CreateAgentSessionRuntimeFactory factory = context -> {
            CreateAgentSessionResult result = Pi.createAgentSessionFromServices(
                    new Pi.FromServicesOptions().services(services)
                            .sessionManager(context.sessionManager())
                            .model(Models.getModel("rpc-test", "m1"))
                            .thinkingLevel(ThinkingLevel.OFF)
                            .tools(List.of("read")));
            return new CreateAgentSessionRuntimeResult(result.session, result.extensionsResult,
                    result.modelFallbackMessage, services, List.of());
        };
        AgentSessionRuntime runtime = Pi.createAgentSessionRuntime(factory,
                new Pi.RuntimeOptions().cwd(cwd).agentDir(agentDir));

        List<JsonNode> output = new CopyOnWriteArrayList<>();
        CountDownLatch settled = new CountDownLatch(1);
        RpcServer server = new RpcServer(runtime, message -> {
            output.add(message);
            if ("agent_settled".equals(message.path("type").asText())) {
                settled.countDown();
            }
        });
        try {
            // State and settings commands.
            ObjectNode stateCmd = (ObjectNode) Json.parse("{\"id\":\"1\",\"type\":\"get_state\"}");
            JsonNode stateResp = server.dispatch(stateCmd);
            assertTrue(stateResp.path("success").asBoolean());
            assertEquals("off", stateResp.path("data").path("thinkingLevel").asText());

            assertTrue(server.dispatch(Json.parse("{\"id\":\"2\",\"type\":\"set_thinking_level\",\"level\":\"low\"}"))
                    .path("success").asBoolean());
            assertEquals(ThinkingLevel.LOW, runtime.getSession().getThinkingLevel());
            assertEquals("low", runtime.getSession().getThinkingLevel().wire());

            assertTrue(server.dispatch(Json.parse("{\"id\":\"3\",\"type\":\"set_session_name\",\"name\":\"rpc\"}"))
                    .path("success").asBoolean());
            assertEquals("rpc", runtime.getSession().getSessionName());

            JsonNode levels = server.dispatch(Json.parse("{\"id\":\"4\",\"type\":\"get_available_thinking_levels\"}"));
            assertTrue(levels.path("data").path("levels").isArray());

            // Prompt: response returns immediately and events stream to output until agent_settled.
            JsonNode promptResp = server.dispatch(Json.parse("{\"id\":\"5\",\"type\":\"prompt\",\"message\":\"hi\"}"));
            assertTrue(promptResp.path("success").asBoolean());
            assertTrue(settled.await(5, TimeUnit.SECONDS));
            assertTrue(output.stream().anyMatch(e -> "message_end".equals(e.path("type").asText())));
            assertEquals("pong", server.dispatch(Json.parse("{\"id\":\"6\",\"type\":\"get_last_assistant_text\"}"))
                    .path("data").path("text").asText());
            JsonNode messages = server.dispatch(Json.parse("{\"id\":\"7\",\"type\":\"get_messages\"}"));
            assertTrue(messages.path("data").path("messages").size() >= 2);

            // Queue commands.
            JsonNode steer = server.dispatch(Json.parse("{\"id\":\"8\",\"type\":\"steer\",\"message\":\"later\"}"));
            assertTrue(steer.path("success").asBoolean());
            JsonNode cleared = server.dispatch(Json.parse("{\"id\":\"9\",\"type\":\"clear_queue\"}"));
            assertEquals("later", cleared.path("data").path("steering").get(0).asText());

            // Bash and stats.
            JsonNode bash = server.dispatch(Json.parse("{\"id\":\"10\",\"type\":\"bash\",\"command\":\"echo rpc-bash\"}"));
            assertTrue(bash.path("success").asBoolean());
            assertEquals(0, bash.path("data").path("exitCode").asInt());
            assertTrue(bash.path("data").path("output").asText().contains("rpc-bash"));
            JsonNode stats = server.dispatch(Json.parse("{\"id\":\"11\",\"type\":\"get_session_stats\"}"));
            assertEquals(1, stats.path("data").path("userMessages").asInt());

            // Entries, tree, export, commands, unknown.
            JsonNode entries = server.dispatch(Json.parse("{\"id\":\"12\",\"type\":\"get_entries\"}"));
            assertTrue(entries.path("data").path("entries").isArray());
            JsonNode tree = server.dispatch(Json.parse("{\"id\":\"13\",\"type\":\"get_tree\"}"));
            assertTrue(tree.path("data").path("tree").isArray());
            JsonNode export = server.dispatch(Json.parse("{\"id\":\"14\",\"type\":\"export_html\"}"));
            assertTrue(Files.isRegularFile(Path.of(export.path("data").path("path").asText())));
            JsonNode commands = server.dispatch(Json.parse("{\"id\":\"15\",\"type\":\"get_commands\"}"));
            assertTrue(commands.path("data").path("commands").toString().contains("review"));
            JsonNode unknown = server.dispatch(Json.parse("{\"id\":\"16\",\"type\":\"nope\"}"));
            assertFalse(unknown.path("success").asBoolean());

            // Stream-based run(): read one get_state line and write a response line.
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            RpcServer streaming = new RpcServer(runtime, RpcServer.streamOutput(out));
            streaming.run(new java.io.ByteArrayInputStream(
                    "{\"id\":\"line1\",\"type\":\"get_state\"}\n".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            streaming.close();
            assertTrue(out.toString(java.nio.charset.StandardCharsets.UTF_8).contains("\"success\":true"));
        } finally {
            server.close();
            runtime.dispose();
        }
    }
    @Test
    void rpcClientCommunicatesOverPipedStreams(@TempDir Path tempDir) throws Exception {
        ApiRouter.register("rpc-client-test", (model, context, options) -> {
            AssistantMessageEventStream stream = new AssistantMessageEventStream();
            Message.AssistantMessage partial = new Message.AssistantMessage(
                    "rpc-client-test", "rpc-client-test", "m1", System.currentTimeMillis());
            stream.push(new AssistantMessageEvent.Start(partial));
            Message.AssistantMessage finalMessage = new Message.AssistantMessage(
                    "rpc-client-test", "rpc-client-test", "m1", System.currentTimeMillis());
            finalMessage.content = List.of(new Content.TextContent("client-pong"));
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
                {"providers":{"rpc-client-test":{"api":"rpc-client-test","apiKey":"k","baseUrl":"http://127.0.0.1:1/v1",
                  "models":[{"id":"m1","name":"M1"}]}}}
                """);
        AgentSessionServices services = Pi.createAgentSessionServices(
                new Pi.ServicesOptions().cwd(cwd).agentDir(agentDir));
        CreateAgentSessionRuntimeFactory factory = context -> {
            CreateAgentSessionResult result = Pi.createAgentSessionFromServices(
                    new Pi.FromServicesOptions().services(services)
                            .sessionManager(context.sessionManager())
                            .model(Models.getModel("rpc-client-test", "m1"))
                            .thinkingLevel(ThinkingLevel.OFF)
                            .tools(List.of("read")));
            return new CreateAgentSessionRuntimeResult(result.session, result.extensionsResult,
                    result.modelFallbackMessage, services, List.of());
        };
        AgentSessionRuntime runtime = Pi.createAgentSessionRuntime(factory,
                new Pi.RuntimeOptions().cwd(cwd).agentDir(agentDir));

        java.io.PipedInputStream clientToServerIn = new java.io.PipedInputStream();
        java.io.PipedOutputStream clientToServerOut = new java.io.PipedOutputStream(clientToServerIn);
        java.io.PipedInputStream serverToClientIn = new java.io.PipedInputStream();
        java.io.PipedOutputStream serverToClientOut = new java.io.PipedOutputStream(serverToClientIn);
        RpcServer server = new RpcServer(runtime, RpcServer.streamOutput(serverToClientOut));
        Thread serverThread = new Thread(() -> {
            try {
                server.run(clientToServerIn);
            } catch (Exception ignored) {
            }
        });
        serverThread.setDaemon(true);
        serverThread.start();
        RpcClient client = new RpcClient(serverToClientIn, clientToServerOut);
        try {
            JsonNode state = client.getState();
            assertEquals(runtime.getSession().getSessionId(), state.path("sessionId").asText());
            CountDownLatch settled = new CountDownLatch(1);
            client.onEvent(event -> {
                if ("agent_settled".equals(event.path("type").asText())) {
                    settled.countDown();
                }
            });
            assertEquals("started", client.prompt("hello"));
            assertTrue(settled.await(5, TimeUnit.SECONDS));
            assertEquals("client-pong", client.getLastAssistantText().path("text").asText());
            assertTrue(client.getSessionStats().path("totalMessages").asInt() >= 2);
        } finally {
            client.close();
            server.close();
            runtime.dispose();
        }
    }

}
