package welsione.pi.sdk.core;

import welsione.pi.sdk.agent.AgentEvent;
import welsione.pi.sdk.agent.AgentTool;
import welsione.pi.sdk.ai.AssistantMessageEvent;
import welsione.pi.sdk.ai.AssistantMessageEventStream;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.Models;
import welsione.pi.sdk.ai.StopReason;
import welsione.pi.sdk.ai.ThinkingLevel;
import welsione.pi.sdk.ai.api.ApiRouter;
import welsione.pi.sdk.session.SessionManager;
import welsione.pi.sdk.tools.FileMutationQueue;
import welsione.pi.sdk.tools.Tools;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RuntimeExportsTest {
    private Model model() {
        Model m = new Model();
        m.id = "m";
        m.name = "m";
        m.provider = "mode-test";
        m.api = "mode-test";
        m.baseUrl = "http://127.0.0.1:1";
        return m;
    }

    private void registerFakeApi(String reply) {
        ApiRouter.register("mode-test", (model, context, options) -> {
            AssistantMessageEventStream stream = new AssistantMessageEventStream();
            Message.AssistantMessage partial = new Message.AssistantMessage(model.api, model.provider, model.id, System.currentTimeMillis());
            stream.push(new AssistantMessageEvent.Start(partial));
            Message.AssistantMessage finalMessage = new Message.AssistantMessage(model.api, model.provider, model.id, System.currentTimeMillis());
            finalMessage.content = List.of(new Content.TextContent(reply));
            finalMessage.stopReason = StopReason.STOP;
            stream.push(new AssistantMessageEvent.Done(StopReason.STOP, finalMessage));
            stream.end(finalMessage);
            return stream;
        });
    }

    @Test
    void fileMutationQueueSerializesPerPath(@TempDir Path dir) throws Exception {
        Path path = dir.resolve("file.txt");
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maxActive = new AtomicInteger();
        AtomicInteger finished = new AtomicInteger();
        java.util.function.Supplier<CompletableFuture<String>> op = () -> CompletableFuture.supplyAsync(() -> {
            int current = active.incrementAndGet();
            maxActive.accumulateAndGet(current, Math::max);
            try {
                Thread.sleep(40);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            active.decrementAndGet();
            finished.incrementAndGet();
            return "ok";
        });
        CompletableFuture<String> first = FileMutationQueue.withFileMutationQueue(path, op);
        CompletableFuture<String> second = Tools.withFileMutationQueue(path, op);
        CompletableFuture.allOf(first, second).get(5, TimeUnit.SECONDS);
        assertEquals("ok", first.get());
        assertEquals("ok", second.get());
        assertEquals(1, maxActive.get());
        assertEquals(2, finished.get());

        AtomicInteger syncActive = new AtomicInteger();
        AtomicInteger syncMax = new AtomicInteger();
        Thread a = new Thread(() -> Tools.withFileMutationQueue(path, () -> {
            int c = syncActive.incrementAndGet();
            syncMax.accumulateAndGet(c, Math::max);
            try { Thread.sleep(30); } catch (InterruptedException ignored) {}
            syncActive.decrementAndGet();
        }));
        Thread b = new Thread(() -> Tools.withFileMutationQueue(path, () -> {
            int c = syncActive.incrementAndGet();
            syncMax.accumulateAndGet(c, Math::max);
            try { Thread.sleep(30); } catch (InterruptedException ignored) {}
            syncActive.decrementAndGet();
        }));
        a.start(); b.start(); a.join(2000); b.join(2000);
        assertEquals(1, syncMax.get());
    }

    @Test
    void replacedSessionContextAndRuntimeCommandActions(@TempDir Path dir) throws Exception {
        registerFakeApi("one");
        Model model = model();
        CreateAgentSessionRuntimeFactory factory = ctx -> {
            AgentSession.Options options = new AgentSession.Options()
                    .cwd(ctx.cwd()).agentDir(dir).model(model)
                    .modelRuntime(ModelRuntime.forModelWithApiKey(model, "k"))
                    .sessionManager(ctx.sessionManager())
                    .thinkingLevel(ThinkingLevel.OFF);
            AgentSession created = new AgentSession(options);
            AgentSessionServices services = new AgentSessionServices(ctx.cwd(), dir,
                    created.getModelRuntime(), created.getSettings(), created.getResourceLoader(), List.of());
            return new CreateAgentSessionRuntimeResult(created, new LoadExtensionsResult(), null, services, List.of());
        };
        AgentSessionRuntime runtime = Pi.createAgentSessionRuntime(factory, new Pi.RuntimeOptions()
                .cwd(dir).agentDir(dir).sessionManager(SessionManager.inMemory()));
        AgentSession first = runtime.getSession();
        assertSame(runtime, first.getRuntime());
        ExtensionUIContext customUi = new ExtensionUIContext(first);
        first.bindExtensions(java.util.Map.of("mode", "rpc", "uiContext", customUi, "runtime", runtime));
        assertEquals("rpc", first.getExtensionMode());
        assertSame(customUi, first.getBoundUiContext());
        ExtensionCommandContext ctx = first.createReplacedSessionContext();
        assertSame(runtime, ctx.getRuntime());
        assertEquals("rpc", ctx.getMode());
        assertTrue(ctx.hasUI());
        AgentSessionRuntime.RuntimeResult created = ctx.newSession();
        assertFalse(created.cancelled());
        assertNotSame(first, runtime.getSession());
        assertSame(runtime, runtime.getSession().getRuntime());
        // fork / switch via command context
        runtime.getSession().setSessionName("branch");
        var forked = ctx.fork(runtime.getSession().getSessionId());
        assertFalse(forked.cancelled());
        Path sessionFile = runtime.getSession().getSessionFile();
        if (sessionFile != null && java.nio.file.Files.isRegularFile(sessionFile)) {
            var switched = ctx.switchSession(sessionFile);
            assertFalse(switched.cancelled());
        }
        runtime.dispose();
    }

    @Test
    void exportedAliasesAndSessionStartMetadata(@TempDir Path dir) {
        assertNotNull(EventBus.createEventBus());
        assertNotNull(ExtensionRuntime.createExtensionRuntime());
        assertEquals("Body", Frontmatter.parseFrontmatter("Body").body());
        assertEquals("x", SkillBlock.parseSkillBlock("<skill name=\"x\" location=\"/x\">\nbody\n</skill>").name());
        Model model = model();
        java.util.Map<String, Object> seen = new java.util.concurrent.ConcurrentHashMap<>();
        ExtensionFactory factory = api -> api.on("session_start", e -> {
            seen.put("reason", e.get("reason"));
            seen.put("previous", e.get("previousSessionFile"));
        });
        DefaultResourceLoader loader = new DefaultResourceLoader(new DefaultResourceLoader.Options()
                .cwd(dir).agentDir(dir).extensionFactory(factory));
        CreateAgentSessionResult result = Pi.createAgentSession(new Pi.Options()
                .cwd(dir).agentDir(dir).model(model)
                .modelRuntime(ModelRuntime.forModelWithApiKey(model, "k"))
                .sessionManager(welsione.pi.sdk.session.SessionManager.inMemory())
                .resourceLoader(loader)
                .sessionStartEvent(java.util.Map.of("reason", "resume", "previousSessionFile", "/tmp/prev.jsonl"))
                .thinkingLevel(ThinkingLevel.OFF));
        try {
            result.session.bindExtensions();
            assertEquals("resume", seen.get("reason"));
            assertEquals("/tmp/prev.jsonl", seen.get("previous"));
        } finally {
            result.session.dispose();
            Models.unregisterProvider("mode-test");
        }
    }

    @Test
    void sessionCleanupAndCacheWarmRequestOptions() {
        java.util.concurrent.atomic.AtomicInteger cleaned = new java.util.concurrent.atomic.AtomicInteger();
        Runnable unregister = SessionCleanup.registerSessionResourceCleanup("session-clean-test", cleaned::incrementAndGet);
        unregister.run();
        SessionCleanup.cleanupSessionResources("session-clean-test");
        assertEquals(0, cleaned.get());
        SessionCleanup.registerSessionResourceCleanup("session-clean-test", cleaned::incrementAndGet);
        SessionCleanup.cleanupSessionResources("session-clean-test");
        assertEquals(1, cleaned.get());
        SessionCleanup.cleanupSessionResources("session-clean-test");
        assertEquals(1, cleaned.get());

        welsione.pi.sdk.ai.StreamOptions options = welsione.pi.sdk.ai.StreamOptions.builder()
                .sessionId("s").maxTokens(500).maxRetries(3).reasoning(ThinkingLevel.HIGH).build();
        welsione.pi.sdk.util.CancellationToken token = welsione.pi.sdk.util.CancellationToken.create();
        welsione.pi.sdk.ai.StreamOptions warm = welsione.pi.sdk.ai.CacheWarming.getCacheWarmingRequestOptions(options, token);
        assertEquals(1, warm.maxTokens);
        assertEquals(0, warm.maxRetries);
        assertEquals("s", warm.sessionId);
        assertEquals(ThinkingLevel.HIGH, warm.reasoning);
        assertSame(token, warm.signal);
    }

    @Test
    void modelRegistryProviderAccessorsAndProjectTrustLoad(@TempDir Path dir) {
        Model model = model();
        ModelRuntime runtime = ModelRuntime.forModel(model);
        welsione.pi.sdk.ai.Provider provider = new welsione.pi.sdk.ai.Provider() {
            @Override public String id() { return "registry-test-provider"; }
            @Override public List<Model> getAllModels() { return List.of(model); }
        };
        model.provider = "registry-test-provider";
        runtime.registerNativeProvider(provider);
        try {
            ModelRegistry registry = new ModelRegistry(runtime);
            assertSame(provider, registry.getProvider("registry-test-provider"));
            assertSame(provider, registry.getRegisteredNativeProvider("registry-test-provider"));
            assertEquals(true, registry.getProviderAuthStatus("registry-test-provider").get("configured"));
            assertFalse(registry.hasAuth("unknown-provider"));
        } finally {
            runtime.unregisterNativeProvider("registry-test-provider");
        }
        SettingsManager settings = new SettingsManager(dir.resolve("global.json"), dir.resolve("project.json"));
        settings.setProjectTrusted(true);
        DefaultResourceLoader loader = new DefaultResourceLoader(new DefaultResourceLoader.Options()
                .cwd(dir).agentDir(dir).settingsManager(settings));
        assertNotNull(loader.loadProjectTrustExtensions());
        assertFalse(settings.isProjectTrusted());
    }

    @Test
    void extensionLoaderDiscoverAndWrapper(@TempDir Path dir) throws Exception {
        Path cwd = dir.resolve("work");
        Path agent = dir.resolve("agent");
        Files.createDirectories(cwd.resolve(".pi/extensions"));
        Files.createDirectories(agent.resolve("extensions"));
        Files.writeString(cwd.resolve(".pi/extensions/local.ts"), "// local");
        Files.writeString(agent.resolve("extensions/global.js"), "// global");
        Path configured = dir.resolve("configured");
        Files.createDirectories(configured);
        Files.writeString(configured.resolve("index.ts"), "// configured");
        Path file = dir.resolve("single.js");
        Files.writeString(file, "// single");
        LoadExtensionsResult result = ExtensionLoader.discoverAndLoadExtensions(
                List.of(configured.toString(), file.toString()), cwd, agent, EventBus.create());
        assertTrue(result.jsExtensionPaths.stream().anyMatch(p -> p.endsWith("local.ts")));
        assertTrue(result.jsExtensionPaths.stream().anyMatch(p -> p.endsWith("global.js")));
        assertTrue(result.jsExtensionPaths.stream().anyMatch(p -> p.endsWith("configured/index.ts")));
        assertTrue(result.jsExtensionPaths.stream().anyMatch(p -> p.endsWith("single.js")));
        AgentTool tool = welsione.pi.sdk.agent.AgentTools.defineTool("x", "X", welsione.pi.sdk.util.Json.parse("{\"type\":\"object\"}"),
                args -> welsione.pi.sdk.agent.AgentToolResult.text("ok"));
        assertEquals(tool, ExtensionRunner.wrapRegisteredTool(tool, null));
        assertEquals(List.of(tool), ExtensionRunner.wrapRegisteredTools(List.of(tool, "not-a-tool"), null));
        LoadExtensionsResult direct = ExtensionLoader.loadExtensions(List.of(file.toString()), cwd, agent, null);
        assertTrue(direct.jsExtensionPaths.stream().anyMatch(p -> p.endsWith("single.js")));
    }

    @Test
    void printModeTextAndJsonAndRpcMode(@TempDir Path dir) throws Exception {
        registerFakeApi("pong");
        Model model = model();
        AgentSession session = new AgentSession(new AgentSession.Options()
                .cwd(dir).agentDir(dir).model(model)
                .modelRuntime(ModelRuntime.forModelWithApiKey(model, "k"))
                .sessionManager(SessionManager.inMemory())
                .thinkingLevel(ThinkingLevel.OFF));
        AgentSessionServices services = new AgentSessionServices(dir, dir, session.getModelRuntime(),
                session.getSettings(), session.getResourceLoader(), List.of());
        AgentSessionRuntime runtime = new AgentSessionRuntime(session, services, ctx -> null, List.of(), null);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        Modes.PrintModeOptions options = new Modes.PrintModeOptions().mode("text").initialMessage("hello");
        int code = Modes.runPrintMode(runtime, options, new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        assertEquals(0, code, err.toString(StandardCharsets.UTF_8));
        assertEquals("pong", out.toString(StandardCharsets.UTF_8).trim());

        // JSON mode on a fresh session/runtime
        registerFakeApi("json reply");
        Model m2 = model();
        AgentSession s2 = new AgentSession(new AgentSession.Options()
                .cwd(dir).agentDir(dir).model(m2).modelRuntime(ModelRuntime.forModelWithApiKey(m2, "k"))
                .sessionManager(SessionManager.inMemory()).thinkingLevel(ThinkingLevel.OFF));
        AgentSessionRuntime r2 = new AgentSessionRuntime(s2, new AgentSessionServices(dir, dir,
                s2.getModelRuntime(), s2.getSettings(), s2.getResourceLoader(), List.of()),
                ctx -> null, List.of(), null);
        ByteArrayOutputStream out2 = new ByteArrayOutputStream();
        int jsonCode = Modes.runPrintMode(r2, new Modes.PrintModeOptions().mode("json").messages(List.of("hi")),
                new PrintStream(out2, true, StandardCharsets.UTF_8), System.err);
        assertEquals(0, jsonCode);
        String jsonOut = out2.toString(StandardCharsets.UTF_8);
        assertTrue(jsonOut.contains("\"type\":\"message_end\""));
        assertTrue(jsonOut.contains("json reply"));


        // RPC mode over streams
        registerFakeApi("rpc reply");
        Model m3 = model();
        AgentSession s3 = new AgentSession(new AgentSession.Options()
                .cwd(dir).agentDir(dir).model(m3).modelRuntime(ModelRuntime.forModelWithApiKey(m3, "k"))
                .sessionManager(SessionManager.inMemory()).thinkingLevel(ThinkingLevel.OFF));
        AgentSessionRuntime r3 = new AgentSessionRuntime(s3, new AgentSessionServices(dir, dir,
                s3.getModelRuntime(), s3.getSettings(), s3.getResourceLoader(), List.of()),
                ctx -> null, List.of(), null);
        ByteArrayOutputStream rpcOut = new ByteArrayOutputStream();
        CompletableFuture<Void> rpc = Modes.runRpcMode(r3,
                new ByteArrayInputStream("{\"type\":\"get_state\",\"id\":\"1\"}\n".getBytes(StandardCharsets.UTF_8)), rpcOut);
        rpc.get(3, TimeUnit.SECONDS);
        assertTrue(rpcOut.toString(StandardCharsets.UTF_8).contains("\"type\":\"response\""));
    }
}
