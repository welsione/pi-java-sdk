package welsione.pi.sdk.core;

import com.fasterxml.jackson.databind.JsonNode;
import welsione.pi.sdk.agent.AgentTool;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.Models;
import welsione.pi.sdk.ai.ThinkingLevel;
import welsione.pi.sdk.ai.Usage;
import welsione.pi.sdk.mcp.McpConfig;
import welsione.pi.sdk.mcp.McpManager;
import welsione.pi.sdk.util.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Function;

/** Java counterpart of pi's {@code ExtensionAPI}: events, tools, commands, flags, shortcuts, MCP, messaging. */
public final class ExtensionAPI {

    private final AgentSession session;
    /** Shared event bus for extension communication. */
    public final EventBus events = EventBus.create();
    private final Map<String, List<Consumer<ExtensionEvent>>> handlers = new LinkedHashMap<>();
    private final Map<String, List<java.util.function.BiConsumer<ExtensionEvent, ExtensionContext>>> contextHandlers = new LinkedHashMap<>();
    private final List<AgentTool> tools = new ArrayList<>();
    private final Map<String, Consumer<ExtensionCommandContext>> commands = new LinkedHashMap<>();
    private final Map<String, CommandDescriptor> commandDescriptors = new LinkedHashMap<>();
    private final List<ShortcutDescriptor> shortcuts = new ArrayList<>();
    private final Map<String, FlagDescriptor> flags = new LinkedHashMap<>();
    private final Map<String, Object> flagValues = new LinkedHashMap<>();
    private final Map<String, Object> messageRenderers = new LinkedHashMap<>();
    private final Map<String, Object> entryRenderers = new LinkedHashMap<>();
    private final List<Object> toolRenderers = new ArrayList<>();
    private final List<MarkdownTransformerRegistration> markdownTransformers = new ArrayList<>();
    private final Map<String, McpConfig.ServerConfig> mcpServerConfigs = new LinkedHashMap<>();
    private final Map<String, McpManager> mcpManagers = new LinkedHashMap<>();
    private final Map<String, PendingNamespace> pendingNamespaces = new LinkedHashMap<>();
    private final Map<String, Object> virtualModels = new LinkedHashMap<>();
    private boolean disposed;

    public record CommandDescriptor(String name, String description, Consumer<ExtensionCommandContext> handler,
                                    Function<String, List<String>> getArgumentCompletions) {
    }

    public record ShortcutDescriptor(String shortcut, String description, Consumer<ExtensionCommandContext> handler) {
    }

    public record FlagDescriptor(String name, String type, String description, Object defaultValue) {
    }

    public record MarkdownTransformerRegistration(Object transformer, List<String> messageTypes) {
    }

    public record PendingNamespace(String namespace, CompletableFuture<?> ready) {
    }

    ExtensionAPI(AgentSession session) {
        this.session = session;
    }

    /** Subscribe to an event; returns an unsubscribe callback (pi's {@code on}). */
    public Runnable on(String eventType, Consumer<ExtensionEvent> handler) {
        List<Consumer<ExtensionEvent>> list = handlers.computeIfAbsent(eventType, k -> new ArrayList<>());
        list.add(handler);
        return () -> {
            List<Consumer<ExtensionEvent>> current = handlers.get(eventType);
            if (current != null) current.remove(handler);
        };
    }

    /** Subscribe with the pi-style {@code (event, ctx)} handler signature. */
    public Runnable on(String eventType,
                       java.util.function.BiConsumer<ExtensionEvent, ExtensionContext> handler) {
        List<java.util.function.BiConsumer<ExtensionEvent, ExtensionContext>> list =
                contextHandlers.computeIfAbsent(eventType, k -> new ArrayList<>());
        list.add(handler);
        return () -> {
            List<java.util.function.BiConsumer<ExtensionEvent, ExtensionContext>> current = contextHandlers.get(eventType);
            if (current != null) current.remove(handler);
        };
    }

    public ExtensionAPI registerTool(AgentTool tool) {
        if (tool != null) tools.add(tool);
        return this;
    }

    public ExtensionAPI unregisterTool(String name) {
        tools.removeIf(t -> t.name() != null && t.name().equals(name));
        return this;
    }

    public ExtensionAPI registerCommand(String name, Consumer<ExtensionCommandContext> handler) {
        return registerCommand(name, null, handler);
    }

    public ExtensionAPI registerCommand(String name, String description, Consumer<ExtensionCommandContext> handler) {
        return registerCommand(name, description, handler, null);
    }

    public ExtensionAPI registerCommand(String name, String description, Consumer<ExtensionCommandContext> handler,
                                        Function<String, List<String>> getArgumentCompletions) {
        if (name != null && handler != null) {
            commands.put(name, handler);
            commandDescriptors.put(name, new CommandDescriptor(name, description, handler, getArgumentCompletions));
        }
        return this;
    }

    public ExtensionAPI registerShortcut(String shortcut, String description,
                                         Consumer<ExtensionCommandContext> handler) {
        if (shortcut != null && handler != null) shortcuts.add(new ShortcutDescriptor(shortcut, description, handler));
        return this;
    }

    public ExtensionAPI registerFlag(String name, String type, String description, Object defaultValue) {
        if (name == null) return this;
        FlagDescriptor descriptor = new FlagDescriptor(name, type == null ? "boolean" : type, description, defaultValue);
        flags.put(name, descriptor);
        if (defaultValue != null) flagValues.putIfAbsent(name, defaultValue);
        return this;
    }

    public ExtensionAPI registerFlag(String name, boolean defaultValue, String description) {
        return registerFlag(name, "boolean", description, defaultValue);
    }

    public ExtensionAPI registerFlag(String name, String defaultValue, String description) {
        return registerFlag(name, "string", description, defaultValue);
    }

    public Object getFlag(String name) {
        if (flagValues.containsKey(name)) return flagValues.get(name);
        FlagDescriptor descriptor = flags.get(name);
        return descriptor == null ? null : descriptor.defaultValue();
    }

    public void setFlagValue(String name, Object value) {
        flagValues.put(name, value);
    }

    public Map<String, Object> getFlagValues() {
        return new LinkedHashMap<>(flagValues);
    }

    public Map<String, FlagDescriptor> getFlagDescriptors() {
        return new LinkedHashMap<>(flags);
    }

    public ExtensionAPI registerMessageRenderer(String customType, Object renderer) {
        if (customType != null) messageRenderers.put(customType, renderer);
        return this;
    }

    public ExtensionAPI registerEntryRenderer(String customType, Object renderer) {
        if (customType != null) entryRenderers.put(customType, renderer);
        return this;
    }

    public ExtensionAPI registerToolRenderer(Object resolver) {
        if (resolver != null) toolRenderers.add(resolver);
        return this;
    }

    public ExtensionAPI registerMarkdownTransformer(Object transformer) {
        return registerMarkdownTransformer(transformer, List.of("user", "assistant", "assistant-thinking"));
    }

    public ExtensionAPI registerMarkdownTransformer(Object transformer, List<String> messageTypes) {
        if (transformer != null) {
            markdownTransformers.add(new MarkdownTransformerRegistration(transformer,
                    messageTypes == null ? List.of("user", "assistant", "assistant-thinking") : List.copyOf(messageTypes)));
        }
        return this;
    }

    public Object getMessageRenderer(String customType) { return messageRenderers.get(customType); }
    public Object getEntryRenderer(String customType) { return entryRenderers.get(customType); }
    public List<Object> getToolRenderers() { return List.copyOf(toolRenderers); }
    public List<MarkdownTransformerRegistration> getMarkdownTransformers() { return List.copyOf(markdownTransformers); }
    public List<ShortcutDescriptor> getShortcuts() { return List.copyOf(shortcuts); }
    public List<AgentTool> getTools() { return List.copyOf(tools); }
    public Map<String, Consumer<ExtensionCommandContext>> getCommands() { return Map.copyOf(commands); }
    public List<CommandDescriptor> getCommandInfos() { return List.copyOf(commandDescriptors.values()); }
    public CommandDescriptor getCommandInfo(String name) { return commandDescriptors.get(name); }

    public boolean hasHandler(String eventType) {
        List<Consumer<ExtensionEvent>> list = handlers.get(eventType);
        if (list != null && !list.isEmpty()) return true;
        List<java.util.function.BiConsumer<ExtensionEvent, ExtensionContext>> ctxList = contextHandlers.get(eventType);
        if (ctxList != null && !ctxList.isEmpty()) return true;
        List<Consumer<ExtensionEvent>> wildcard = handlers.get("*");
        if (wildcard != null && !wildcard.isEmpty()) return true;
        List<java.util.function.BiConsumer<ExtensionEvent, ExtensionContext>> ctxWildcard = contextHandlers.get("*");
        return ctxWildcard != null && !ctxWildcard.isEmpty();
    }

    public void dispatch(ExtensionEvent event) {
        ExtensionContext context = session != null ? new ExtensionContext(session) : null;
        List<Consumer<ExtensionEvent>> list = handlers.get(event.type);
        if (list != null) {
            for (Consumer<ExtensionEvent> handler : new ArrayList<>(list)) handler.accept(event);
        }
        List<java.util.function.BiConsumer<ExtensionEvent, ExtensionContext>> ctxList = contextHandlers.get(event.type);
        if (ctxList != null) {
            for (var handler : new ArrayList<>(ctxList)) handler.accept(event, context);
        }
        List<Consumer<ExtensionEvent>> wildcard = handlers.get("*");
        if (wildcard != null) {
            for (Consumer<ExtensionEvent> handler : new ArrayList<>(wildcard)) handler.accept(event);
        }
        List<java.util.function.BiConsumer<ExtensionEvent, ExtensionContext>> ctxWildcard = contextHandlers.get("*");
        if (ctxWildcard != null) {
            for (var handler : new ArrayList<>(ctxWildcard)) handler.accept(event, context);
        }
    }

    public AgentSession getSession() { return session; }

    // ---- messaging / session state ----

    public void sendCustomMessage(String customType, Object content, boolean display, Object details,
                                  SendMessageOptions options) {
        if (session != null) session.sendCustomMessage(customType, content, display,
                details instanceof JsonNode node ? node : Json.valueToNode(details), options);
    }

    public void sendMessage(String customType, Object content, boolean display, Object details,
                            SendMessageOptions options) {
        sendCustomMessage(customType, content, display, details, options);
    }

    public void sendUserMessage(Object content, SendMessageOptions options) {
        if (session != null) session.sendUserMessage(content, options);
    }

    public void appendEntry(String customType, Object data) {
        if (session != null) session.getSessionManager().appendCustomEntry(customType,
                data instanceof JsonNode node ? node : Json.valueToNode(data));
    }

    public void appendUsage(String kind, String provider, String model, Usage usage, String note) {
        if (session != null) session.getSessionManager().appendUsage(kind, provider, model, usage, note);
    }

    public void setSessionName(String name) {
        if (session != null) session.setSessionName(name);
    }

    public String getSessionName() {
        return session == null ? null : session.getSessionName();
    }

    public void setLabel(String entryId, String label) {
        if (session != null) session.getSessionManager().appendLabelChange(entryId, label);
    }

    public CompletableFuture<ExecResult> exec(String command, List<String> args, ExecOptions options) {
        String cwd = options != null && options.cwd != null ? options.cwd
                : session == null || session.getCwd() == null ? null : session.getCwd().toString();
        return ExecUtils.execCommand(command, args, cwd, options);
    }

    public CompletableFuture<ExecResult> exec(String command, List<String> args) {
        return exec(command, args, new ExecOptions());
    }

    public List<String> getActiveTools() {
        return session == null ? List.of() : session.getActiveToolNames();
    }

    public List<ToolInfo> getAllTools() {
        return session == null ? List.of() : session.getAllTools();
    }

    public Map<String, Object> getSettings() {
        return session == null ? Map.of() : session.getSettings().getSettings();
    }

    public void setActiveTools(List<String> toolNames) {
        if (session != null) session.setActiveToolsByName(toolNames);
    }

    public CompletableFuture<Boolean> setModel(Model model) {
        if (model == null || session == null) return CompletableFuture.completedFuture(false);
        boolean authenticated = session.getModelRuntime().hasConfiguredAuth(model.provider);
        if (!authenticated) return CompletableFuture.completedFuture(false);
        session.setModel(model);
        return CompletableFuture.completedFuture(true);
    }

    public ThinkingLevel getThinkingLevel() {
        return session == null ? ThinkingLevel.OFF : session.getThinkingLevel();
    }

    public void setThinkingLevel(ThinkingLevel level) {
        if (session != null) session.setThinkingLevel(level);
    }

    // ---- providers ----

    public void registerProvider(String name, Models.ProviderConfig config, List<Model> models) {
        Models.registerProvider(name, config, models == null ? List.of() : models);
    }

    public void registerProvider(String name, Models.ProviderConfig config) {
        registerProvider(name, config, List.of());
    }

    /** Register a provider using pi's extension ProviderConfig shape (custom stream/images/classifiers). */
    public void registerProvider(String name, ProviderConfig config) {
        if (name == null || config == null) throw new IllegalArgumentException("Provider name and config are required");
        Models.ProviderConfig modelsConfig = new Models.ProviderConfig();
        modelsConfig.name = config.name != null ? config.name : name;
        modelsConfig.api = config.api;
        modelsConfig.baseUrl = config.baseUrl;
        modelsConfig.apiKey = config.apiKey;
        modelsConfig.headers = config.headers;
        modelsConfig.streamFn = config.streamSimple;
        modelsConfig.images = config.images;
        modelsConfig.classifiers = config.classifiers;
        if (config.oauth instanceof ProviderOAuth oauth) {
            modelsConfig.oauth = oauth;
        } else if (config.oauth instanceof Map<?, ?> oauthMap) {
            modelsConfig.oauth = new LinkedHashMap<>(oauthMap);
            modelsConfig.compat = new LinkedHashMap<>();
            modelsConfig.compat.put("oauth", new LinkedHashMap<>(oauthMap));
        }
        Models.ProviderConfig existing = Models.providerConfig(name);
        if (existing != null) {
            if (modelsConfig.api == null) modelsConfig.api = existing.api;
            if (modelsConfig.baseUrl == null) modelsConfig.baseUrl = existing.baseUrl;
            if (modelsConfig.apiKey == null) modelsConfig.apiKey = existing.apiKey;
            if (modelsConfig.headers == null) modelsConfig.headers = existing.headers;
            if (modelsConfig.streamFn == null) modelsConfig.streamFn = existing.streamFn;
            if (modelsConfig.images == null) modelsConfig.images = existing.images;
            if (modelsConfig.classifiers == null) modelsConfig.classifiers = existing.classifiers;
            if (modelsConfig.deferredOps == null) modelsConfig.deferredOps = existing.deferredOps;
            if (modelsConfig.oauth == null) modelsConfig.oauth = existing.oauth;
        }
        if (config.models != null) {
            for (Model model : config.models) if (model.provider == null) model.provider = name;
            Models.registerProvider(name, modelsConfig, config.models);
        } else {
            Models.registerProvider(name, modelsConfig, List.of());
        }
    }

    /** Register a native custom provider with the session's model runtime. */
    public void registerProvider(welsione.pi.sdk.ai.Provider provider) {
        if (provider == null) return;
        if (session != null) session.getModelRuntime().registerNativeProvider(provider);
        else Models.registerProvider(provider.id(), new Models.ProviderConfig(), provider.getAllModels());
    }

    public void unregisterProvider(String name) {
        Models.unregisterProvider(name);
        if (session != null) session.getModelRuntime().unregisterNativeProvider(name);
    }

    // ---- MCP servers ----

    public void registerMcpServer(String name, McpConfig.ServerConfig config) {
        if (name == null || config == null) throw new IllegalArgumentException("MCP server name and config are required");
        if (config.name == null) config.name = name;
        if (mcpServerConfigs.containsKey(name) || mcpManagers.containsKey(name)) {
            throw new IllegalStateException("MCP server already registered: " + name);
        }
        mcpServerConfigs.put(name, config);
    }

    public void unregisterMcpServer(String name) {
        mcpServerConfigs.remove(name);
        McpManager manager = mcpManagers.remove(name);
        if (manager != null) manager.close();
        tools.removeIf(t -> t.name() != null && t.name().startsWith("mcp__" + name + "__"));
    }

    public List<RegisteredMcpServer> getMcpServers() {
        List<RegisteredMcpServer> result = new ArrayList<>();
        for (Map.Entry<String, McpConfig.ServerConfig> entry : mcpServerConfigs.entrySet()) {
            result.add(new RegisteredMcpServer(entry.getKey(), entry.getValue(),
                    mcpManagers.containsKey(entry.getKey())));
        }
        return result;
    }

    public record RegisteredMcpServer(String name, McpConfig.ServerConfig config, boolean connected) {
    }

    /** Connect queued MCP servers and register their tools (called when the session binds extensions). */
    public void flushPending() {
        if (disposed) return;
        for (Map.Entry<String, McpConfig.ServerConfig> entry : new ArrayList<>(mcpServerConfigs.entrySet())) {
            if (mcpManagers.containsKey(entry.getKey())) continue;
            try {
                McpManager manager = McpManager.connect(List.of(entry.getValue()));
                mcpManagers.put(entry.getKey(), manager);
                for (AgentTool tool : manager.tools()) {
                    if (tools.stream().noneMatch(t -> t.name().equals(tool.name()))) tools.add(tool);
                }
            } catch (RuntimeException ignored) {
                // Failed servers are omitted; the extension can inspect via its own events.
            }
        }
    }

    // ---- pending namespaces / virtual models ----

    public void registerPendingNamespace(String namespace, CompletableFuture<?> ready) {
        if (namespace == null) return;
        PendingNamespace pending = new PendingNamespace(namespace, ready);
        pendingNamespaces.put(namespace, pending);
        if (ready != null) {
            ready.whenComplete((v, error) -> pendingNamespaces.remove(namespace, pending));
        }
    }

    public void registerPendingNamespace(String namespace) {
        registerPendingNamespace(namespace, null);
    }

    public List<PendingNamespace> getPendingNamespaces() {
        return new ArrayList<>(pendingNamespaces.values());
    }

    public void registerVirtualModel(String provider, String id, Object definition) {
        if (provider != null && id != null) virtualModels.put(provider + "/" + id, definition);
    }

    public void unregisterVirtualModel(String provider, String id) {
        if (provider != null && id != null) virtualModels.remove(provider + "/" + id);
    }

    public Map<String, Object> getVirtualModels() {
        return new LinkedHashMap<>(virtualModels);
    }

    /** Mark this extension API disposed/stale and release MCP connections. */
    public void dispose() {
        disposed = true;
        for (McpManager manager : mcpManagers.values()) {
            try { manager.close(); } catch (RuntimeException ignored) {}
        }
        mcpManagers.clear();
        events.clear();
    }
}
