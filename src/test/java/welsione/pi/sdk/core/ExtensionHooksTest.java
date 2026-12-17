package welsione.pi.sdk.core;

import welsione.pi.sdk.agent.AgentContext;
import welsione.pi.sdk.agent.AgentToolResult;
import welsione.pi.sdk.agent.Hooks;
import welsione.pi.sdk.ai.AssistantMessageEvent;
import welsione.pi.sdk.ai.AssistantMessageEventStream;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.StopReason;
import welsione.pi.sdk.ai.ThinkingLevel;
import welsione.pi.sdk.ai.api.ApiRouter;
import welsione.pi.sdk.session.SessionManager;
import welsione.pi.sdk.util.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ExtensionHooksTest {
    private Model model(Path agentDir) throws Exception {
        Model m = new Model();
        m.id = "hook-model";
        m.name = "Hook Model";
        m.provider = "hook-test";
        m.api = "hook-test";
        m.baseUrl = "http://127.0.0.1:1/v1";
        m.reasoning = true;
        java.nio.file.Files.writeString(agentDir.resolve("models.json"), """
                {"providers":{"hook-test":{"api":"hook-test","apiKey":"k","baseUrl":"http://127.0.0.1:1/v1",
                  "models":[{"id":"hook-model","name":"Hook Model","reasoning":true}]}}}
                """);
        return m;
    }

    private void registerFakeApi(List<String> replies, AtomicReference<List<Message>> capturedContext) {
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        ApiRouter.register("hook-test", (model, context, options) -> {
            capturedContext.set(new ArrayList<>(context));
            int index = Math.min(calls.getAndIncrement(), replies.size() - 1);
            String reply = replies.get(index);
            AssistantMessageEventStream stream = new AssistantMessageEventStream();
            Message.AssistantMessage partial = new Message.AssistantMessage(model.api, model.provider, model.id, System.currentTimeMillis());
            stream.push(new AssistantMessageEvent.Start(partial));
            Message.AssistantMessage finalMessage = new Message.AssistantMessage(model.api, model.provider, model.id, System.currentTimeMillis());
            if (reply.startsWith("tool:")) {
                String name = reply.substring(5);
                finalMessage.content = List.of(new Content.ToolCall("call-" + name, name, Json.parse("{}")));
                finalMessage.stopReason = StopReason.TOOL_USE;
            } else {
                finalMessage.content = List.of(new Content.TextContent(reply));
                finalMessage.stopReason = StopReason.STOP;
            }
            stream.push(new AssistantMessageEvent.Done(finalMessage.stopReason, finalMessage));
            stream.end(finalMessage);
            return stream;
        });
    }

    @Test
    void inputBeforeStartContextToolAndEvents(@TempDir Path dir) throws Exception {
        Path agentDir = dir.resolve("agent");
        Path cwd = dir.resolve("work");
        java.nio.file.Files.createDirectories(agentDir);
        java.nio.file.Files.createDirectories(cwd);
        Model model = model(agentDir);
        AtomicReference<List<Message>> captured = new AtomicReference<>();
        registerFakeApi(List.of("ok reply"), captured);

        List<String> seen = new ArrayList<>();
        List<String> extensionEvents = new ArrayList<>();
        ExtensionFactory factory = api -> {
            api.registerTool(welsione.pi.sdk.agent.AgentTools.defineTool("nested_echo", "Nested echo",
                    Json.parse("{\"type\":\"object\",\"properties\":{\"text\":{\"type\":\"string\"}},\"required\":[\"text\"]}"),
                    args -> AgentToolResult.text("echo:" + args.path("text").asText())));
            api.on("input", e -> {
                String text = String.valueOf(e.get("text"));
                seen.add("input:" + text);
                if ("block".equals(text)) {
                    e.result = Map.of("action", "handled");
                } else if ("hi".equals(text)) {
                    e.result = Map.of("action", "transform", "text", "fixed prompt");
                }
            });
            api.on("before_agent_start", e -> {
                seen.add("before:" + e.get("prompt"));
                if ("fixed prompt".equals(e.get("prompt"))) {
                    e.result = Map.of("systemPrompt", "OVERRIDE PROMPT",
                            "message", Map.of("customType", "hook-note", "content", "extra note", "display", true));
                }
            });
            api.on("context", e -> {
                seen.add("context");
                e.result = Map.of("messages", List.of(new Message.UserMessage(
                        List.of(new Content.TextContent("rewritten context")), 1L)));
            });
            api.on("model_select", e -> extensionEvents.add("model:" + e.get("source")
                    + ":" + ((Model) e.get("newModel")).id));
            api.on("thinking_level_select", e -> extensionEvents.add("thinking:" + e.get("level")));
            api.on("session_info_changed", e -> extensionEvents.add("name:" + e.get("name")));
            api.on("tool_result", e -> {
                if ("echo".equals(((Content.ToolCall) e.get("toolCall")).name)) {
                    e.result = Map.of("content", List.of(Map.of("type", "text", "text", "changed result")),
                            "details", Map.of("x", 1), "isError", false);
                }
            });
            api.on("session_before_tree", e -> e.result = Map.of("cancel", true));
            api.on("agent_settled", e -> seen.add("settled:" + e.get("aborted")));
        };
        DefaultResourceLoader loader = new DefaultResourceLoader(new DefaultResourceLoader.Options()
                .cwd(cwd).agentDir(agentDir).extensionFactory(factory));
        AgentSession session = Pi.createAgentSession(new Pi.Options()
                .cwd(cwd).agentDir(agentDir).model("hook-test/hook-model")
                .thinkingLevel(ThinkingLevel.OFF)
                .resourceLoader(loader).tools(List.of("read"))).session;
        try {
            session.bindExtensions();
            // input handled: no prompt/stream/events
            session.prompt("block");
            assertTrue(seen.contains("input:block"));
            assertNull(session.getLastAssistantText());
            assertTrue(captured.get() == null);

            session.prompt("hi");
            // transformed prompt reaches before_agent_start and provider; context override applied
            assertEquals("ok reply", session.getLastAssistantText());
            assertTrue(seen.contains("input:hi"));
            assertTrue(seen.contains("before:fixed prompt"));
            assertTrue(seen.contains("context"));
            assertTrue(seen.contains("settled:false"));
            List<Message> providerContext = captured.get();
            assertEquals(1, providerContext.size());
            assertEquals("rewritten context", Content.contentText(((Message.UserMessage) providerContext.get(0)).content));
            // system prompt override was applied to the transcript's system message
            Message.SystemMessage system = session.getMessages().stream()
                    .filter(m -> m instanceof Message.SystemMessage).map(m -> (Message.SystemMessage) m)
                    .reduce((a, b) -> b).orElse(null);
            assertNotNull(system);
            assertEquals("OVERRIDE PROMPT", Content.contentText(system.content));
            // custom message from before_agent_start was injected
            assertTrue(session.getAgent().getMessages().stream().anyMatch(m -> m instanceof Message.CustomMessage c
                    && "hook-note".equals(c.customType)));

            // tool_result override merge with existing after tool image normalization hook
            AgentToolResult original = AgentToolResult.text("original");
            Hooks.AfterToolCallContext ctx = new Hooks.AfterToolCallContext(
                    new Message.AssistantMessage("hook-test", "hook-test", "hook-model", 1L),
                    new Content.ToolCall("c1", "echo", Json.parse("{}")), Json.parse("{}"), original, false,
                    new AgentContext(List.of(), List.of()));
            Hooks.AfterToolCallResult overridden = session.getAgent().afterToolCall.apply(ctx);
            assertNotNull(overridden);
            assertEquals("changed result", Content.contentText(overridden.content));
            assertEquals(1, overridden.details.path("x").asInt());
            assertEquals(false, overridden.isError);

            // model/thinking/name/tree events
            session.setModel(session.getModel());
            session.setThinkingLevel(ThinkingLevel.OFF);
            session.setSessionName("new name");
            String someEntry = session.getSessionManager().getEntries().stream()
                    .filter(e -> e instanceof welsione.pi.sdk.session.SessionEntry.MessageEntry)
                    .map(e -> e.id()).findFirst().orElse(null);
            if (someEntry != null) {
                var result = session.navigateTree(someEntry);
                assertTrue(result.cancelled());
            }
            assertTrue(extensionEvents.stream().anyMatch(e -> e.startsWith("model:")));
            assertTrue(extensionEvents.stream().anyMatch(e -> e.equals("thinking:OFF")));
            assertTrue(extensionEvents.stream().anyMatch(e -> e.equals("name:new name")));
            // ctx.executeTool validates, runs hooks and returns an outcome instead of throwing
            ExtensionContext extCtx = new ExtensionContext(session);
            AgentToolCallOutcome nested = extCtx.executeTool("nested_echo", Map.of("text", "hi"), null);
            assertFalse(nested.isError);
            assertEquals("echo:hi", Content.contentText(nested.result.content));
            assertNotNull(nested.durationMs);
            assertTrue(nested.toolCall.id.startsWith("nested/nested_echo/"));
            AgentToolCallOutcome unknownTool = extCtx.executeTool("missing_tool", Map.of(), null);
            assertTrue(unknownTool.isError);
            assertTrue(Content.contentText(unknownTool.result.content).contains("Unknown tool"));
            AgentToolCallOutcome invalidArgs = extCtx.executeTool("nested_echo", Map.of(), null);
            assertTrue(invalidArgs.isError);
            assertTrue(Content.contentText(invalidArgs.result.content).contains("Validation failed"));
        } finally {
            session.dispose();
        }
    }
}
