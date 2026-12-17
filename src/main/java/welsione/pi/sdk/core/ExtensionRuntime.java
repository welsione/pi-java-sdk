package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.Models;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Shared extension runtime/state, ported from pi's {@code createExtensionRuntime()}.
 * Action methods throw until bound to a session runner; registration methods queue until bind.
 */
public final class ExtensionRuntime {
    public static final class PendingProviderRegistration {
        public String name;
        public Models.ProviderConfig config;
        public String extensionPath;
    }

    public final Map<String, Object> flagValues = new ConcurrentHashMap<>();
    public final List<PendingProviderRegistration> pendingProviderRegistrations = new ArrayList<>();
    public final Map<String, ExtensionAPI> pendingNamespaces = new LinkedHashMap<>();
    private final Set<Runnable> eventBusUnsubscribers = ConcurrentHashMap.newKeySet();
    private volatile String staleMessage;
    private volatile AgentSession boundSession;

    private static RuntimeException notInitialized() {
        return new IllegalStateException(
                "Extension runtime not initialized. Action methods cannot be called during extension loading.");
    }

    public static ExtensionRuntime create() {
        return new ExtensionRuntime();
    }

    /** Alias matching pi's exported {@code createExtensionRuntime}. */
    public static ExtensionRuntime createExtensionRuntime() {
        return new ExtensionRuntime();
    }

    public void assertActive() {
        if (staleMessage != null) throw new IllegalStateException(staleMessage);
    }

    public void invalidate() {
        invalidate(null);
    }

    public void invalidate(String message) {
        if (staleMessage != null) return;
        staleMessage = message != null ? message :
                "This extension ctx is stale after session replacement or reload. Do not use a captured pi or command ctx after ctx.newSession(), ctx.fork(), ctx.switchSession(), or ctx.reload().";
        for (Runnable unsubscribe : new ArrayList<>(eventBusUnsubscribers)) {
            try {
                unsubscribe.run();
            } catch (RuntimeException ignored) {
            }
        }
        eventBusUnsubscribers.clear();
    }

    public Runnable trackEventBusSubscription(Runnable unsubscribe) {
        final boolean[] active = {true};
        Runnable tracked = () -> {
            if (!active[0]) return;
            active[0] = false;
            eventBusUnsubscribers.remove(unsubscribe);
            unsubscribe.run();
        };
        eventBusUnsubscribers.add(tracked);
        return tracked;
    }

    /** Bind to an actual session, making action methods live. */
    public void bind(AgentSession session) {
        assertActive();
        this.boundSession = session;
    }

    private AgentSession requireSession() {
        assertActive();
        if (boundSession == null) throw notInitialized();
        return boundSession;
    }

    public void sendMessage(Object message) {
        requireSession().sendCustomMessage("extension", message, true, null, null);
    }

    public void sendUserMessage(Object content, SendMessageOptions options) {
        requireSession().sendUserMessage(content, options);
    }

    public void appendEntry(String customType, Object data) {
        requireSession().getSessionManager().appendCustomEntry(customType,
                data instanceof com.fasterxml.jackson.databind.JsonNode node ? node
                        : welsione.pi.sdk.util.Json.valueToNode(data));
    }

    public void appendUsage(String kind, String provider, String model, welsione.pi.sdk.ai.Usage usage, String note) {
        requireSession().getSessionManager().appendUsage(kind, provider, model, usage, note);
    }

    public void setSessionName(String name) {
        requireSession().setSessionName(name);
    }

    public String getSessionName() {
        return requireSession().getSessionName();
    }

    public void setLabel(String entryId, String label) {
        requireSession().getSessionManager().appendLabelChange(entryId, label);
    }

    public List<String> getActiveTools() {
        return requireSession().getActiveToolNames();
    }

    public List<ToolInfo> getAllTools() {
        return requireSession().getAllTools();
    }

    public Map<String, Object> getSettings() {
        return requireSession().getSettings().getSettings();
    }

    public void setActiveTools(List<String> toolNames) {
        requireSession().setActiveToolsByName(toolNames);
    }

    public void refreshTools() {
        // Post-bind refresh hook; Java agent tool list is rebuilt by session.setTools when needed.
    }

    public List<String> getCommands() {
        return List.of();
    }

    public void setModel(Model model) {
        requireSession().setModel(model);
    }

    public welsione.pi.sdk.ai.ThinkingLevel getThinkingLevel() {
        return requireSession().getThinkingLevel();
    }

    public void setThinkingLevel(welsione.pi.sdk.ai.ThinkingLevel level) {
        requireSession().setThinkingLevel(level);
    }

    public void registerProvider(String name, Models.ProviderConfig config, String extensionPath) {
        assertActive();
        PendingProviderRegistration registration = new PendingProviderRegistration();
        registration.name = name;
        registration.config = config;
        registration.extensionPath = extensionPath;
        pendingProviderRegistrations.add(registration);
        if (boundSession != null) {
            Models.registerProvider(name, config, List.of());
        }
    }

    public void unregisterProvider(String name) {
        pendingProviderRegistrations.removeIf(r -> name.equals(r.name));
        Models.unregisterProvider(name);
    }

    public void reportError(Throwable error) {
        // Before runner bind errors are dropped, matching pi's extension runtime.
    }
}
