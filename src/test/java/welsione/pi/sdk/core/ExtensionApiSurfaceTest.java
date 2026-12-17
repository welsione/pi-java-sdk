package welsione.pi.sdk.core;

import com.fasterxml.jackson.databind.JsonNode;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.Models;
import welsione.pi.sdk.ai.ThinkingLevel;
import welsione.pi.sdk.ai.Usage;
import welsione.pi.sdk.agent.AgentToolResult;
import welsione.pi.sdk.agent.AgentTools;
import welsione.pi.sdk.mcp.McpConfig;
import welsione.pi.sdk.session.SessionEntry;
import welsione.pi.sdk.session.SessionManager;
import welsione.pi.sdk.util.Json;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ExtensionApiSurfaceTest {
    private Model model(String provider, String id) {
        Model m = new Model();
        m.id = id;
        m.name = id;
        m.api = "openai-completions";
        m.provider = provider;
        m.baseUrl = "http://127.0.0.1:1/v1";
        m.reasoning = true;
        return m;
    }

    private AgentSession session(Path dir) {
        Model m = model("ext-api-provider", "m1");
        return new AgentSession(new AgentSession.Options()
                .cwd(dir).model(m)
                .modelRuntime(ModelRuntime.forModelWithApiKey(m, "k"))
                .sessionManager(SessionManager.inMemory())
                .thinkingLevel(ThinkingLevel.OFF));
    }

    @Test
    void eventsFlagsCommandsRenderersAndSessionActions(@TempDir Path dir) throws Exception {
        AgentSession session = session(dir);
        try {
            ExtensionAPI api = new ExtensionAPI(session);
            List<String> seen = new ArrayList<>();
            Runnable off = api.on("ping", e -> seen.add(String.valueOf(e.get("n"))));
            api.on("ping", e -> seen.add("wild"));
            java.util.concurrent.atomic.AtomicReference<ExtensionContext> receivedCtx = new java.util.concurrent.atomic.AtomicReference<>();
            api.on("ping", (e, ctx) -> {
                receivedCtx.set(ctx);
                seen.add("ctx:" + e.get("n"));
            });
            api.dispatch(new ExtensionEvent("ping").put("n", 1));
            api.dispatch(new ExtensionEvent("ping").put("n", 2));
            assertEquals(List.of("1", "wild", "ctx:1", "2", "wild", "ctx:2"), seen);
            assertNotNull(receivedCtx.get());
            assertSame(session, receivedCtx.get().getSession());
            assertNotNull(receivedCtx.get().getModel());
            off.run();
            seen.clear();
            seen.clear();
            api.dispatch(new ExtensionEvent("ping").put("n", 3));
            assertEquals(List.of("wild", "ctx:3"), seen);

            api.registerFlag("plan", true, "Plan mode");
            assertEquals(true, api.getFlag("plan"));
            api.setFlagValue("plan", false);
            assertEquals(false, api.getFlag("plan"));
            api.registerFlag("format", "json", "Output format");
            assertEquals("json", api.getFlag("format"));
            assertNull(api.getFlag("missing"));
            assertEquals(2, api.getFlagDescriptors().size());
            assertEquals(false, api.getFlagValues().get("plan"));

            api.registerCommand("cmd", "Run cmd", ctx -> {}, prefix -> List.of("one", "two"));
            api.registerShortcut("ctrl+p", "Print", ctx -> {});
            api.registerMessageRenderer("custom", new Object());
            api.registerEntryRenderer("entry", new Object());
            api.registerToolRenderer(new Object());
            api.registerMarkdownTransformer(new Object(), List.of("user"));
            assertEquals("Run cmd", api.getCommandInfo("cmd").description());
            assertEquals(List.of("one", "two"), api.getCommandInfo("cmd").getArgumentCompletions().apply("o"));
            assertEquals(1, api.getCommandInfos().size());
            assertEquals(1, api.getShortcuts().size());
            assertNotNull(api.getMessageRenderer("custom"));
            assertNotNull(api.getEntryRenderer("entry"));
            assertEquals(1, api.getToolRenderers().size());
            assertEquals(1, api.getMarkdownTransformers().size());
            assertEquals(List.of("user"), api.getMarkdownTransformers().get(0).messageTypes());

            api.appendEntry("ext_state", Map.of("x", 1));
            api.appendUsage("subagent", "ext-api-provider", "m1", new Usage(10, 2, 1, 0), "note");
            api.setLabel(session.getSessionManager().getLeafId(), "mark");
            api.setSessionName("My Session");
            assertEquals("My Session", api.getSessionName());
            api.sendMessage("note", "hello", true, Map.of("k", "v"), null);
            assertTrue(session.getSessionManager().getEntries().stream().anyMatch(e -> e instanceof SessionEntry.CustomEntry c
                    && "ext_state".equals(c.customType)));
            assertTrue(session.getSessionManager().getEntries().stream().anyMatch(e -> e instanceof SessionEntry.UsageEntry u
                    && "subagent".equals(u.kind)));
            assertTrue(session.getSessionManager().getEntries().stream().anyMatch(e -> e instanceof SessionEntry.LabelEntry l
                    && "mark".equals(l.label)));
            assertTrue(session.getSessionManager().getEntries().stream().anyMatch(e -> e instanceof SessionEntry.CustomMessageEntry c
                    && "note".equals(c.customType)));
            assertEquals("My Session", session.getSessionName());

            assertEquals(List.of("read"), api.getActiveTools().stream().filter(n -> n.equals("read")).toList());
            assertFalse(api.getAllTools().isEmpty());
            assertNotNull(api.getSettings());
            api.setActiveTools(List.of("read", "bash"));
            assertTrue(api.getActiveTools().contains("bash"));
            api.setActiveTools(List.of("read"));
            assertFalse(api.getActiveTools().contains("bash"));

            assertFalse(api.setModel(model("no-auth-provider", "x")).get());
            assertTrue(api.setModel(session.getModel()).get());
            api.setThinkingLevel(ThinkingLevel.HIGH);
            assertEquals(ThinkingLevel.HIGH, api.getThinkingLevel());
            api.setThinkingLevel(ThinkingLevel.OFF);
        } finally {
            session.close();
        }
    }

    @Test
    void execProvidersMcpNamespacesAndVirtualModels(@TempDir Path dir) throws Exception {
        AgentSession session = session(dir);
        try {
            ExtensionAPI api = new ExtensionAPI(session);
            ExecResult echo = api.exec("sh", List.of("-c", "printf 'hello'"), new ExecOptions().cwd(dir.toString())).get();
            assertEquals(0, echo.code);
            assertEquals("hello", echo.stdout);
            assertFalse(echo.killed);
            ExecResult timeout = api.exec("sh", List.of("-c", "sleep 2"), new ExecOptions().timeout(50)).get();
            assertTrue(timeout.killed);
            assertNotEquals(0, timeout.code);
            ExecResult aborted = api.exec("sh", List.of("-c", "echo nope"),
                    new ExecOptions().signal(welsione.pi.sdk.util.CancellationToken.cancelled("stop"))).get();
            assertTrue(aborted.killed);
            ExecResult truncated = api.exec("sh", List.of("-c", "printf 'abcdefghij'"),
                    new ExecOptions().maxBuffer(3)).get();
            assertTrue(truncated.truncated);
            assertTrue(truncated.code != 0);

            Models.ProviderConfig config = new Models.ProviderConfig();
            config.api = "openai-completions";
            config.baseUrl = "http://127.0.0.1:1/v1";
            api.registerProvider("ext-api-new-provider", config, List.of(model("ext-api-new-provider", "pm")));
            assertNotNull(Models.getModel("ext-api-new-provider", "pm"));
            api.registerProvider("ext-api-new-provider", config);
            api.unregisterProvider("ext-api-new-provider");
            assertNull(Models.getModel("ext-api-new-provider", "pm"));

            McpConfig.ServerConfig mcpConfig = new McpConfig.ServerConfig();
            mcpConfig.url = "http://127.0.0.1:1/mcp";
            api.registerMcpServer("srv", mcpConfig);
            assertEquals(1, api.getMcpServers().size());
            assertFalse(api.getMcpServers().get(0).connected());
            assertThrows(IllegalStateException.class, () -> api.registerMcpServer("srv", mcpConfig));
            api.unregisterMcpServer("srv");
            assertTrue(api.getMcpServers().isEmpty());

            CompletableFuture<String> ready = new CompletableFuture<>();
            api.registerPendingNamespace("ns", ready);
            assertEquals(1, api.getPendingNamespaces().size());
            assertEquals("ns", api.getPendingNamespaces().get(0).namespace());
            ready.complete("ok");
            assertTrue(api.getPendingNamespaces().isEmpty());

            api.registerVirtualModel("vp", "vm", Map.of("route", "x"));
            assertEquals(1, api.getVirtualModels().size());
            api.unregisterVirtualModel("vp", "vm");
            assertTrue(api.getVirtualModels().isEmpty());

            api.events.on("ch", v -> assertEquals("x", v));
            api.events.emit("ch", "x");
            api.dispose();
            api.events.emit("ch", "ignored");
        } finally {
            session.close();
            Models.unregisterProvider("ext-api-new-provider");
        }
    }
}
