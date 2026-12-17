package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.ThinkingLevel;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.session.SessionManager;
import welsione.pi.sdk.util.CancellationToken;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ExtensionUiContextTest {
    private AgentSession session(Path dir) {
        Model m = new Model();
        m.id = "m";
        m.name = "m";
        m.provider = "ui-test";
        m.api = "openai-completions";
        m.baseUrl = "http://127.0.0.1:1/v1";
        return new AgentSession(new AgentSession.Options()
                .cwd(dir).model(m)
                .modelRuntime(ModelRuntime.forModelWithApiKey(m, "k"))
                .sessionManager(SessionManager.inMemory())
                .thinkingLevel(ThinkingLevel.OFF));
    }

    @Test
    void contextExposesSessionStateAndCommandHelpers(@TempDir Path dir) {
        AgentSession session = session(dir);
        try {
            ExtensionCommandContext ctx = new ExtensionCommandContext(session, "one two", List.of("one", "two"));
            assertEquals(dir, ctx.getCwdPath());
            assertEquals(dir.toString(), ctx.getCwd());
            assertEquals("print", ctx.getMode());
            assertFalse(ctx.hasUI());
            assertSame(session.getSessionManager(), ctx.getSessionManager());
            assertNotNull(ctx.getModelRegistry());
            assertEquals("m", ctx.getModel().id);
            assertTrue(ctx.getScopedModels().isEmpty());
            assertEquals(ThinkingLevel.OFF, ctx.getThinkingLevel());
            assertTrue(ctx.isIdle());
            assertFalse(ctx.hasPendingMessages());
            assertNull(ctx.getSignal());
            assertNull(ctx.getContextUsage());
            assertFalse(ctx.getSystemPrompt().isBlank());
            assertNotNull(ctx.getSystemPromptOptions());
            assertNotNull(ctx.getSystemPromptOptions());
            assertTrue(ctx.waitForIdle().isDone());
            assertTrue(ctx.reload().isDone());
            assertEquals("one two", ctx.args());
            assertEquals(List.of("one", "two"), ctx.argv());
            assertNotNull(ctx.ui());
            ctx.abort();
        } finally {
            session.close();
        }
    }

    @Test
    void uiDialogsUseEventBrokerAndTimeoutFallbacks(@TempDir Path dir) throws Exception {
        AgentSession session = session(dir);
        try {
            ExtensionUIContext ui = new ExtensionUIContext(session);
            // No listeners: safe defaults immediately.
            assertNull(ui.select("Pick", List.of("A", "B")).get());
            assertFalse(ui.confirm("Sure?", "go").get());
            assertNull(ui.input("Name").get());
            assertNull(ui.editor("Body").get());
            ui.notify("nothing listening", "info");

            List<AgentSessionEvent> events = new ArrayList<>();
            session.subscribe(events::add);
            List<String> methods = new ArrayList<>();
            Runnable off = session.subscribe(event -> {
                if (event.type == AgentSessionEvent.Type.EXTENSION_UI_REQUEST && event.uiRequest != null) {
                    ExtensionUIContext.Request req = event.uiRequest;
                    methods.add(req.method);
                    switch (req.method) {
                        case "select" -> req.respond("B");
                        case "confirm" -> {
                            if (req.title == null || !req.title.equals("Slow?")) req.respond(true);
                        }
                        case "input" -> {
                            if (req.title == null || !req.title.equals("Cancel?")) req.respond("typed");
                        }
                        case "editor" -> req.respond("edited text");
                        case "custom" -> req.respond(Map.of("ok", true));
                        case "hanging" -> { }
                        default -> req.respond("ack");
                    }
                }
            });
            assertEquals("B", ui.select("Pick", List.of("A", "B")).get());
            assertTrue(ui.confirm("Sure?", "go").get());
            assertEquals("typed", ui.input("Name", "hint", null).get());
            assertEquals("edited text", ui.editor("Body", "pre").get());
            Map<?, ?> custom = (Map<?, ?>) ui.custom(new Object()).get();
            assertEquals(true, custom.get("ok"));
            // Timeout returns fallback when listener never responds.
            ExtensionUIContext.DialogOptions options = new ExtensionUIContext.DialogOptions().timeout(30);
            CompletableFuture<Boolean> timedOut = ui.confirm("Slow?", "wait", options);
            assertEquals(false, timedOut.get(2, TimeUnit.SECONDS));
            // Signal cancellation completes with fallback.
            CancellationToken token = CancellationToken.create();
            CompletableFuture<String> cancelled = ui.input("Cancel?", null,
                    new ExtensionUIContext.DialogOptions().signal(token));
            token.cancel();
            assertNull(cancelled.get(1, TimeUnit.SECONDS));
            assertTrue(methods.contains("select"));
            assertTrue(methods.contains("confirm"));
            assertTrue(methods.contains("input"));
            assertTrue(methods.contains("editor"));
            assertTrue(methods.contains("custom"));
            off.run();
            assertTrue(events.stream().anyMatch(e -> e.type == AgentSessionEvent.Type.EXTENSION_UI_REQUEST));
        } finally {
            session.close();
        }
    }

    @Test
    void uiStateSettersThemesAndTerminalInput(@TempDir Path dir) {
        AgentSession session = session(dir);
        try {
            List<AgentSessionEvent> events = new ArrayList<>();
            session.subscribe(events::add);
            ExtensionUIContext ui = new ExtensionUIContext(session);
            ui.notify("alarm", "warning");
            assertTrue(events.stream().anyMatch(e -> e.type == AgentSessionEvent.Type.NOTIFICATION
                    && "alarm".equals(e.message) && "warning".equals(e.level)));
            assertTrue(events.stream().anyMatch(e -> e.type == AgentSessionEvent.Type.EXTENSION_UI_REQUEST
                    && "notify".equals(e.uiRequest.method)));

            ui.setStatus("k", "v");
            assertEquals("v", ui.getStatuses().get("k"));
            ui.setStatus("k", null);
            assertNull(ui.getStatuses().get("k"));
            ui.setWorkingMessage("working");
            assertEquals("working", ui.getWorkingMessage());
            ui.setWorkingVisible(true);
            assertEquals(true, ui.getWorkingVisible());
            ExtensionUIContext.WorkingIndicatorOptions indicator = new ExtensionUIContext.WorkingIndicatorOptions();
            indicator.frames = List.of("●");
            indicator.intervalMs = 100;
            ui.setWorkingIndicator(indicator);
            assertEquals(List.of("●"), ui.getWorkingIndicator().frames);
            ui.setHiddenThinkingLabel("...");
            assertEquals("...", ui.getHiddenThinkingLabel());
            ui.setWidget("w", List.of("a", "b"));
            assertEquals(List.of("a", "b"), ui.getWidgets().get("w"));
            ui.setWidget("w", null);
            assertTrue(ui.getWidgets().isEmpty());
            ui.setTitle("Title");
            assertEquals("Title", ui.getTitle());
            ui.setFooter(new Object());
            assertNotNull(ui.getFooter());
            ui.setHeader(new Object());
            assertNotNull(ui.getHeader());
            ui.setEditorText("abc");
            assertEquals("abc", ui.getEditorText());
            ui.pasteToEditor("def");
            assertEquals("abcdef", ui.getEditorText());
            ui.addAutocompleteProvider(new Object());
            assertEquals(1, ui.getAutocompleteProviders().size());
            ui.setEditorComponent(new Object());
            assertNotNull(ui.getEditorComponent());
            ui.setToolsExpanded(true);
            assertTrue(ui.getToolsExpanded());

            assertFalse(ui.getAllThemes().isEmpty());
            assertNotNull(ui.getTheme("dark"));
            assertNull(ui.getTheme("missing"));
            assertTrue(ui.setTheme("light").success());
            assertEquals("light", ui.getTheme());
            assertFalse(ui.setTheme("nope").success());
            assertNotNull(ui.setTheme("nope").error());

            AtomicReference<String> typed = new AtomicReference<>();
            Runnable offInput = ui.onTerminalInput(typed::set);
            assertTrue(ui.handleTerminalInput("x"));
            assertEquals("x", typed.get());
            offInput.run();
            assertFalse(ui.handleTerminalInput("y"));
            assertEquals("x", typed.get());
        } finally {
            session.close();
        }
    }
}
