package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.AssistantMessageEvent;
import welsione.pi.sdk.ai.AssistantMessageEventStream;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.StopReason;
import welsione.pi.sdk.ai.ThinkingLevel;
import welsione.pi.sdk.ai.api.ApiRouter;
import welsione.pi.sdk.session.SessionEntry;
import welsione.pi.sdk.session.SessionManager;
import org.junit.jupiter.api.BeforeEach;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * SDK surface alignment tests: createAgentSession result, session methods, options
 * (tools/scoped models/resource loader), services/runtime, and tree/navigation APIs.
 */
class SdkAlignmentTest {

    private static final AtomicReference<String> lastUserText = new AtomicReference<>();

    @BeforeEach
    void registerFakeProvider() {
        lastUserText.set(null);
        ApiRouter.register("sdk-test", (model, context, options) -> {
            for (int i = context.size() - 1; i >= 0; i--) {
                if (context.get(i) instanceof Message.UserMessage user) {
                    lastUserText.set(Content.contentText(user.content));
                    break;
                }
            }
            AssistantMessageEventStream stream = new AssistantMessageEventStream();
            Message.AssistantMessage partial = new Message.AssistantMessage(
                    model.api, model.provider, model.id, System.currentTimeMillis());
            stream.push(new AssistantMessageEvent.Start(partial));
            Message.AssistantMessage finalMessage = new Message.AssistantMessage(
                    model.api, model.provider, model.id, System.currentTimeMillis());
            finalMessage.content = List.of(new Content.TextContent("pong"));
            finalMessage.stopReason = StopReason.STOP;
            stream.push(new AssistantMessageEvent.Done(StopReason.STOP, finalMessage));
            stream.end(finalMessage);
            return stream;
        });
    }

    private Path prepareAgentDir(Path tempDir) throws Exception {
        Path agentDir = tempDir.resolve("agent");
        Files.createDirectories(agentDir);
        Files.writeString(agentDir.resolve("models.json"), """
                {
                  "providers": {
                    "sdk-test": {
                      "api": "sdk-test",
                      "apiKey": "test-key",
                      "baseUrl": "http://127.0.0.1:1/v1",
                      "models": [
                        {"id": "m1", "name": "Model 1"},
                        {"id": "m2", "name": "Model 2", "reasoning": true,
                         "thinkingLevelMap": {"off": null, "low": "low", "high": "high"}}
                      ]
                    }
                  }
                }
                """);
        Files.writeString(agentDir.resolve("settings.json"), """
                {"defaultProvider": "sdk-test", "defaultModel": "m1", "defaultThinkingLevel": "off"}
                """);
        return agentDir;
    }

    @Test
    void createAgentSessionResultAndMinimalExample(@TempDir Path tempDir) throws Exception {
        Path agentDir = prepareAgentDir(tempDir);
        Path cwd = tempDir.resolve("work");
        Files.createDirectories(cwd);

        CreateAgentSessionResult result = Pi.createAgentSession(new Pi.Options()
                .cwd(cwd)
                .agentDir(agentDir)
                .tools(List.of("read")));
        AgentSession session = result.session;
        assertNotNull(session);
        assertNotNull(result.extensionsResult);
        assertNull(result.modelFallbackMessage);
        assertEquals("sdk-test", session.getModel().provider);
        assertEquals("m1", session.getModel().id);
        assertEquals(List.of("read"), session.getActiveToolNames());
        assertEquals(1, session.getAllTools().size());
        assertEquals("read", session.getToolDefinition("read").name);

        session.prompt("What files are in the current directory?");
        assertEquals("pong", session.getLastAssistantText());
        assertTrue(session.waitForIdle().isDone());
        assertTrue(session.isIdle());
        assertEquals("What files are in the current directory?", lastUserText.get());
        assertNotNull(session.getContextUsage());
        assertTrue(session.exportToJsonl().contains("\"type\":\"message\""));
        session.dispose();
    }

    @Test
    void toolAllowlistExcludeModifiersAndValidation(@TempDir Path tempDir) throws Exception {
        Path agentDir = prepareAgentDir(tempDir);
        Path cwd = tempDir.resolve("work");
        Files.createDirectories(cwd);

        AgentSession allow = Pi.createAgentSession(new Pi.Options()
                .cwd(cwd).agentDir(agentDir).model("sdk-test/m1")
                .tools(List.of("read", "grep*")).excludeTools(List.of("grep"))).session;
        assertEquals(List.of("read"), allow.getActiveToolNames());
        allow.dispose();

        AgentSession modifiers = Pi.createAgentSession(new Pi.Options()
                .cwd(cwd).agentDir(agentDir).model("sdk-test/m1")
                .tools(List.of("+grep", "-bash"))).session;
        assertTrue(modifiers.getActiveToolNames().contains("grep"));
        assertTrue(modifiers.getActiveToolNames().contains("read"));
        assertFalse(modifiers.getActiveToolNames().contains("bash"));
        modifiers.setActiveToolsByName(List.of("read", "write"));
        assertEquals(List.of("read", "write"), modifiers.getActiveToolNames());
        modifiers.dispose();

        assertThrows(IllegalArgumentException.class, () -> Pi.createAgentSession(new Pi.Options()
                .cwd(cwd).agentDir(agentDir).model("sdk-test/m1")
                .tools(List.of("read", "+grep"))));

        AgentSession noTools = Pi.createAgentSession(new Pi.Options()
                .cwd(cwd).agentDir(agentDir).model("sdk-test/m1")
                .noTools("builtin")).session;
        assertTrue(noTools.getActiveToolNames().isEmpty());
        noTools.dispose();
    }

    @Test
    void scopedModelCyclingAndThinkingLevels(@TempDir Path tempDir) throws Exception {
        Path agentDir = prepareAgentDir(tempDir);
        Path cwd = tempDir.resolve("work");
        Files.createDirectories(cwd);
        Model m1 = welsione.pi.sdk.ai.Models.getModel("sdk-test", "m1");
        Model m2 = welsione.pi.sdk.ai.Models.getModel("sdk-test", "m2");
        AgentSession session = Pi.createAgentSession(new Pi.Options()
                .cwd(cwd).agentDir(agentDir).model(m1)
                .scopedModels(List.of(new ScopedModel(m1), new ScopedModel(m2)))
                .tools(List.of("read"))).session;
        assertEquals(List.of(ThinkingLevel.OFF), session.getAvailableThinkingLevels());

        ModelCycleResult result = session.cycleModel("forward", null);
        assertNotNull(result);
        assertTrue(result.isScoped());
        assertEquals("m2", result.model().id);
        assertEquals("m2", session.getModel().id);
        assertTrue(session.supportsThinking());
        // m2 supports OFF, LOW, HIGH.
        assertEquals(List.of(ThinkingLevel.OFF, ThinkingLevel.LOW, ThinkingLevel.HIGH),
                session.getAvailableThinkingLevels());
        ThinkingLevel next = session.cycleThinkingLevel();
        assertEquals(ThinkingLevel.LOW, next);
        session.setThinkingLevel(ThinkingLevel.HIGH, new ModelMutationOptions().persist(true));
        assertEquals("high", session.getSettingsManager().getDefaultThinkingLevel());
        session.dispose();
    }

    @Test
    void resourceLoaderAndPromptTemplateExpansion(@TempDir Path tempDir) throws Exception {
        Path agentDir = prepareAgentDir(tempDir);
        Path cwd = tempDir.resolve("work");
        Files.createDirectories(cwd);
        Files.writeString(cwd.resolve("AGENTS.md"), "Project instructions here.");
        Files.createDirectories(agentDir.resolve("prompts"));
        Files.writeString(agentDir.resolve("prompts").resolve("review.md"), """
                ---
                description: Review helper
                ---
                Review $1 please.
                """);
        ResourceLoader loader = new DefaultResourceLoader(new DefaultResourceLoader.Options()
                .cwd(cwd)
                .agentDir(agentDir)
                .systemPrompt("CUSTOM SYSTEM PROMPT")
                .appendSystemPrompt(List.of("APPENDED PROMPT")));
        AgentSession session = Pi.createAgentSession(new Pi.Options()
                .cwd(cwd).agentDir(agentDir).model("sdk-test/m1")
                .resourceLoader(loader).tools(List.of("read"))).session;
        assertTrue(session.getResourceLoader() == loader);
        String prompt = session.getSystemPrompt();
        assertTrue(prompt.contains("CUSTOM SYSTEM PROMPT"));
        assertTrue(prompt.contains("APPENDED PROMPT"));
        assertTrue(prompt.contains("Project instructions here."));
        assertEquals(1, session.getPromptTemplates().size());

        session.prompt("/review src/App.java");
        assertEquals("Review src/App.java please.", lastUserText.get().strip());
        session.prompt("/review src/App.java", new PromptOptions().expandPromptTemplates(false));
        assertEquals("/review src/App.java", lastUserText.get());
        session.dispose();
    }

    @Test
    void sessionManagerTreeLabelAndNavigation(@TempDir Path tempDir) throws Exception {
        Path agentDir = prepareAgentDir(tempDir);
        Path cwd = tempDir.resolve("work");
        Files.createDirectories(cwd);
        AgentSession session = Pi.createAgentSession(new Pi.Options()
                .cwd(cwd).agentDir(agentDir).model("sdk-test/m1").tools(List.of("read"))).session;
        session.prompt("first");
        session.prompt("second");

        SessionManager manager = session.getSessionManager();
        assertNotNull(manager.getHeader());
        assertTrue(manager.getEntryCount() >= 4);
        assertNotNull(manager.getLeafEntry());
        assertEquals(1, manager.getTree().size());
        List<AgentSession.UserMessageForFork> users = session.getUserMessagesForForking();
        assertEquals(2, users.size());
        assertEquals("first", users.get(0).text());

        String targetId = users.get(1).entryId();
        manager.appendLabelChange(targetId, "checkpoint");
        assertEquals("checkpoint", manager.getLabel(targetId));

        AgentSession.TreeNavigationResult nav = session.navigateTree(targetId);
        assertFalse(nav.cancelled());
        assertEquals("second", nav.editorText());
        assertEquals(manager.getEntry(targetId).parentId(), manager.getLeafId());
        session.dispose();
    }

    @Test
    void servicesAndRuntimeReplacement(@TempDir Path tempDir) throws Exception {
        Path agentDir = prepareAgentDir(tempDir);
        Path cwd = tempDir.resolve("work");
        Files.createDirectories(cwd);

        AgentSessionServices services = Pi.createAgentSessionServices(new Pi.ServicesOptions()
                .cwd(cwd).agentDir(agentDir));
        AtomicReference<AgentSessionServices> latestServices = new AtomicReference<>(services);
        CreateAgentSessionRuntimeFactory factory = context -> {
            AgentSessionServices contextServices = new AgentSessionServices(
                    context.cwd(), context.agentDir(), services.modelRuntime,
                    services.settingsManager, services.resourceLoader, services.diagnostics);
            latestServices.set(contextServices);
            CreateAgentSessionResult result = Pi.createAgentSessionFromServices(
                    new Pi.FromServicesOptions()
                            .services(contextServices)
                            .sessionManager(context.sessionManager())
                            .tools(List.of("read")));
            return new CreateAgentSessionRuntimeResult(result.session, result.extensionsResult,
                    result.modelFallbackMessage, contextServices, services.diagnostics);
        };
        AgentSessionRuntime runtime = Pi.createAgentSessionRuntime(factory,
                new Pi.RuntimeOptions().cwd(cwd).agentDir(agentDir));
        String originalId = runtime.getSession().getSessionId();
        assertNotNull(runtime.getSession());
        assertEquals(cwd, runtime.getCwd());

        AgentSessionRuntime.RuntimeResult switched = runtime.newSession();
        assertFalse(switched.cancelled());
        assertFalse(originalId.equals(runtime.getSession().getSessionId()));
        // Export a session and import/switch into it.
        runtime.getSession().prompt("hello runtime");
        Path exported = tempDir.resolve("exported.jsonl");
        runtime.getSession().exportToJsonl(exported);
        AgentSessionRuntime.RuntimeResult imported = runtime.importFromJsonl(exported);
        assertFalse(imported.cancelled());
        assertEquals("pong", runtime.getSession().getLastAssistantText());

        runtime.dispose();
        assertThrows(SessionImportFileNotFoundError.class,
                () -> runtime.importFromJsonl(tempDir.resolve("missing.jsonl")));
    }

    @Test
    void modelRuntimeCreateOptionsAndRuntimeKeys(@TempDir Path tempDir) throws Exception {
        Path agentDir = prepareAgentDir(tempDir);
        Path authFile = tempDir.resolve("custom-auth.json");
        Files.writeString(authFile, """
                {"sdk-test": {"type": "api_key", "key": "file-key"}}
                """);
        ModelRuntime runtime = ModelRuntime.create(new ModelRuntime.CreateOptions()
                .authPath(authFile)
                .modelsPath(agentDir.resolve("models.json")));
        assertNotNull(runtime.getModel("sdk-test", "m1"));
        assertTrue(runtime.hasConfiguredAuth("sdk-test"));
        assertFalse(runtime.getAvailable().isEmpty());
        assertEquals("file-key", runtime.resolveApiKey(runtime.getModel("sdk-test", "m1")));
        runtime.setRuntimeApiKey("sdk-test", "runtime-key");
        assertEquals("runtime-key", runtime.resolveApiKey(runtime.getModel("sdk-test", "m1")));
        runtime.removeRuntimeApiKey("sdk-test");
        assertEquals("file-key", runtime.resolveApiKey(runtime.getModel("sdk-test", "m1")));
    }

    @Test
    void resourceLoaderOverridesAndBindingStubs(@TempDir Path tempDir) throws Exception {
        Path agentDir = prepareAgentDir(tempDir);
        Path cwd = tempDir.resolve("work");
        Files.createDirectories(cwd);
        Skills.Skill customSkill = new Skills.Skill("custom-skill", "Custom override skill",
                Path.of("/virtual/SKILL.md"), Path.of("/virtual"), false);
        ResourceLoader loader = new DefaultResourceLoader(new DefaultResourceLoader.Options()
                .cwd(cwd)
                .agentDir(agentDir)
                .systemPromptOverride(base -> "OVERRIDE PROMPT")
                .appendSystemPromptOverride(base -> List.of("APPENDED OVERRIDE"))
                .skillsOverride(base -> new ResourceLoader.SkillsResult(List.of(customSkill), List.of())));
        assertEquals("OVERRIDE PROMPT", loader.getSystemPrompt());
        assertTrue(loader.getAppendSystemPrompt().contains("APPENDED OVERRIDE"));
        assertEquals(1, loader.getSkills().skills().size());
        assertEquals("custom-skill", loader.getSkills().skills().get(0).name);

        CreateAgentSessionResult result = Pi.createAgentSession(new Pi.Options()
                .cwd(cwd).agentDir(agentDir).model("sdk-test/m1")
                .resourceLoader(loader).tools(List.of("read")));
        AgentSession session = result.session;
        assertTrue(session.getSystemPrompt().contains("OVERRIDE PROMPT"));
        assertTrue(session.getSystemPrompt().contains("APPENDED OVERRIDE"));
        assertTrue(session.getSystemPrompt().contains("custom-skill"));
        session.bindExtensions();
        assertFalse(session.hasExtensionHandlers("tool_call"));
        assertNotNull(session.getExtensionRunner());
        session.dispose();
    }

    @Test
    void sessionListContinueRecentAndModelFallback(@TempDir Path tempDir) throws Exception {
        Path agentDir = prepareAgentDir(tempDir);
        Path cwd = tempDir.resolve("work");
        Files.createDirectories(cwd);
        SessionManager first = SessionManager.create(cwd, agentDir);
        first.appendMessage(new Message.UserMessage(
                List.of(new Content.TextContent("first message")), System.currentTimeMillis()));
        List<SessionManager.SessionInfo> listed = SessionManager.list(cwd, first.getSessionDir());
        assertEquals(1, listed.size());
        assertEquals(first.getSessionId(), listed.get(0).id());
        assertEquals(first.getSessionFile(), listed.get(0).path());
        assertEquals("first message", listed.get(0).firstMessage());
        SessionManager continued = SessionManager.continueRecent(cwd, agentDir);
        assertEquals(first.getSessionId(), continued.getSessionId());
    }

    @Test
    void storedModelRestoreFallbackMessage(@TempDir Path tempDir) throws Exception {
        Path agentDir = prepareAgentDir(tempDir);
        Path cwd = tempDir.resolve("work");
        Files.createDirectories(cwd);
        SessionManager existing = SessionManager.inMemory();
        existing.appendModelChange("missing-provider", "missing-model");
        existing.appendMessage(new Message.UserMessage(
                List.of(new Content.TextContent("old")), System.currentTimeMillis()));
        CreateAgentSessionResult result = Pi.createAgentSession(new Pi.Options()
                .cwd(cwd).agentDir(agentDir).sessionManager(existing).tools(List.of()));
        assertNotNull(result.modelFallbackMessage);
        assertTrue(result.modelFallbackMessage.contains("missing-provider/missing-model"));
        assertEquals("m1", result.session.getModel().id);
        result.session.dispose();
    }
}
