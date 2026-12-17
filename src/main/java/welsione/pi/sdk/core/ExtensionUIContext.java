package welsione.pi.sdk.core;

import welsione.pi.sdk.util.CancellationToken;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** UI interaction surface exposed to extensions (headless event-brokered implementation). */
public final class ExtensionUIContext {
    public static final class DialogOptions {
        public CancellationToken signal;
        public Long timeout;
        public String blockedKind;

        public DialogOptions signal(CancellationToken value) { signal = value; return this; }
        public DialogOptions timeout(long value) { timeout = value; return this; }
        public DialogOptions blockedKind(String value) { blockedKind = value; return this; }
    }

    public static final class WorkingIndicatorOptions {
        public List<String> frames;
        public Integer intervalMs;
    }

    public static final class WidgetOptions {
        public String placement = "aboveEditor";
    }

    /** One extension UI request emitted as a session event; listeners respond via {@link #respond(Object)}. */
    public static final class Request {
        public final String id = "ui-" + UUID.randomUUID();
        public final String method;
        public final String title;
        public final String message;
        public final String placeholder;
        public final String prefill;
        public final List<String> options;
        public final String level;
        public final Long timeoutMs;
        public final String blockedKind;
        public final Map<String, Object> data = new LinkedHashMap<>();
        private final CompletableFuture<Object> response = new CompletableFuture<>();
        private final AtomicBoolean responded = new AtomicBoolean(false);

        Request(String method) {
            this.method = method;
            this.title = null;
            this.message = null;
            this.placeholder = null;
            this.prefill = null;
            this.options = null;
            this.level = null;
            this.timeoutMs = null;
            this.blockedKind = null;
        }

        Request(String method, String title, String message, String placeholder, String prefill,
                List<String> options, String level, Long timeoutMs, String blockedKind) {
            this.method = method;
            this.title = title;
            this.message = message;
            this.placeholder = placeholder;
            this.prefill = prefill;
            this.options = options == null ? null : List.copyOf(options);
            this.level = level;
            this.timeoutMs = timeoutMs;
            this.blockedKind = blockedKind;
        }

        public void respond(Object value) {
            if (responded.compareAndSet(false, true)) response.complete(value);
        }

        public void cancel() {
            if (responded.compareAndSet(false, true)) response.complete(null);
        }

        public CompletableFuture<Object> response() {
            return response;
        }
    }

    public record ThemeInfo(String name, String path) {
    }

    public record ThemeResult(boolean success, String error) {
    }

    private static final ScheduledExecutorService TIMEOUTS = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "pi-extension-ui-timeout");
        t.setDaemon(true);
        return t;
    });

    private final AgentSession session;
    private final Map<String, String> statuses = new LinkedHashMap<>();
    private final Map<String, Object> widgets = new LinkedHashMap<>();
    private final List<Consumer<String>> terminalInputHandlers = new ArrayList<>();
    private final List<Object> autocompleteProviders = new ArrayList<>();
    private String workingMessage;
    private Boolean workingVisible;
    private WorkingIndicatorOptions workingIndicator;
    private String hiddenThinkingLabel;
    private String editorText = "";
    private Object editorComponent;
    private String title;
    private Object footer;
    private Object header;
    private boolean toolsExpanded;
    private String currentTheme;

    ExtensionUIContext(AgentSession session) {
        this.session = session;
        this.currentTheme = session == null ? null : session.getSettings().getThemeSetting();
    }

    private <T> CompletableFuture<T> request(Request request, T fallback) {
        if (session == null || !session.hasEventListeners()) {
            return CompletableFuture.completedFuture(fallback);
        }
        session.emitExtensionUiRequest(request);
        CompletableFuture<Object> response = request.response();
        Long timeout = request.timeoutMs;
        if (timeout != null && timeout > 0) {
            AtomicBoolean done = new AtomicBoolean(false);
            response.whenComplete((v, e) -> done.set(true));
            TIMEOUTS.schedule(() -> {
                if (done.compareAndSet(false, true)) request.respond(fallback);
            }, timeout, TimeUnit.MILLISECONDS);
        }
        return response.thenApply(value -> value == null ? fallback : cast(value));
    }

    @SuppressWarnings("unchecked")
    private static <T> T cast(Object value) {
        return (T) value;
    }

    public CompletableFuture<String> select(String title, List<String> options, DialogOptions opts) {
        DialogOptions o = opts == null ? new DialogOptions() : opts;
        Request req = new Request("select", title, null, null, null, options, null, o.timeout, o.blockedKind);
        if (o.signal != null) o.signal.onCancel(req::cancel);
        return request(req, null);
    }

    public CompletableFuture<String> select(String title, List<String> options) {
        return select(title, options, null);
    }

    public CompletableFuture<Boolean> confirm(String title, String message, DialogOptions opts) {
        DialogOptions o = opts == null ? new DialogOptions() : opts;
        Request req = new Request("confirm", title, message, null, null, null, null, o.timeout, o.blockedKind);
        if (o.signal != null) o.signal.onCancel(req::cancel);
        return request(req, Boolean.FALSE);
    }

    public CompletableFuture<Boolean> confirm(String title, String message) {
        return confirm(title, message, null);
    }

    public CompletableFuture<String> input(String title, String placeholder, DialogOptions opts) {
        DialogOptions o = opts == null ? new DialogOptions() : opts;
        Request req = new Request("input", title, null, placeholder, null, null, null, o.timeout, o.blockedKind);
        if (o.signal != null) o.signal.onCancel(req::cancel);
        return request(req, null);
    }

    public CompletableFuture<String> input(String title) {
        return input(title, null, null);
    }

    public void notify(String message, String type) {
        String level = type == null ? "info" : type;
        if (session != null) {
            session.emitNotification(message, level);
            if (session.hasEventListeners()) {
                Request req = new Request("notify", null, message, null, null, null, level, null, null);
                session.emitExtensionUiRequest(req);
            }
        }
    }

    public void notify(String message) {
        notify(message, "info");
    }

    public Runnable onTerminalInput(Consumer<String> handler) {
        if (handler != null) terminalInputHandlers.add(handler);
        return () -> terminalInputHandlers.remove(handler);
    }

    /** Deliver raw terminal input to registered handlers; returns true if any handler consumed it. */
    public boolean handleTerminalInput(String data) {
        boolean handled = false;
        for (Consumer<String> handler : new ArrayList<>(terminalInputHandlers)) {
            handler.accept(data);
            handled = true;
        }
        return handled;
    }

    public void setStatus(String key, String text) {
        if (text == null) statuses.remove(key);
        else statuses.put(key, text);
        emitSimple("setStatus", key, text);
    }

    public Map<String, String> getStatuses() {
        return new LinkedHashMap<>(statuses);
    }

    public void setWorkingMessage(String message) {
        workingMessage = message;
        emitSimple("setWorkingMessage", null, message);
    }

    public String getWorkingMessage() { return workingMessage; }

    public void setWorkingVisible(boolean visible) {
        workingVisible = visible;
        emitSimple("setWorkingVisible", null, visible);
    }

    public Boolean getWorkingVisible() { return workingVisible; }

    public void setWorkingIndicator(WorkingIndicatorOptions options) {
        workingIndicator = options;
        emitSimple("setWorkingIndicator", null, options);
    }

    public WorkingIndicatorOptions getWorkingIndicator() { return workingIndicator; }

    public void setHiddenThinkingLabel(String label) {
        hiddenThinkingLabel = label;
        emitSimple("setHiddenThinkingLabel", null, label);
    }

    public String getHiddenThinkingLabel() { return hiddenThinkingLabel; }

    public void setWidget(String key, List<String> content, WidgetOptions options) {
        if (content == null) widgets.remove(key);
        else widgets.put(key, content);
        emitSimple("setWidget", key, content);
    }

    public void setWidget(String key, List<String> content) {
        setWidget(key, content, null);
    }

    public Map<String, Object> getWidgets() { return new LinkedHashMap<>(widgets); }

    public void setFooter(Object factory) {
        footer = factory;
        emitSimple("setFooter", null, factory);
    }

    public Object getFooter() { return footer; }

    public void setHeader(Object factory) {
        header = factory;
        emitSimple("setHeader", null, factory);
    }

    public Object getHeader() { return header; }

    public void setTitle(String value) {
        title = value;
        emitSimple("setTitle", null, value);
    }

    public String getTitle() { return title; }

    /** Headless custom component hook: emits a request and returns its result future. */
    public CompletableFuture<Object> custom(Object factory) {
        Request req = new Request("custom");
        req.data.put("factory", factory);
        return request(req, null);
    }

    public CompletableFuture<Object> custom(Object factory, Map<String, Object> options) {
        Request req = new Request("custom");
        req.data.put("factory", factory);
        if (options != null) req.data.putAll(options);
        return request(req, null);
    }

    public void pasteToEditor(String text) {
        setEditorText((editorText == null ? "" : editorText) + (text == null ? "" : text));
    }

    public void setEditorText(String text) {
        editorText = text == null ? "" : text;
        emitSimple("setEditorText", null, editorText);
    }

    public String getEditorText() { return editorText == null ? "" : editorText; }

    public CompletableFuture<String> editor(String title, String prefill) {
        Request req = new Request("editor", title, null, null, prefill, null, null, null, null);
        return request(req, null);
    }

    public CompletableFuture<String> editor(String title) {
        return editor(title, null);
    }

    public void addAutocompleteProvider(Object factory) {
        if (factory != null) autocompleteProviders.add(factory);
    }

    public List<Object> getAutocompleteProviders() { return List.copyOf(autocompleteProviders); }

    public void setEditorComponent(Object factory) {
        editorComponent = factory;
        emitSimple("setEditorComponent", null, factory);
    }

    public Object getEditorComponent() { return editorComponent; }

    public String getTheme() { return currentTheme; }

    public List<ThemeInfo> getAllThemes() {
        List<ThemeInfo> themes = new ArrayList<>();
        themes.add(new ThemeInfo("dark", null));
        themes.add(new ThemeInfo("light", null));
        PathHolder paths = new PathHolder(session);
        for (String path : paths.themePaths) themes.add(new ThemeInfo(path, path));
        return themes;
    }

    private static final class PathHolder {
        final List<String> themePaths;
        PathHolder(AgentSession session) {
            themePaths = session == null ? List.of() : session.getSettings().getThemePaths();
        }
    }

    public Object getTheme(String name) {
        return getAllThemes().stream().anyMatch(t -> t.name().equals(name)) ? name : null;
    }

    public ThemeResult setTheme(String theme) {
        if (theme == null || getAllThemes().stream().noneMatch(t -> t.name().equals(theme))) {
            return new ThemeResult(false, "Theme not found: " + theme);
        }
        currentTheme = theme;
        if (session != null) session.getSettings().setTheme(theme);
        emitSimple("setTheme", null, theme);
        return new ThemeResult(true, null);
    }

    public boolean getToolsExpanded() { return toolsExpanded; }

    public void setToolsExpanded(boolean expanded) {
        toolsExpanded = expanded;
        emitSimple("setToolsExpanded", null, expanded);
    }

    private void emitSimple(String method, String key, Object value) {
        if (session == null || !session.hasEventListeners()) return;
        Request req = new Request(method);
        req.data.put("key", key);
        req.data.put("value", value);
        session.emitExtensionUiRequest(req);
    }
}
