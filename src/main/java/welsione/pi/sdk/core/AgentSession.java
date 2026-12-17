package welsione.pi.sdk.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import welsione.pi.sdk.util.Json;
import welsione.pi.sdk.agent.Agent;
import welsione.pi.sdk.agent.AgentEvent;
import welsione.pi.sdk.agent.AgentTool;
import welsione.pi.sdk.agent.AgentToolResult;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.ThinkingLevel;
import welsione.pi.sdk.ai.StreamOptions;
import welsione.pi.sdk.ai.Transcript;
import welsione.pi.sdk.ai.Usage;
import welsione.pi.sdk.session.SessionEntry;
import welsione.pi.sdk.session.SessionManager;
import welsione.pi.sdk.tools.Tools;
import welsione.pi.sdk.util.CancellationToken;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The session façade, ported from pi's {@code AgentSession}: wraps an {@link Agent}, a
 * {@link SessionManager} (persistence), a {@link ModelRuntime}, and a {@link SettingsManager}.
 *
 * <p>It owns the system prompt lifecycle (sections replayed as system messages), persists
 * every message the agent produces, emits session events, and exposes steering, follow-ups,
 * model/thinking-level changes, and session stats.</p>
 */
public final class AgentSession implements AutoCloseable {

    /** Listener for session events. */
    @FunctionalInterface
    public interface Listener {
        void accept(AgentSessionEvent event);
    }

    /** Aggregate session statistics, mirroring pi's {@code SessionStats}. */
    public static final class SessionStats {
        public String sessionFile;
        public String sessionId;
        public int userMessages;
        public int assistantMessages;
        public int toolCalls;
        public int toolResults;
        public int totalMessages;
        public long tokensInput;
        public long tokensOutput;
        public long tokensCacheRead;
        public long tokensCacheWrite;
        public long tokensTotal;
        public double cost;
        public ContextUsage contextUsage;
    }

    private final SessionManager sessionManager;
    private final Path agentDir;
    private final List<PromptTemplates.PromptTemplate> promptTemplates = new ArrayList<>();
    private boolean expandPromptTemplates = true;
    private final List<Runnable> closeHooks = new ArrayList<>();
    private final Agent agent;
    private final ModelRuntime modelRuntime;
    private final SettingsManager settings;
    private final Path cwd;
    private final List<AgentTool> tools = new ArrayList<>();
    private final List<AgentTool> registeredTools = new ArrayList<>();
    private final List<ScopedModel> scopedModels = new ArrayList<>();
    private Object sessionStartEvent;
    private AgentSessionRuntime runtime;
    private ExtensionUIContext extensionUiContext;
    private String extensionMode;
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final ResourceLoader resourceLoader;
    private volatile boolean compacting;
    private boolean autoCompactionEnabled = true;
    private boolean autoRetryEnabled = true;
    private volatile boolean retrying;
    private volatile int retryAttempt;
    private volatile CancellationToken retryAbortToken;
    private final List<Message.CustomMessage> pendingNextTurnCustomMessages = new ArrayList<>();
    private final List<Message.CustomMessage> pendingCustomMessages = new ArrayList<>();
    private final List<Message.BashExecutionMessage> pendingBashMessages = new ArrayList<>();
    private final java.util.List<welsione.pi.sdk.util.CancellationToken> activeBashTokens = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final List<ExtensionAPI> extensionApis = new ArrayList<>();
    private ExtensionRunner extensionRunner;
    private boolean extensionsBound;
    private JsExtensionHost jsExtensionHost;
    private final AtomicBoolean disposed = new AtomicBoolean(false);
    private CacheWarmer cacheWarmer;

    /** Cached system prompt sections for change detection. */
    private Map<String, String> currentSections;
    private Runnable agentSubscription;

    AgentSession(Options options) {
        this.cwd = options.cwd;
        this.agentDir = options.agentDir != null ? options.agentDir : SettingsManager.agentDir();
        this.expandPromptTemplates = options.expandPromptTemplates;
        if (options.closeHooks != null) {
            closeHooks.addAll(options.closeHooks);
        }
        this.settings = options.settings != null ? options.settings
                : new SettingsManager(agentDir.resolve("settings.json"));
        if (options.resourceLoader != null) {
            this.resourceLoader = options.resourceLoader;
        } else {
            DefaultResourceLoader.Options loaderOptions = new DefaultResourceLoader.Options()
                    .cwd(cwd)
                    .agentDir(agentDir)
                    .settingsManager(settings)
                    .noSkills(options.skills != null)
                    .noPromptTemplates(options.promptTemplates != null
                            || (options.promptPaths != null && !options.promptPaths.isEmpty()));
            this.resourceLoader = new DefaultResourceLoader(loaderOptions);
        }
        if (options.promptTemplates != null) {
            promptTemplates.addAll(options.promptTemplates);
        } else if (options.promptPaths != null && !options.promptPaths.isEmpty()) {
            promptTemplates.addAll(PromptTemplates.load(cwd, agentDir, options.promptPaths, true));
        } else {
            promptTemplates.addAll(resourceLoader.getPrompts().prompts());
        }
        this.modelRuntime = options.modelRuntime != null ? options.modelRuntime
                : ModelRuntime.forModel(options.model != null ? options.model : settings.resolveDefaultModel())
                        .withAgentDir(agentDir);
        this.sessionManager = options.sessionManager != null ? options.sessionManager
                : SessionManager.create(cwd, agentDir);
        if (options.scopedModels != null) {
            scopedModels.addAll(options.scopedModels);
        }
        this.sessionStartEvent = options.sessionStartEvent;

        // Tools: explicit set wins; otherwise pi's default coding tools.
        if (options.tools != null) {
            tools.addAll(options.tools);
        } else {
            tools.addAll(Tools.createCodingTools(cwd));
        }
        registeredTools.addAll(tools);
        agent = new Agent(options.model != null ? options.model : modelRuntime.currentModel());
        agent.setTools(tools);
        agent.setThinkingLevel(options.thinkingLevel != null ? options.thinkingLevel : ThinkingLevel.MEDIUM);
        agent.streamFn = this::streamSessionModel;

        // Restore transcript from an existing session file, or start fresh.
        SessionManager.Projection projection = sessionManager.buildSessionContext();
        List<Message> restored = new ArrayList<>();
        if (projection != null && projection.messages() != null) {
            restored.addAll(projection.messages());
        }
        if (restored.stream().noneMatch(m -> m instanceof Message.SystemMessage)) {
            SystemPromptBuilder.Options promptOptions = sectionsOptions();
            currentSections = SystemPromptBuilder.buildSections(promptOptions);
            String promptText = welsione.pi.sdk.ai.Transcript.getSystemMessageText(SystemPromptBuilder.buildState(promptOptions));
            List<welsione.pi.sdk.ai.Tool> toolDeclarations = tools.stream().map(AgentTool::toTool).toList();
            Message.SystemMessage systemMessage = Transcript.createInitialSystemMessage(promptText, toolDeclarations);
            systemMessage.sections = currentSections;
            restored.add(0, systemMessage);
        } else {
            Message.SystemMessage existing = Transcript.getCurrentSystemMessage(restored);
            if (existing != null && existing.sections != null) {
                currentSections = existing.sections;
            }
        }
        agent.setMessages(restored);

        // Normalize tool-result images (e.g. from the read tool) like pi's agent-session.
        agent.afterToolCall = toolContext -> {
            var result = toolContext.result();
            if (result == null || result.content == null) {
                return null;
            }
            List<Content> normalized = new ArrayList<>();
            boolean changed = false;
            java.util.Map<String, Object> resizeOptions = ImageProcessor.resizeOptionsFor(modelRuntime.currentModel());
            for (Content block : result.content) {
                if (block instanceof Content.ImageContent image) {
                    ImageProcessor.Result processed = ImageProcessor.process(image.data, image.mimeType, resizeOptions);
                    changed = true;
                    if (processed.ok) {
                        normalized.add(new Content.ImageContent(processed.data, processed.mimeType));
                        for (String hint : processed.hints) {
                            normalized.add(new Content.TextContent(hint));
                        }
                    } else {
                        normalized.add(new Content.TextContent(processed.message));
                    }
                } else {
                    normalized.add(block);
                }
            }
            if (!changed) {
                return null;
            }
            welsione.pi.sdk.agent.Hooks.AfterToolCallResult override = new welsione.pi.sdk.agent.Hooks.AfterToolCallResult();
            override.content(normalized);
            return override;
        };

        // Convert custom/bash messages to LLM messages before provider requests.
        agent.transformContext = this::transformContextWithExtensions;

        // Persistence bridge: every message_end is appended to the session store.
        agentSubscription = agent.subscribe((event, signal) -> handleAgentEvent(event));

        this.cacheWarmer = new CacheWarmer(modelRuntime, sessionManager, settings::getCacheWarmingMode,
                this::decideCacheWarming);
        this.cacheWarmer.onWarmed = entry -> emit(AgentSessionEvent.entryAppended(entry));
    }

    private StreamOptions.Builder copyOptions(StreamOptions base, Integer maxTokensOverride) {
        StreamOptions.Builder builder = StreamOptions.builder();
        builder.apiKey(base.apiKey).temperature(base.temperature)
                .maxTokens(maxTokensOverride != null ? maxTokensOverride : base.maxTokens)
                .reasoning(base.reasoning).toolChoice(base.toolChoice).sessionId(base.sessionId)
                .signal(base.signal).timeoutMs(base.timeoutMs).maxRetries(base.maxRetries)
                .cacheRetention(base.cacheRetention).transport(base.transport)
                .transformHeaders(base.transformHeaders).onPayload(base.onPayload)
                .onResponse(base.onResponse).onProviderStreamEvent(base.onProviderStreamEvent);
        builder.deferred = base.deferred;
        if (base.websocketConnectTimeoutMs != null) builder.websocketConnectTimeoutMs(base.websocketConnectTimeoutMs);
        if (base.headers != null) builder.headers(base.headers);
        if (base.env != null) builder.env = new LinkedHashMap<>(base.env);
        if (base.thinkingBudgets != null) builder.thinkingBudgets = new LinkedHashMap<>(base.thinkingBudgets);
        return builder;
    }

    private StreamOptions withProviderHooks(StreamOptions options) {
        StreamOptions.Builder builder = copyOptions(options, null);
        SettingsManager.ProviderRetrySettings retrySettings = settings.getProviderRetrySettings();
        if (options.timeoutMs == null) {
            long httpIdle = settings.getHttpIdleTimeoutMs();
            builder.timeoutMs(retrySettings.timeoutMs() != null ? retrySettings.timeoutMs()
                    : (httpIdle == 0 ? Integer.MAX_VALUE : httpIdle));
        }
        if (options.maxRetries == null && retrySettings.maxRetries() != null) {
            builder.maxRetries(retrySettings.maxRetries());
        }
        if (options.websocketConnectTimeoutMs == null) {
            Long ws = settings.getWebSocketConnectTimeoutMs();
            if (ws != null) builder.websocketConnectTimeoutMs(ws);
        }
        if (extensionRunner == null) return builder.build();
        java.util.function.UnaryOperator<Map<String, String>> existingHeaders = options.transformHeaders;
        builder.transformHeaders(headers -> {
            Map<String, String> current = existingHeaders != null ? existingHeaders.apply(headers)
                    : new LinkedHashMap<>(headers);
            ExtensionEvent event = new ExtensionEvent("before_provider_headers")
                    .put("headers", new LinkedHashMap<>(current));
            extensionRunner.emit(event);
            Object result = event.result;
            Map<String, String> transformed = new LinkedHashMap<>();
            if (result instanceof Map<?, ?> map) {
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null) {
                        transformed.put(String.valueOf(entry.getKey()), String.valueOf(entry.getValue()));
                    }
                }
                return transformed;
            }
            if (event.get("headers") instanceof Map<?, ?> map) {
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null) {
                        transformed.put(String.valueOf(entry.getKey()), String.valueOf(entry.getValue()));
                    }
                }
                return transformed;
            }
            return current;
        });
        java.util.function.BiFunction<Object, Model, Object> existingPayload = options.onPayload;
        builder.onPayload((payload, model) -> {
            Object current = existingPayload != null ? existingPayload.apply(payload, model) : payload;
            if (current == null) current = payload;
            ExtensionEvent event = new ExtensionEvent("before_provider_request")
                    .put("payload", current).put("model", model);
            extensionRunner.emit(event);
            Object result = event.result;
            return result != null ? result : current;
        });
        java.util.function.BiConsumer<welsione.pi.sdk.ai.ProviderResponse, Model> existingResponse = options.onResponse;
        builder.onResponse((response, model) -> {
            if (existingResponse != null) existingResponse.accept(response, model);
            extensionRunner.emit(new ExtensionEvent("after_provider_response")
                    .put("status", response.status).put("headers", response.headers).put("model", model));
        });
        java.util.function.BiConsumer<Object, Model> existingStreamEvent = options.onProviderStreamEvent;
        builder.onProviderStreamEvent((data, model) -> {
            if (existingStreamEvent != null) existingStreamEvent.accept(data, model);
            extensionRunner.emit(new ExtensionEvent("provider_stream_event")
                    .put("data", data).put("provider", model.provider).put("api", model.api)
                    .put("model", model.id));
        });
        return builder.build();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> extensionResult(ExtensionEvent event) {
        if (event == null || event.result == null) return null;
        if (event.result instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) out.put(String.valueOf(entry.getKey()), entry.getValue());
            return out;
        }
        return null;
    }

    private List<Message> transformContextWithExtensions(List<Message> messages) {
        List<Message> current = Transcript.convertToLlm(messages);
        if (extensionRunner == null) return current;
        ExtensionEvent event = new ExtensionEvent("context").put("messages", current);
        extensionRunner.emit(event);
        Map<String, Object> result = extensionResult(event);
        if (result != null && result.get("messages") instanceof List<?> override) {
            List<Message> converted = new ArrayList<>();
            for (Object item : override) {
                if (item instanceof Message message) {
                    converted.add(message);
                } else {
                    try {
                        converted.add(Json.MAPPER.treeToValue(Json.valueToNode(item), Message.class));
                    } catch (Exception ignored) {
                    }
                }
            }
            current = converted;
        }
        return current;
    }

    private void emitModelSelect(Model previous, Model next, String source) {
        if (extensionRunner == null) return;
        extensionRunner.emit(new ExtensionEvent("model_select")
                .put("newModel", next).put("previousModel", previous).put("source", source));
    }

    private void emitThinkingLevelSelect(ThinkingLevel previous, ThinkingLevel next, String source) {
        if (extensionRunner == null) return;
        extensionRunner.emit(new ExtensionEvent("thinking_level_select")
                .put("level", next).put("previousLevel", previous).put("source", source));
    }

    /** Route virtual models per request, persist router state, then stream the physical model. */
    private welsione.pi.sdk.ai.AssistantMessageEventStream streamSessionModel(Model model,
            List<Message> context, StreamOptions options) {
        StreamOptions base = withProviderHooks(options != null ? options : StreamOptions.defaults());
        if (!welsione.pi.sdk.ai.VirtualModels.isVirtualModel(model)) {
            return modelRuntime.stream(model, context, base);
        }
        try {
            welsione.pi.sdk.ai.VirtualModels.RouteRequest request = new welsione.pi.sdk.ai.VirtualModels.RouteRequest();
            request.thinkingLevel = base.reasoning == null ? "off" : base.reasoning.wire();
            request.signal = base.signal;
            request.state = welsione.pi.sdk.ai.VirtualModels.getVirtualModelState(
                    sessionManager.getBranch(), model.provider, model.id);
            Message lastMessage = context == null || context.isEmpty() ? null : context.get(context.size() - 1);
            if (lastMessage instanceof Message.UserMessage) request.reason = "user";
            else if (lastMessage instanceof Message.ToolResultMessage
                    || lastMessage instanceof Message.CustomMessage
                    || lastMessage instanceof Message.BashExecutionMessage) request.reason = "continuation";
            else request.reason = "direct";
            welsione.pi.sdk.ai.VirtualModels.RouteResult route = modelRuntime.resolveModel(model, context, request);
            if (route.state != null && !java.util.Objects.equals(route.state, request.state)) {
                java.util.Map<String, Object> data = new LinkedHashMap<>();
                data.put("provider", model.provider);
                data.put("modelId", model.id);
                data.put("state", route.state);
                sessionManager.appendCustomEntry(welsione.pi.sdk.ai.VirtualModels.VIRTUAL_MODEL_STATE_ENTRY,
                        Json.valueToNode(data));
            }
            Model target = route.model;
            Integer routedMaxTokens = base.maxTokens;
            if (target.maxTokens > 0 && routedMaxTokens != null) routedMaxTokens = Math.min(routedMaxTokens, target.maxTokens);
            StreamOptions.Builder builder = copyOptions(base, routedMaxTokens);
            builder.apiKey(target.provider.equals(model.provider) ? base.apiKey : null)
                    .reasoning(welsione.pi.sdk.ai.Thinking.parseThinkingLevel(route.thinkingLevel));
            return modelRuntime.stream(target, context, builder.build());
        } catch (RuntimeException error) {
            welsione.pi.sdk.ai.AssistantMessageEventStream stream = new welsione.pi.sdk.ai.AssistantMessageEventStream();
            Message.AssistantMessage output = new Message.AssistantMessage(
                    model.api, model.provider, model.id, System.currentTimeMillis());
            output.stopReason = welsione.pi.sdk.ai.StopReason.ERROR;
            output.errorMessage = error.getMessage() == null ? error.toString() : error.getMessage();
            stream.push(new welsione.pi.sdk.ai.AssistantMessageEvent.Error(
                    welsione.pi.sdk.ai.StopReason.ERROR, output));
            stream.end(output);
            return stream;
        }
    }

    private String decideCacheWarming(CacheWarmer.CacheWarmingDecisionEvent event) {
        if (extensionRunner == null) return event.action();
        ExtensionEvent extEvent = new ExtensionEvent("cache_warming_decision")
                .put("warmCost", event.warmCost())
                .put("missCost", event.missCost())
                .put("continuationProbability", event.continuationProbability())
                .put("action", event.action());
        ExtensionEvent result = extensionRunner.emit(extEvent);
        if (result != null && result.result instanceof String action
                && ("warm".equals(action) || "stop".equals(action))) {
            return action;
        }
        return event.action();
    }

    /** Construction options for {@link AgentSession}. */
    public static final class Options {
        public Path cwd;
        public Model model;
        public ModelRuntime modelRuntime;
        public SettingsManager settings;
        public SessionManager sessionManager;
        public List<AgentTool> tools;
        public ThinkingLevel thinkingLevel;
        public String systemPrompt;
        public List<SystemPromptBuilder.ContextFile> contextFiles;
        public List<Skills.Skill> skills;
        public Path agentDir;
        public List<PromptTemplates.PromptTemplate> promptTemplates;
        public List<String> promptPaths;
        public boolean expandPromptTemplates = true;
        public List<Runnable> closeHooks = new ArrayList<>();
        public ResourceLoader resourceLoader;
        public List<ScopedModel> scopedModels;
        public Object sessionStartEvent;

        public Options cwd(Path value) {
            cwd = value;
            return this;
        }

        public Options model(Model value) {
            model = value;
            return this;
        }

        public Options modelRuntime(ModelRuntime value) {
            modelRuntime = value;
            return this;
        }

        public Options settings(SettingsManager value) {
            settings = value;
            return this;
        }

        public Options sessionManager(SessionManager value) {
            sessionManager = value;
            return this;
        }

        public Options tools(List<AgentTool> value) {
            tools = value;
            return this;
        }

        public Options thinkingLevel(ThinkingLevel value) {
            thinkingLevel = value;
            return this;
        }

        public Options systemPrompt(String value) {
            systemPrompt = value;
            return this;
        }

        public Options contextFiles(List<SystemPromptBuilder.ContextFile> value) {
            contextFiles = value;
            return this;
        }

        public Options skills(List<Skills.Skill> value) {
            skills = value;
            return this;
        }

        public Options agentDir(Path value) {
            agentDir = value;
            return this;
        }

        public Options promptTemplates(List<PromptTemplates.PromptTemplate> value) {
            promptTemplates = value;
            return this;
        }

        public Options promptPaths(List<String> value) {
            promptPaths = value;
            return this;
        }

        public Options expandPromptTemplates(boolean value) {
            expandPromptTemplates = value;
            return this;
        }

        public Options closeHook(Runnable hook) {
            if (closeHooks == null) {
                closeHooks = new ArrayList<>();
            }
            closeHooks.add(hook);
            return this;
        }

        public Options closeHooks(List<Runnable> hooks) {
            if (hooks != null) {
                if (closeHooks == null) {
                    closeHooks = new ArrayList<>();
                }
                closeHooks.addAll(hooks);
            }
            return this;
        }

        public Options resourceLoader(ResourceLoader value) {
            resourceLoader = value;
            return this;
        }

        public Options scopedModels(List<ScopedModel> value) {
            scopedModels = value;
            return this;
        }

        public Options sessionStartEvent(Object value) {
            sessionStartEvent = value;
            return this;
        }
    }

    // ---- accessors ----

    public Agent getAgent() {
        return agent;
    }

    public SessionManager getSessionManager() {
        return sessionManager;
    }

    public ModelRuntime getModelRuntime() {
        return modelRuntime;
    }

    public SettingsManager getSettings() {
        return settings;
    }

    /** Alias matching pi's SDK naming. */
    public SettingsManager getSettingsManager() {
        return settings;
    }

    public ResourceLoader getResourceLoader() {
        return resourceLoader;
    }

    /** Current model-visible transcript messages. */
    public List<Message> getMessages() {
        return agent.getMessages();
    }

    /** Names of the currently active tools. */
    public List<String> getActiveToolNames() {
        return tools.stream().map(AgentTool::name).toList();
    }

    /** Names of tools callable by other tools (same as active tools in this port). */
    public List<String> getCallableToolNames() {
        return getActiveToolNames();
    }

    /** All configured tools with descriptions and parameter schemas. */
    public List<ToolInfo> getAllTools() {
        return tools.stream().map(t -> new ToolInfo(t.name(), t.description(), t.parameters())).toList();
    }

    /** The declared tool definition for an active tool, or {@code null}. */
    public welsione.pi.sdk.ai.Tool getToolDefinition(String name) {
        for (AgentTool tool : tools) {
            if (tool.name().equals(name)) {
                return tool.toTool();
            }
        }
        return null;
    }

    /** Enable only the named tools from the configured set, in the given order. */
    public void setActiveToolsByName(List<String> toolNames) {
        if (toolNames == null) {
            return;
        }
        List<AgentTool> selected = new ArrayList<>();
        for (String name : toolNames) {
            for (AgentTool tool : registeredTools) {
                if (tool.name().equals(name) && !selected.contains(tool)) {
                    selected.add(tool);
                    break;
                }
            }
        }
        tools.clear();
        tools.addAll(selected);
        agent.setTools(selected);
        updateSystemPromptIfChanged();
    }

    public boolean isIdle() {
        return !agent.isStreaming() && !compacting;
    }

    public boolean isCompacting() {
        return compacting;
    }

    public boolean getAutoCompactionEnabled() {
        return autoCompactionEnabled;
    }

    public void setAutoCompactionEnabled(boolean enabled) {
        this.autoCompactionEnabled = enabled;
    }

    public List<ScopedModel> getScopedModels() {
        return List.copyOf(scopedModels);
    }

    public void setScopedModels(List<ScopedModel> models) {
        scopedModels.clear();
        if (models != null) {
            scopedModels.addAll(models);
        }
    }

    /** Bind Java extension factories from the resource loader (pi's {@code bindExtensions}). */
    public synchronized void bindExtensions(Map<String, Object> bindings) {
        if (bindings != null) {
            if (bindings.get("runtime") instanceof AgentSessionRuntime rt) this.runtime = rt;
            if (bindings.get("uiContext") instanceof ExtensionUIContext ui) this.extensionUiContext = ui;
            if (bindings.get("mode") instanceof String mode) this.extensionMode = mode;
        }
        if (extensionsBound) {
            return;
        }
        extensionsBound = true;
        for (Object obj : resourceLoader.getExtensions().extensions) {
            if (!(obj instanceof ExtensionFactory factory)) {
                continue;
            }
            ExtensionAPI api = new ExtensionAPI(this);
            try {
                factory.apply(api);
            } catch (RuntimeException e) {
                resourceLoader.getExtensions().errors.add(
                        new LoadExtensionsResult.ExtensionError("extension", e.getMessage() == null ? e.toString() : e.getMessage()));
                continue;
            }
            extensionApis.add(api);
            api.flushPending();
            for (AgentTool tool : api.getTools()) {
                if (!registeredTools.contains(tool)) {
                    registeredTools.add(tool);
                }
                if (!tools.contains(tool)) {
                    tools.add(tool);
                }
            }
        }
        // Load JS/TS extension files through the Node bridge when Node + pi are available.
        List<String> jsPaths = resourceLoader.getExtensions().jsExtensionPaths;
        if (jsPaths != null && !jsPaths.isEmpty()) {
            if (JsExtensionHost.isAvailable()) {
                try {
                    JsExtensionHost host = JsExtensionHost.start(jsPaths, cwd, agentDir);
                    this.jsExtensionHost = host;
                    for (String error : host.metadata().errors()) {
                        resourceLoader.getExtensions().errors.add(
                                new LoadExtensionsResult.ExtensionError("js", error));
                    }
                    ExtensionAPI hostApi = new ExtensionAPI(this);
                    for (JsExtensionHost.ExtensionMeta extension : host.metadata().extensions()) {
                        for (JsExtensionHost.ToolMeta toolMeta : extension.tools()) {
                            AgentTool wrapper = jsToolAdapter(host, toolMeta);
                            if (!registeredTools.contains(wrapper)) registeredTools.add(wrapper);
                            if (!tools.contains(wrapper)) tools.add(wrapper);
                        }
                        for (JsExtensionHost.CommandMeta command : extension.commands()) {
                            hostApi.registerCommand(command.name(), ctx -> {
                                try {
                                    host.executeCommand(command.name(), ctx.args(), ctx.argv());
                                } catch (java.io.IOException e) {
                                    throw new RuntimeException("JS extension command failed: " + e.getMessage(), e);
                                }
                            });
                        }
                    }
                    hostApi.on("*", event -> {
                        try {
                            ObjectNode data = event.data.isEmpty()
                                    ? Json.MAPPER.createObjectNode()
                                    : (ObjectNode) Json.MAPPER.valueToTree(event.data);
                            JsonNode result = host.emitEvent(event.type, data);
                            if (result != null) {
                                if (result.path("block").asBoolean(false)) {
                                    event.block = true;
                                    event.reason = result.path("reason").asText(null);
                                }
                                if (result.has("handled")) {
                                    event.handled = result.path("handled").asBoolean(false);
                                }
                                if (result.isObject() && !result.isEmpty()) {
                                    event.result = Json.toPlain(result);
                                }
                            }
                        } catch (java.io.IOException | RuntimeException e) {
                            // Extension failures should not break the agent loop.
                        }
                    });
                    extensionApis.add(hostApi);
                } catch (java.io.IOException | RuntimeException e) {
                    resourceLoader.getExtensions().errors.add(
                            new LoadExtensionsResult.ExtensionError("js", e.getMessage() == null ? e.toString() : e.getMessage()));
                }
            } else {
                resourceLoader.getExtensions().errors.add(
                        new LoadExtensionsResult.ExtensionError("js", "Node and the pi package are required to load JS/TS extensions"));
            }
        }
        agent.setTools(List.copyOf(tools));
        extensionRunner = new ExtensionRunner(extensionApis);
        agent.beforeToolCall = ctx -> {
            if (extensionApis.isEmpty()) {
                return welsione.pi.sdk.agent.Hooks.BeforeToolCallResult.allow();
            }
            ExtensionEvent event = new ExtensionEvent("tool_call")
                    .put("toolCall", ctx.toolCall())
                    .put("args", ctx.args())
                    .put("toolName", ctx.toolCall().name)
                    .put("toolCallId", ctx.toolCall().id);
            extensionRunner.emit(event);
            if (event.block) {
                return welsione.pi.sdk.agent.Hooks.BeforeToolCallResult.block(
                        event.reason == null ? "Blocked by extension" : event.reason);
            }
            return welsione.pi.sdk.agent.Hooks.BeforeToolCallResult.allow();
        };
        welsione.pi.sdk.agent.Hooks.AfterToolCall existingAfter = agent.afterToolCall;
        agent.afterToolCall = ctx -> {
            welsione.pi.sdk.agent.Hooks.AfterToolCallResult merged = null;
            if (!extensionApis.isEmpty()) {
                ExtensionEvent event = new ExtensionEvent("tool_result")
                        .put("toolCall", ctx.toolCall())
                        .put("args", ctx.args())
                        .put("result", ctx.result())
                        .put("isError", ctx.isError());
                extensionRunner.emit(event);
                Map<String, Object> resultMap = extensionResult(event);
                if (resultMap != null) {
                    merged = new welsione.pi.sdk.agent.Hooks.AfterToolCallResult();
                    if (resultMap.get("content") instanceof List<?> contentList) {
                        List<Content> overridden = new ArrayList<>();
                        for (Object item : contentList) {
                            if (item instanceof Content block) overridden.add(block);
                            else if (item instanceof JsonNode node && node.isObject()) {
                                overridden.add(Content.ContentDeserializer.contentFrom(node));
                            } else if (item instanceof Map<?, ?>) {
                                JsonNode node = Json.valueToNode(item);
                                if (node.isObject()) overridden.add(Content.ContentDeserializer.contentFrom(node));
                            }
                        }
                        merged.content = overridden;
                    }
                    if (resultMap.containsKey("details") && resultMap.get("details") != null) {
                        merged.details = Json.valueToNode(resultMap.get("details"));
                    }
                    if (resultMap.containsKey("structuredContent") && resultMap.get("structuredContent") != null) {
                        merged.structuredContent = Json.valueToNode(resultMap.get("structuredContent"));
                    }
                    if (resultMap.get("isError") instanceof Boolean isError) merged.isError = isError;
                    if (resultMap.get("usage") instanceof Usage usage) merged.usage = usage;
                    else if (resultMap.get("usage") != null) {
                        try {
                            merged.usage = Json.MAPPER.convertValue(resultMap.get("usage"), Usage.class);
                        } catch (RuntimeException ignored) {
                        }
                    }
                }
            }
            welsione.pi.sdk.agent.Hooks.AfterToolCallResult existing = existingAfter != null ? existingAfter.apply(ctx) : null;
            if (existing != null) {
                if (merged == null) return existing;
                if (merged.content == null) merged.content = existing.content;
                if (merged.details == null) merged.details = existing.details;
                if (merged.structuredContent == null) merged.structuredContent = existing.structuredContent;
                if (merged.isError == null) merged.isError = existing.isError;
                if (merged.usage == null) merged.usage = existing.usage;
            }
            return merged;
        };
        updateSystemPromptIfChanged();
        ExtensionEvent sessionStart = new ExtensionEvent("session_start").put("session", this);
        if (sessionStartEvent instanceof Map<?, ?> startMap) {
            for (Map.Entry<?, ?> entry : startMap.entrySet()) {
                sessionStart.put(String.valueOf(entry.getKey()), entry.getValue());
            }
        }
        if (sessionStartEvent instanceof ExtensionEvent provided) {
            sessionStart.data.putAll(provided.data);
        }
        if (!sessionStart.data.containsKey("reason")) sessionStart.put("reason", "startup");
        extensionRunner.emit(sessionStart);
        if (extensionRunner.hasHandlers("resources_discover")) {
            ExtensionEvent discover = new ExtensionEvent("resources_discover")
                    .put("cwd", cwd.toString()).put("reason", "startup");
            extensionRunner.emit(discover);
            Map<String, Object> result = extensionResult(discover);
            if (result != null) {
                List<String> skillPaths = extractResourcePaths(result.get("skillPaths"));
                List<String> promptPaths = extractResourcePaths(result.get("promptPaths"));
                if (!skillPaths.isEmpty() || !promptPaths.isEmpty()) {
                    resourceLoader.extendResources(new ResourceLoader.ResourcePaths(skillPaths, promptPaths));
                    updateSystemPromptIfChanged(true);
                }
            }
        }
    }

    private static List<String> extractResourcePaths(Object value) {
        List<String> paths = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof String path) paths.add(path);
                else if (item instanceof Map<?, ?> map && map.get("path") != null) {
                    paths.add(String.valueOf(map.get("path")));
                }
            }
        }
        return paths;
    }

    public void bindExtensions() {
        bindExtensions(Map.of());
    }

    private AgentTool jsToolAdapter(JsExtensionHost host, JsExtensionHost.ToolMeta meta) {
        return new AgentTool() {
            @Override
            public String name() {
                return meta.name();
            }

            @Override
            public String description() {
                return meta.description();
            }

            @Override
            public com.fasterxml.jackson.databind.JsonNode parameters() {
                return meta.parameters() == null ? Json.MAPPER.createObjectNode() : meta.parameters();
            }

            @Override
            public AgentToolResult execute(String toolCallId, com.fasterxml.jackson.databind.JsonNode args,
                                           welsione.pi.sdk.util.CancellationToken signal,
                                           java.util.function.Consumer<AgentToolResult> onUpdate) {
                try {
                    com.fasterxml.jackson.databind.JsonNode result = host.executeTool(meta.name(), toolCallId, args);
                    List<Content> content = new ArrayList<>();
                    com.fasterxml.jackson.databind.JsonNode contentNode = result.path("content");
                    if (contentNode.isArray()) {
                        for (com.fasterxml.jackson.databind.JsonNode item : contentNode) {
                            if (item.isObject() && item.has("type")) {
                                try {
                                    content.add(Content.ContentDeserializer.contentFrom(item));
                                } catch (RuntimeException e) {
                                    content.add(new Content.TextContent(item.toString()));
                                }
                            } else {
                                content.add(new Content.TextContent(item.asText("")));
                            }
                        }
                    }
                    com.fasterxml.jackson.databind.JsonNode details = result.get("details");
                    AgentToolResult toolResult = new AgentToolResult(content, details);
                    toolResult.isError = result.path("isError").asBoolean(false);
                    return toolResult;
                } catch (java.io.IOException e) {
                    return AgentToolResult.error("JS extension tool failed: " + e.getMessage());
                }
            }
        };
    }

    /** Whether any extension handler is registered for an event type. */
    public boolean hasExtensionHandlers(String eventType) {
        return extensionRunner != null && extensionRunner.hasHandlers(eventType);
    }

    /** The loaded Java extension runner, or {@code null} before {@link #bindExtensions()}. */
    public ExtensionRunner getExtensionRunner() {
        return extensionRunner;
    }

    /** The last non-error/aborted assistant reply text, or {@code null}. */
    private void runAutoRetryLoop() {
        while (true) {
            if (!autoRetryEnabled || wasAborted) return;
            SettingsManager.RetrySettings retrySettings = settings.getRetrySettings();
            if (!retrySettings.enabled()) return;
            Message.AssistantMessage failed = lastAssistantMessage();
            if (failed == null || failed.stopReason != welsione.pi.sdk.ai.StopReason.ERROR) return;
            if (!welsione.pi.sdk.ai.Retry.isRetryableAssistantError(failed)) return;
            if (welsione.pi.sdk.ai.Overflow.isContextOverflow(failed,
                    agent.getModel() == null ? null : (long) agent.getModel().contextWindow)) return;
            if (retryAttempt >= retrySettings.maxRetries()) return;
            retryAttempt++;
            long delayMs = retrySettings.baseDelayMs() * (1L << Math.min(30, retryAttempt - 1));
            String errorMessage = failed.errorMessage == null ? "Unknown error" : failed.errorMessage;
            emit(AgentSessionEvent.autoRetryStart(retryAttempt, retrySettings.maxRetries(), delayMs, errorMessage));
            CancellationToken token = CancellationToken.create();
            retryAbortToken = token;
            retrying = true;
            try {
                long remaining = delayMs;
                while (remaining > 0) {
                    if (token.isCancelled()) break;
                    long slice = Math.min(remaining, 50);
                    try {
                        Thread.sleep(slice);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        token.cancel();
                        break;
                    }
                    remaining -= slice;
                }
            } finally {
                retrying = false;
                retryAbortToken = null;
            }
            if (token.isCancelled() || wasAborted) {
                int attempt = retryAttempt;
                retryAttempt = 0;
                emit(AgentSessionEvent.autoRetryEnd(false, attempt, "Retry cancelled"));
                return;
            }
            // Remove the failed assistant message from the in-memory transcript and continue from the user/tool message.
            List<Message> messages = agent.getMessages();
            for (int i = messages.size() - 1; i >= 0; i--) {
                if (messages.get(i) == failed) {
                    messages.remove(i);
                    break;
                }
            }
            try {
                agent.continueRun();
            } catch (RuntimeException continuationError) {
                Message.AssistantMessage failure = new Message.AssistantMessage(
                        agent.getModel().api, agent.getModel().provider, agent.getModel().id, System.currentTimeMillis());
                failure.stopReason = welsione.pi.sdk.ai.StopReason.ERROR;
                failure.errorMessage = continuationError.getMessage() == null ? continuationError.toString()
                        : continuationError.getMessage();
                if (!welsione.pi.sdk.ai.Retry.isRetryableAssistantError(failure)) {
                    int attempt = retryAttempt;
                    retryAttempt = 0;
                    emit(AgentSessionEvent.autoRetryEnd(false, attempt, failure.errorMessage));
                    return;
                }
            }
        }
    }

    private void startCacheWarmingAfterRun() {
        if (cacheWarmer == null || !autoRetryEnabled || wasAborted) return;
        if ("off".equals(settings.getCacheWarmingMode())) return;
        Message.AssistantMessage last = lastAssistantMessage();
        if (last == null || last.stopReason == welsione.pi.sdk.ai.StopReason.ERROR
                || last.stopReason == welsione.pi.sdk.ai.StopReason.ABORTED) return;
        Model model = agent.getModel();
        if (model == null || model.promptCache == null || model.promptCache.isEmpty()) return;
        long promptTokens = last.usage == null ? 0
                : last.usage.input + last.usage.cacheRead + last.usage.cacheWrite;
        if (promptTokens <= 0) return;
        List<Message> snapshot = new java.util.ArrayList<>(agent.getMessages());
        StreamOptions options = buildCacheWarmOptions();
        cacheWarmer.start(new CacheWarmer.CacheWarmRequest(model, snapshot, options),
                () -> agent.getMessages().equals(snapshot));
    }

    private StreamOptions buildCacheWarmOptions() {
        StreamOptions.Builder builder = StreamOptions.builder()
                .reasoning(agent.getThinkingLevel())
                .sessionId(sessionManager.getSessionId());
        if (agent.temperature != null) builder.temperature(agent.temperature);
        if (agent.maxTokens != null) builder.maxTokens(agent.maxTokens);
        if (agent.timeoutMs != null) builder.timeoutMs(agent.timeoutMs);
        if (agent.cacheRetention != null) builder.cacheRetention(agent.cacheRetention);
        return builder.build();
    }

    private Message.AssistantMessage lastAssistantMessage() {
        List<Message> messages = agent.getMessages();
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i) instanceof Message.AssistantMessage assistant) return assistant;
        }
        return null;
    }

    public String getLastAssistantText() {
        List<Message> messages = agent.getMessages();
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (!(messages.get(i) instanceof Message.AssistantMessage assistant)) {
                continue;
            }
            boolean hasText = assistant.content.stream()
                    .anyMatch(c -> c instanceof Content.TextContent text && text.text != null && !text.text.trim().isEmpty());
            if (assistant.stopReason != welsione.pi.sdk.ai.StopReason.STOP && !hasText) {
                continue;
            }
            StringBuilder sb = new StringBuilder();
            for (Content block : assistant.content) {
                if (block instanceof Content.TextContent text && text.text != null) {
                    sb.append(text.text);
                }
            }
            return sb.toString();
        }
        return null;
    }

    /** Current agent state snapshot. */
    /** Find a configured AgentTool by name (callable nested tools). */
    public AgentTool findAgentTool(String name) {
        if (name == null) return null;
        for (AgentTool tool : tools) if (name.equals(tool.name())) return tool;
        for (AgentTool tool : registeredTools) if (name.equals(tool.name())) return tool;
        return null;
    }

    public AgentState getState() {
        AgentState state = new AgentState();
        state.systemPrompt = getSystemPrompt();
        state.model = modelRuntime.currentModel();
        state.thinkingLevel = agent.getThinkingLevel();
        state.tools = List.copyOf(tools);
        state.messages = agent.getMessages();
        state.isStreaming = agent.isStreaming();
        state.streamingMessage = agent.getStreamingMessage();
        state.pendingToolCalls = agent.getPendingToolCalls();
        state.errorMessage = agent.getErrorMessage();
        return state;
    }

    public boolean isRetrying() {
        return retrying || retryAbortToken != null;
    }

    /** Current retry attempt (0 if not retrying). */
    public int getRetryAttempt() {
        return retryAttempt;
    }

    /** Model/thinking level of the latest successful response when routed under a virtual selection. */
    public RoutedModel getRoutedModel() {
        for (int i = agent.getMessages().size() - 1; i >= 0; i--) {
            if (agent.getMessages().get(i) instanceof Message.AssistantMessage assistant
                    && assistant.stopReason != welsione.pi.sdk.ai.StopReason.ERROR) {
                Model resolved = modelRuntime.getModel(assistant.provider, assistant.model);
                if (resolved == null) resolved = modelRuntime.currentModel();
                ThinkingLevel level = welsione.pi.sdk.ai.Thinking.parseThinkingLevel(assistant.providerThinkingLevel);
                if (level == null) level = welsione.pi.sdk.ai.Thinking.parseThinkingLevel(assistant.thinkingLevel);
                return new RoutedModel(resolved, level);
            }
        }
        return null;
    }

    public record RoutedModel(Model model, ThinkingLevel thinkingLevel) {
    }

    public boolean getAutoRetryEnabled() {
        return autoRetryEnabled;
    }

    public void setAutoRetryEnabled(boolean enabled) {
        this.autoRetryEnabled = enabled;
        this.settings.setRetryEnabled(enabled);
    }

    /** Cancel an in-progress automatic retry. */
    public void abortRetry() {
        retrying = false;
        CancellationToken token = retryAbortToken;
        if (token != null) token.cancel();
    }

    /** Wait until the current run and all queued work finish without aborting. */
    public CompletableFuture<Void> waitForIdle() {
        return agent.waitForIdle();
    }

    /** Alias for {@link #close()} matching pi's SDK naming. */
    public void dispose() {
        if (cacheWarmer != null) cacheWarmer.cancel();
        close();
    }

    public Path getCwd() {
        return cwd;
    }

    public Path getAgentDir() {
        return agentDir;
    }

    public String getSessionId() {
        return sessionManager.getSessionId();
    }

    public Path getSessionFile() {
        return sessionManager.getSessionFile();
    }

    public String getSessionName() {
        return sessionManager.getSessionName();
    }

    public List<AgentTool> getTools() {
        return List.copyOf(tools);
    }

    public boolean isStreaming() {
        return agent.isStreaming();
    }

    public Model getModel() {
        return agent.getModel();
    }

    public ThinkingLevel getThinkingLevel() {
        return agent.getThinkingLevel();
    }

    /** The current effective system prompt. */
    public String getSystemPrompt() {
        return agent.getSystemPrompt();
    }

    // ---- events ----

    /** Subscribe to session events; returns an unsubscribe function. */
    public Runnable subscribe(Listener listener) {
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

/** Whether any session event listener is subscribed. */
    public boolean hasEventListeners() {
        return !listeners.isEmpty();
    }

    /** Emit an extension UI request event so listeners can respond. */
    public void emitExtensionUiRequest(ExtensionUIContext.Request request) {
        emit(AgentSessionEvent.extensionUiRequest(request));
    }

    /** Current abort signal of the running agent loop, or null. */
    public CancellationToken getSignal() {
        return agent.getSignal();
    }

    /** Whether project-local resources are trusted for this session. */
    public boolean isProjectTrusted() {
        boolean trusted;
        try {
            trusted = Boolean.TRUE.equals(new ProjectTrustStore(agentDir).get(cwd));
        } catch (RuntimeException e) {
            trusted = settings.isProjectTrusted();
        }
        if (extensionRunner != null && extensionRunner.hasHandlers("project_trust")) {
            ExtensionEvent event = new ExtensionEvent("project_trust")
                    .put("cwd", cwd == null ? null : cwd.toString()).put("trusted", trusted);
            extensionRunner.emit(event);
            Map<String, Object> result = extensionResult(event);
            if (result != null && result.get("projectTrusted") instanceof Boolean decision) {
                return decision;
            }
            if (event.get("trusted") instanceof Boolean decision) return decision;
        }
        return trusted;
    }

    /** Whether queued steering/follow-up/custom/bash messages are pending. */
    public boolean hasPendingMessages() {
        return agent.hasQueuedMessages() || !pendingNextTurnCustomMessages.isEmpty()
                || !pendingCustomMessages.isEmpty() || !pendingBashMessages.isEmpty();
    }

    /** Expose current system prompt construction options to command contexts. */
    public SystemPromptBuilder.Options getSystemPromptOptions() {
        return sectionsOptions();
    }

/** Emit an extension/session notification event. */
    public void emitNotification(String message, String level) {
        emit(AgentSessionEvent.notification(message, level));
    }

    private void emit(AgentSessionEvent event) {
        for (Listener listener : listeners) {
            listener.accept(event);
        }
    }

    /** Persist agent messages and relay events to session listeners. */
    private void handleAgentEvent(AgentEvent event) {
        if (event instanceof AgentEvent.MessageEnd e) {
            String entryId;
            if (e.message() instanceof Message.CustomMessage custom) {
                entryId = sessionManager.appendCustomMessageEntry(custom.customType,
                        custom.content, custom.display, custom.details);
            } else {
                entryId = sessionManager.appendMessage(e.message());
            }
            if (e.message() instanceof Message.AssistantMessage assistant
                    && assistant.stopReason != welsione.pi.sdk.ai.StopReason.ERROR && retryAttempt > 0) {
                int attempt = retryAttempt;
                retryAttempt = 0;
                emit(AgentSessionEvent.autoRetryEnd(true, attempt, null));
            }
            if (entryId != null) {
                SessionEntry entry = sessionManager.getEntry(entryId);
                emit(AgentSessionEvent.entryAppended(entry));
            }
        }
        if (extensionRunner != null) {
            dispatchExtensionEvent(event);
        }
        emit(AgentSessionEvent.of(event));
    }

    // ---- custom / user messages and bash ----

    /** Send a user message (string or content blocks) with pi's SDK options. */
    public void sendUserMessage(Object content, SendMessageOptions options) {
        SendMessageOptions opts = options == null ? new SendMessageOptions() : options;
        String text;
        List<Content.ImageContent> images = null;
        if (content instanceof String s) {
            text = s;
        } else if (content instanceof List<?> parts) {
            StringBuilder sb = new StringBuilder();
            images = new ArrayList<>();
            for (Object part : parts) {
                if (part instanceof Content.TextContent t) {
                    if (sb.length() > 0) {
                        sb.append("\n");
                    }
                    sb.append(t.text == null ? "" : t.text);
                } else if (part instanceof Content.ImageContent image) {
                    images.add(image);
                }
            }
            text = sb.toString();
        } else {
            text = content == null ? "" : content.toString();
        }
        PromptOptions promptOptions = new PromptOptions()
                .expandPromptTemplates(opts.expandPromptTemplates != null && opts.expandPromptTemplates)
                .images(images == null || images.isEmpty() ? null : images);
        if (opts.deliverAs != null) {
            promptOptions.streamingBehavior(opts.deliverAs);
        }
        prompt(text, promptOptions);
    }

    public void sendUserMessage(String text) {
        sendUserMessage(text, null);
    }

    /** Inject a custom message into the session/agent (pi's {@code sendCustomMessage}). */
    public void sendCustomMessage(String customType, Object content, boolean display,
                                  com.fasterxml.jackson.databind.JsonNode details, SendMessageOptions options) {
        checkDisposed();
        SendMessageOptions opts = options == null ? new SendMessageOptions() : options;
        Message.CustomMessage message = new Message.CustomMessage(
                customType, content, display, details, System.currentTimeMillis());
        if ("nextTurn".equals(opts.deliverAs)) {
            pendingNextTurnCustomMessages.add(message);
            return;
        }
        boolean triggerTurn = opts.triggerTurn == null || opts.triggerTurn;
        if (agent.isStreaming()) {
            if (triggerTurn) {
                if ("followUp".equals(opts.deliverAs)) {
                    agent.followUp(message);
                } else {
                    agent.steer(message);
                }
            } else {
                pendingCustomMessages.add(message);
            }
            return;
        }
        if (!triggerTurn) {
            sessionManager.appendCustomMessageEntry(customType, content, display, details);
            rebuildAgentMessagesFromProjection();
            return;
        }
        sessionManager.appendCustomMessageEntry(customType, content, display, details);
        rebuildAgentMessagesFromProjection();
        agent.continueRun();
        flushPendingSessionMessages();
        autoCompactIfNeeded();
    }

    public void sendCustomMessage(String customType, String content, boolean display) {
        sendCustomMessage(customType, content, display, null, null);
    }

    private void flushPendingSessionMessages() {
        boolean changed = false;
        for (Message.CustomMessage custom : new ArrayList<>(pendingCustomMessages)) {
            sessionManager.appendCustomMessageEntry(custom.customType, custom.content, custom.display, custom.details);
            changed = true;
        }
        pendingCustomMessages.clear();
        for (Message.BashExecutionMessage bash : new ArrayList<>(pendingBashMessages)) {
            sessionManager.appendMessage(bash);
            changed = true;
        }
        pendingBashMessages.clear();
        if (changed) {
            rebuildAgentMessagesFromProjection();
        }
    }

    private void flushNextTurnCustomMessages() {
        if (pendingNextTurnCustomMessages.isEmpty()) {
            return;
        }
        boolean changed = false;
        for (Message.CustomMessage custom : new ArrayList<>(pendingNextTurnCustomMessages)) {
            sessionManager.appendCustomMessageEntry(custom.customType, custom.content, custom.display, custom.details);
            changed = true;
        }
        pendingNextTurnCustomMessages.clear();
        if (changed) {
            rebuildAgentMessagesFromProjection();
        }
    }

    private void rebuildAgentMessagesFromProjection() {
        List<Message> restored = new ArrayList<>(sessionManager.buildSessionProjection().messages());
        if (restored.stream().noneMatch(m -> m instanceof Message.SystemMessage)) {
            Message.SystemMessage system = Transcript.getCurrentSystemMessage(agent.getMessages());
            if (system != null) {
                restored.add(0, system);
            } else {
                restored.add(0, SystemPromptBuilder.buildState(sectionsOptions()));
            }
        }
        agent.setMessages(restored);
    }

    /** Result of a session-level bash execution. */
    public record BashResult(String output, Integer exitCode, boolean cancelled, boolean truncated,
                             String fullOutputPath, String fullOutputError) {
        public static BashResult from(BashExecution.Result r) {
            return new BashResult(r.output(), r.exitCode(), r.cancelled(), r.truncated(),
                    r.fullOutputPath(), r.fullOutputError());
        }
    }

    private static final class BashResultAlias {
    }

    /** Execute a bash command in the session cwd, streaming chunks, and record it in history. */
    public BashExecution.Result executeBash(String command, java.util.function.Consumer<String> onChunk,
                                            boolean excludeFromContext) {
        checkDisposed();
        welsione.pi.sdk.util.CancellationToken token = welsione.pi.sdk.util.CancellationToken.create();
        activeBashTokens.add(token);
        try {
            Path bashCwd = cwd;
            String sessionCwd = sessionManager.getCwd();
            if (sessionCwd != null && !sessionCwd.isBlank()) {
                bashCwd = Path.of(sessionCwd);
            }
            String shell = settings.get("shellPath") instanceof String s ? s : null;
            String prefix = settings.get("shellCommandPrefix") instanceof String s ? s : null;
            String resolvedCommand = prefix != null && !prefix.isBlank() ? prefix + "\n" + command : command;
            if (extensionRunner != null) {
                ExtensionEvent bashEvent = new ExtensionEvent("user_bash")
                        .put("command", command).put("cwd", cwd == null ? null : cwd.toString());
                extensionRunner.emit(bashEvent);
                Map<String, Object> bashResult = extensionResult(bashEvent);
                if (bashResult != null && bashResult.get("result") instanceof Map<?, ?> resultMap) {
                    BashExecution.Result replacement = new BashExecution.Result(
                            resultMap.get("output") == null ? "" : String.valueOf(resultMap.get("output")),
                            resultMap.get("exitCode") instanceof Number n ? n.intValue() : 0,
                            Boolean.TRUE.equals(resultMap.get("cancelled")),
                            Boolean.TRUE.equals(resultMap.get("truncated")),
                            resultMap.get("fullOutputPath") == null ? null : String.valueOf(resultMap.get("fullOutputPath")),
                            resultMap.get("fullOutputError") == null ? null : String.valueOf(resultMap.get("fullOutputError")));
                    recordBashResult(command, replacement, excludeFromContext);
                    return replacement;
                }
            }
            java.util.function.Consumer<String> wrappedChunk = delta -> {
                if (onChunk != null) {
                    onChunk.accept(delta);
                }
                emit(AgentSessionEvent.ofType(AgentSessionEvent.Type.BASH_EXECUTION_UPDATE));
            };
            BashExecution.Result result = BashExecution.run(resolvedCommand, bashCwd, wrappedChunk, token, shell);
            recordBashResult(command, result, excludeFromContext);
            return result;
        } finally {
            activeBashTokens.remove(token);
        }
    }

    public BashExecution.Result executeBash(String command) {
        return executeBash(command, null, false);
    }

    /** Record a bash result in session history (deferred while streaming). */
    public void recordBashResult(String command, BashExecution.Result result, boolean excludeFromContext) {
        Message.BashExecutionMessage bash = new Message.BashExecutionMessage(
                command, result.output(), result.exitCode(), result.cancelled(), result.truncated(),
                result.fullOutputPath(), result.fullOutputError(), System.currentTimeMillis());
        if (excludeFromContext) {
            bash.excludeFromContext = true;
        }
        if (agent.isStreaming()) {
            pendingBashMessages.add(bash);
            return;
        }
        sessionManager.appendMessage(bash);
        rebuildAgentMessagesFromProjection();
    }

    public void abortBash() {
        for (welsione.pi.sdk.util.CancellationToken token : new ArrayList<>(activeBashTokens)) {
            token.cancel();
        }
    }

    public boolean isBashRunning() {
        return !activeBashTokens.isEmpty();
    }

    public boolean hasPendingBashMessages() {
        return !pendingBashMessages.isEmpty();
    }

    /** Ask the model for a bug-report summary of this session. */
    public String summarizeForBugReport(String hint) {
        checkDisposed();
        return Compaction.summarizeForBugReport(agent.getMessages(), hint,
                modelRuntime.currentModel(), agent.streamFn, agent.getThinkingLevel(), null);
    }

    /** Export HTML with options (API compatibility; options are currently ignored). */
    public Path exportToHtml(Path outputPath, java.util.Map<String, Object> options) {
        return exportToHtml(outputPath);
    }

    /** Current cache-warming state and the policy inputs that produced it. */
    public CacheWarmer.CacheWarmingStatus getCacheWarmingStatus() {
        return cacheWarmer == null ? null : cacheWarmer.getStatus();
    }

    /** Persist the cache-warming mode and immediately reconcile active warming. */
    public void setCacheWarmingMode(String mode) {
        settings.setCacheWarmingMode(mode);
        if (cacheWarmer != null) cacheWarmer.onModeChanged();
    }

    public synchronized void attachRuntime(AgentSessionRuntime runtime) {
        this.runtime = runtime;
    }

    public AgentSessionRuntime getRuntime() {
        return runtime;
    }

    public ExtensionUIContext getBoundUiContext() {
        return extensionUiContext;
    }

    public String getExtensionMode() {
        return extensionMode;
    }

    /** Create a command context bound to the current runtime/UI bindings. */
    public ExtensionCommandContext createCommandContext(String args, List<String> argv) {
        return new ExtensionCommandContext(this, args, argv, runtime, extensionUiContext, extensionMode);
    }

    /** Fresh command-capable context for the replacement session callback. */
    public ExtensionCommandContext createReplacedSessionContext() {
        return createCommandContext("", List.of());
    }

    /** Export a simple standalone HTML transcript of the session. */
    public Path exportToHtml(Path outputPath) {
        checkDisposed();
        Path target = outputPath != null ? outputPath
                : cwd.resolve("session-" + sessionManager.getSessionId() + ".html");
        String html = buildSessionHtml();
        try {
            if (target.getParent() != null) {
                java.nio.file.Files.createDirectories(target.getParent());
            }
            java.nio.file.Files.writeString(target, html, java.nio.charset.StandardCharsets.UTF_8);
            return target;
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException("Could not export session HTML to " + target, e);
        }
    }

    private String buildSessionHtml() {
        StringBuilder body = new StringBuilder();
        for (Message message : sessionManager.buildSessionProjection().messages()) {
            if (message instanceof Message.SystemMessage) {
                continue;
            }
            String role = message.role();
            body.append("<section class=\"msg ").append(role).append("\"><h2>")
                    .append(escapeHtml(role)).append("</h2>");
            if (message instanceof Message.AssistantMessage assistant) {
                for (Content block : assistant.content) {
                    if (block instanceof Content.TextContent text && text.text != null) {
                        body.append("<pre>").append(escapeHtml(text.text)).append("</pre>");
                    } else if (block instanceof Content.ToolCall call) {
                        body.append("<pre class=\"tool-call\">[tool] ").append(escapeHtml(call.name))
                                .append(" ").append(escapeHtml(call.arguments == null ? "{}" : call.arguments.toString()))
                                .append("</pre>");
                    } else if (block instanceof Content.ThinkingContent thinking && thinking.thinking != null) {
                        body.append("<pre class=\"thinking\">").append(escapeHtml(thinking.thinking)).append("</pre>");
                    }
                }
            } else if (message instanceof Message.ToolResultMessage result) {
                body.append("<pre>").append(escapeHtml(Content.contentText(result.content))).append("</pre>");
            } else if (message instanceof Message.UserMessage user) {
                body.append("<pre>").append(escapeHtml(Content.contentText(user.content))).append("</pre>");
            } else if (message instanceof Message.BashExecutionMessage bash) {
                body.append("<pre>").append(escapeHtml(bash.toContextText())).append("</pre>");
            }
            body.append("</section>");
        }
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><title>pi session "
                + escapeHtml(sessionManager.getSessionId()) + "</title><style>"
                + "body{font-family:system-ui,sans-serif;max-width:900px;margin:2rem auto;padding:0 1rem;line-height:1.5}"
                + ".msg{border-left:3px solid #ccc;padding:.25rem 1rem;margin:1rem 0}.msg.user{border-color:#3273dc}"
                + ".msg.assistant{border-color:#23d160}.msg.toolResult{border-color:#ff3860}"
                + "pre{white-space:pre-wrap;word-break:break-word;background:#f6f8fa;padding:.75rem;border-radius:4px}"
                + "</style></head><body><h1>pi session</h1>" + body + "</body></html>";
    }

    private static String escapeHtml(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    // ---- compaction ----

    /** Compact the conversation manually using the active model. */
    public Compaction.Result compact() {
        return compact(null);
    }

    /** Compact the conversation with optional custom summary instructions. */
    public Compaction.Result compact(String customInstructions) {
        checkDisposed();
        if (agent.isStreaming()) {
            throw new IllegalStateException("Cannot compact while streaming");
        }
        List<SessionEntry> branch = sessionManager.getBranch();
        if (!branch.isEmpty() && branch.get(branch.size() - 1) instanceof SessionEntry.CompactionEntry) {
            throw new IllegalStateException("Already compacted");
        }
        Compaction.Settings compactionSettings = settings.compactionSettings();
        Compaction.Preparation preparation = Compaction.prepareCompaction(sessionManager, compactionSettings);
        if (preparation == null) {
            throw new IllegalStateException("Nothing to compact (session too small)");
        }
        compacting = true;
        if (extensionRunner != null) {
            ExtensionEvent before = new ExtensionEvent("session_before_compact").put("session", this);
            extensionRunner.emit(before);
            if (before.handled) {
                compacting = false;
                return null;
            }
        }
        emit(AgentSessionEvent.ofType(AgentSessionEvent.Type.COMPACTION_START));
        try {
            Compaction.Result result = Compaction.compact(preparation, modelRuntime.currentModel(),
                    agent.streamFn, agent.getThinkingLevel(), null, customInstructions);
            Message.SystemMessage systemMessage = Transcript.getCurrentSystemMessage(agent.getMessages());
            if (systemMessage == null) {
                systemMessage = SystemPromptBuilder.buildState(sectionsOptions());
            }
            sessionManager.appendCompaction(result.summary(), result.firstKeptEntryId(),
                    result.tokensBefore(), systemMessage, result.usage());
            List<Message> restored = new ArrayList<>(sessionManager.buildSessionProjection().messages());
            agent.setMessages(restored);
            emit(AgentSessionEvent.ofType(AgentSessionEvent.Type.COMPACTION_END));
            if (extensionRunner != null) {
                extensionRunner.emit(new ExtensionEvent("session_compact").put("result", result));
            }
            return result;
        } finally {
            compacting = false;
        }
    }

    /** Cancel an in-flight compaction (this port's summarization call is synchronous; no-op marker). */
    public void abortCompaction() {
        // Synchronous compaction returns on its own; retained for SDK method compatibility.
    }

    /** Cancel an in-flight branch summary (no-op marker; branch summaries are not generated yet). */
    public void abortBranchSummary() {
        // Retained for SDK method compatibility.
    }

    private void autoCompactIfNeeded() {
        if (!autoCompactionEnabled) {
            return;
        }
        try {
            Compaction.Settings compactionSettings = settings.compactionSettings();
            Model model = modelRuntime.currentModel();
            List<Message> current = agent.getMessages();
            long tokens = Compaction.estimateContextTokens(current);
            if (!Compaction.shouldCompact(tokens, model.contextWindow, compactionSettings)) {
                return;
            }
            List<SessionEntry> branch = sessionManager.getBranch();
            if (!branch.isEmpty() && branch.get(branch.size() - 1) instanceof SessionEntry.CompactionEntry) {
                return;
            }
            compact();
        } catch (RuntimeException ignored) {
            // Automatic compaction failures do not fail the prompt; the next turn still runs.
        }
    }

    // ---- prompt lifecycle ----

    /** Send a prompt and block until the run finishes. */
    public void prompt(String text) {
        prompt(text, (PromptOptions) null);
    }

    /** Send a prompt with image attachments and block until the run finishes. */
    public void prompt(String text, List<Content.ImageContent> images) {
        prompt(text, new PromptOptions().images(images));
    }

    /** Send a prompt with pi's {@code PromptOptions}. */
    public void prompt(String text, PromptOptions promptOptions) {
        checkDisposed();
        PromptOptions opts = promptOptions == null ? new PromptOptions() : promptOptions;
        if (extensionRunner != null) {
            ExtensionEvent inputEvent = new ExtensionEvent("input")
                    .put("text", text).put("images", opts.images)
                    .put("source", opts.source).put("streamingBehavior", opts.streamingBehavior);
            extensionRunner.emit(inputEvent);
            if (inputEvent.handled) return;
            Map<String, Object> inputResult = extensionResult(inputEvent);
            if (inputResult != null) {
                String action = String.valueOf(inputResult.get("action"));
                if ("handled".equals(action)) return;
                if ("transform".equals(action) && inputResult.get("text") instanceof String transformed) {
                    text = transformed;
                    if (inputResult.get("images") instanceof List<?> images) {
                        List<Content.ImageContent> converted = new ArrayList<>();
                        for (Object item : images) {
                            if (item instanceof Content.ImageContent image) converted.add(image);
                            else if (item instanceof JsonNode node && node.isObject()) {
                                converted.add(new Content.ImageContent(node.path("data").asText(""),
                                        node.path("mimeType").asText("image/png")));
                            }
                        }
                        opts.images = converted;
                    }
                }
            }
        }
        if (opts.expandPromptTemplates && extensionRunner != null && text != null && text.startsWith("/")) {
            int space = text.indexOf(' ');
            String commandName = space < 0 ? text.substring(1) : text.substring(1, space);
            String args = space < 0 ? "" : text.substring(space + 1);
            java.util.function.Consumer<ExtensionCommandContext> command = extensionRunner.getCommand(commandName);
            if (command != null) {
                command.accept(createCommandContext(args, PromptTemplates.parseCommandArgs(args)));
                return;
            }
        }
        if (agent.isStreaming()) {
            if (opts.streamingBehavior == null || opts.streamingBehavior.isBlank()) {
                throw new IllegalStateException(
                        "Agent is already processing. Specify streamingBehavior ('steer' or 'followUp') to queue the message.");
            }
            if ("followUp".equals(opts.streamingBehavior)) {
                followUp(text, opts.images);
            } else if ("steer".equals(opts.streamingBehavior)) {
                steer(text, opts.images);
            } else {
                throw new IllegalArgumentException("Invalid streamingBehavior: " + opts.streamingBehavior);
            }
            return;
        }
        wasAborted = false;
        updateSystemPromptIfChanged();
        ensureModelChangeRecorded();
        boolean shouldExpand = opts.expandPromptTemplates && expandPromptTemplates;
        String promptText = shouldExpand ? PromptTemplates.expand(text, promptTemplates) : text;
        PreparedPrompt prepared = preparePromptImages(promptText, opts.images);
        if (extensionRunner != null) {
            ExtensionEvent before = new ExtensionEvent("before_agent_start")
                    .put("messageType", "user")
                    .put("prompt", prepared.text())
                    .put("images", prepared.images())
                    .put("systemPrompt", agent.getSystemPrompt())
                    .put("systemPromptOptions", sectionsOptions());
            extensionRunner.emit(before);
            Map<String, Object> beforeResult = extensionResult(before);
            if (beforeResult != null) {
                if (beforeResult.get("systemPrompt") instanceof String override && !override.isEmpty()) {
                    List<Message> agentMessages = agent.getMessages();
                    agentMessages.removeIf(message -> message instanceof Message.SystemMessage);
                    Message.SystemMessage created = Transcript.createInitialSystemMessage(override,
                            tools.stream().map(AgentTool::toTool).toList());
                    created.sections = currentSections;
                    agentMessages.add(0, created);
                }
                if (beforeResult.get("message") instanceof Map<?, ?> customMap) {
                    String customType = String.valueOf(customMap.get("customType"));
                    Object content = customMap.get("content");
                    boolean display = Boolean.TRUE.equals(customMap.get("display"));
                    JsonNode details = customMap.get("details") == null ? null
                            : Json.valueToNode(customMap.get("details"));
                    Message.CustomMessage custom = new Message.CustomMessage(
                            customType, content, display, details, System.currentTimeMillis());
                    agent.getMessages().add(custom);
                }
            }
        }
        agent.prompt(prepared.text(), prepared.images());
        flushPendingSessionMessages();
        flushNextTurnCustomMessages();
        autoCompactIfNeeded();
        runAutoRetryLoop();
        startCacheWarmingAfterRun();
        if (cacheWarmer != null) cacheWarmer.onAgentSettled();
        if (extensionRunner != null) {
            extensionRunner.emit(new ExtensionEvent("agent_settled").put("aborted", wasAborted));
        }
        emit(AgentSessionEvent.settled(wasAborted));
    }

    private record PreparedPrompt(String text, List<Content.ImageContent> images) {
    }

    private PreparedPrompt preparePromptImages(String text, List<Content.ImageContent> images) {
        if (images == null || images.isEmpty()) {
            return new PreparedPrompt(text, null);
        }
        List<Content.ImageContent> processedImages = new ArrayList<>();
        List<String> hints = new ArrayList<>();
        java.util.Map<String, Object> resizeOptions = ImageProcessor.resizeOptionsFor(modelRuntime.currentModel());
        for (Content.ImageContent image : images) {
            ImageProcessor.Result processed = ImageProcessor.process(image.data, image.mimeType, resizeOptions);
            if (!processed.ok) {
                hints.add(processed.message);
                continue;
            }
            processedImages.add(new Content.ImageContent(processed.data, processed.mimeType));
            hints.addAll(processed.hints);
        }
        String finalText = hints.isEmpty() ? text : text + "\n\n" + String.join("\n", hints);
        return new PreparedPrompt(finalText, processedImages.isEmpty() ? null : processedImages);
    }

    /** Send a prompt asynchronously; completes when the run finishes. */
    public CompletableFuture<Void> promptAsync(String text) {
        return promptAsync(text, (PromptOptions) null);
    }

    /** Send a prompt with images asynchronously. */
    public CompletableFuture<Void> promptAsync(String text, List<Content.ImageContent> images) {
        return promptAsync(text, new PromptOptions().images(images));
    }

    /** Send a prompt with options asynchronously. */
    public CompletableFuture<Void> promptAsync(String text, PromptOptions options) {
        CompletableFuture<Void> future = new CompletableFuture<>();
        try {
            prompt(text, options);
            future.complete(null);
        } catch (Throwable error) {
            future.completeExceptionally(error);
        }
        return future;
    }

    private volatile boolean wasAborted;

    /** Queue a steering message, injected after the current assistant turn. Returns {@code "queued"}. */
    public String steer(String text) {
        return steer(text, null);
    }

    /** Queue a steering message with images; returns {@code "queued"} (Java port has no extension handling). */
    public String steer(String text, List<Content.ImageContent> images) {
        agent.steer(userMessage(text, images));
        emitQueueUpdate();
        return "queued";
    }

    /** Queue a follow-up message, run only after the agent would otherwise stop. Returns {@code "queued"}. */
    public String followUp(String text) {
        return followUp(text, null);
    }

    /** Queue a follow-up message with images; returns {@code "queued"}. */
    public String followUp(String text, List<Content.ImageContent> images) {
        agent.followUp(userMessage(text, images));
        emitQueueUpdate();
        return "queued";
    }

    private Message.UserMessage userMessage(String text, List<Content.ImageContent> images) {
        PreparedPrompt prepared = preparePromptImages(text, images);
        List<Content> content = new ArrayList<>();
        content.add(new Content.TextContent(prepared.text()));
        if (prepared.images() != null) {
            content.addAll(prepared.images());
        }
        return new Message.UserMessage(content, System.currentTimeMillis());
    }

    private void emitQueueUpdate() {
        List<String> steering = agent.peekQueuedMessages().stream()
                .filter(m -> m instanceof Message.UserMessage)
                .map(m -> contentText(((Message.UserMessage) m).content))
                .toList();
        emit(AgentSessionEvent.queueUpdate(steering, List.of()));
    }

    private static String contentText(Object content) {
        if (content == null) {
            return "";
        }
        if (content instanceof String text) {
            return text;
        }
        if (content instanceof List<?> parts) {
            StringBuilder sb = new StringBuilder();
            for (Object part : parts) {
                if (part instanceof Content.TextContent text) {
                    sb.append(text.text);
                }
            }
            return sb.toString();
        }
        return "";
    }

    /** Abort the current run and return a future that completes when the session is idle. */
    public CompletableFuture<Void> abort() {
        wasAborted = true;
        agent.abort();
        return agent.waitForIdle();
    }

    // ---- model and settings ----

    /** Switch the active model, recording a model_change entry. */
    public void setModel(Model model) {
        setModel(model, null);
    }

    /** Switch the active model with pi's mutation options (optional persistence to settings). */
    public void setModel(Model model, ModelMutationOptions mutationOptions) {
        if (agent.isStreaming()) {
            throw new IllegalStateException("Cannot change model while streaming");
        }
        Model previous = agent.getModel();
        modelRuntime.setModel(model);
        agent.setModel(model);
        agent.streamFn = this::streamSessionModel;
        sessionManager.appendModelChange(model.provider, model.id);
        if (mutationOptions != null && mutationOptions.persist) {
            settings.set("defaultProvider", model.provider);
            settings.set("defaultModel", model.id);
        }
        emit(AgentSessionEvent.modelChanged(model.provider, model.id));
        emitModelSelect(previous, model, "set");
    }

    /** Cycle through scoped models (or available models) in the given direction. */
    public ModelCycleResult cycleModel(String direction, ModelMutationOptions mutationOptions) {
        List<ScopedModel> candidates;
        boolean isScoped = !scopedModels.isEmpty();
        if (isScoped) {
            candidates = new ArrayList<>(scopedModels);
        } else {
            candidates = new ArrayList<>();
            for (Model candidate : welsione.pi.sdk.ai.Models.getAllModels()) {
                if (welsione.pi.sdk.ai.Credentials.resolve(candidate.provider, agentDir) != null) {
                    candidates.add(new ScopedModel(candidate));
                }
            }
        }
        if (candidates.isEmpty()) {
            return null;
        }
        Model current = agent.getModel();
        int index = -1;
        for (int i = 0; i < candidates.size(); i++) {
            Model candidate = candidates.get(i).model();
            if (candidate.provider.equals(current.provider) && candidate.id.equals(current.id)) {
                index = i;
                break;
            }
        }
        boolean backward = "backward".equalsIgnoreCase(direction);
        int next = index < 0 ? 0 : (index + (backward ? -1 : 1) + candidates.size()) % candidates.size();
        ScopedModel selected = candidates.get(next);
        setModel(selected.model(), mutationOptions);
        ThinkingLevel nextThinking = selected.thinkingLevel() != null
                ? selected.model().clampThinkingLevel(selected.thinkingLevel())
                : selected.model().clampThinkingLevel(agent.getThinkingLevel());
        if (nextThinking != agent.getThinkingLevel()) {
            setThinkingLevel(nextThinking, mutationOptions);
        }
        return new ModelCycleResult(selected.model(), agent.getThinkingLevel(), isScoped);
    }

    public ModelCycleResult cycleModel() {
        return cycleModel("forward", null);
    }

    /** Switch the thinking level, recording a thinking_level_change entry. */
    public void setThinkingLevel(ThinkingLevel level) {
        setThinkingLevel(level, null);
    }

    /** Switch the thinking level with optional persistence to settings. */
    public void setThinkingLevel(ThinkingLevel level, ModelMutationOptions mutationOptions) {
        if (agent.isStreaming()) {
            throw new IllegalStateException("Cannot change thinking level while streaming");
        }
        ThinkingLevel previous = agent.getThinkingLevel();
        ThinkingLevel clamped = agent.getModel().clampThinkingLevel(level);
        agent.setThinkingLevel(clamped);
        sessionManager.appendThinkingLevelChange(clamped.wire());
        if (mutationOptions != null && mutationOptions.persist) {
            settings.set("defaultThinkingLevel", clamped.wire());
        }
        emit(AgentSessionEvent.thinkingLevelChanged(clamped));
        emitThinkingLevelSelect(previous, clamped, "set");
    }

    /** Cycle to the next available thinking level for the active model. */
    public ThinkingLevel cycleThinkingLevel(ModelMutationOptions mutationOptions) {
        List<ThinkingLevel> levels = getAvailableThinkingLevels();
        if (levels.isEmpty()) {
            return null;
        }
        int index = levels.indexOf(agent.getThinkingLevel());
        ThinkingLevel next = levels.get((index + 1) % levels.size());
        setThinkingLevel(next, mutationOptions);
        return next;
    }

    public ThinkingLevel cycleThinkingLevel() {
        return cycleThinkingLevel(null);
    }

    /** Thinking levels supported by the active model. */
    public List<ThinkingLevel> getAvailableThinkingLevels() {
        Model model = agent.getModel();
        List<ThinkingLevel> levels = new ArrayList<>();
        for (ThinkingLevel level : ThinkingLevel.values()) {
            if (model.supportsThinkingLevel(level)) {
                levels.add(level);
            }
        }
        if (levels.isEmpty()) {
            levels.add(ThinkingLevel.OFF);
        }
        return levels;
    }

    public boolean supportsThinking() {
        return agent.getModel().reasoning;
    }

    /** Rename the session (session_info entry). */
    public void setSessionName(String name) {
        sessionManager.appendSessionInfo(name);
        emit(AgentSessionEvent.sessionInfoChanged(name));
        if (extensionRunner != null) {
            extensionRunner.emit(new ExtensionEvent("session_info_changed").put("name", name));
        }
    }

    /** Replace the tool set, declaring the difference to the model on the next run. */
    public void setTools(List<AgentTool> newTools) {
        tools.clear();
        if (newTools != null) {
            tools.addAll(newTools);
            for (AgentTool tool : newTools) {
                if (!registeredTools.contains(tool)) {
                    registeredTools.add(tool);
                }
            }
        }
        agent.setTools(List.copyOf(tools));
    }

    public String getSteeringMode() {
        return agent.getSteeringMode() == welsione.pi.sdk.agent.QueueMode.ALL ? "all" : "one-at-a-time";
    }

    public void setSteeringMode(String mode) {
        agent.setSteeringMode("all".equalsIgnoreCase(mode)
                ? welsione.pi.sdk.agent.QueueMode.ALL : welsione.pi.sdk.agent.QueueMode.ONE_AT_A_TIME);
    }

    public String getFollowUpMode() {
        return agent.getFollowUpMode() == welsione.pi.sdk.agent.QueueMode.ALL ? "all" : "one-at-a-time";
    }

    public void setFollowUpMode(String mode) {
        agent.setFollowUpMode("all".equalsIgnoreCase(mode)
                ? welsione.pi.sdk.agent.QueueMode.ALL : welsione.pi.sdk.agent.QueueMode.ONE_AT_A_TIME);
    }

    /** Re-read resources from disk and refresh the system prompt. */
    public void refreshContext() {
        resourceLoader.reload();
        if (promptTemplates.isEmpty()) {
            promptTemplates.addAll(resourceLoader.getPrompts().prompts());
        }
        updateSystemPromptIfChanged(true);
    }

    /** Clear queued steering and follow-up messages, returning their texts. */
    public record ClearQueueResult(List<String> steering, List<String> followUp) {
    }

    public ClearQueueResult clearQueue() {
        List<String> steering = agent.getSteeringQueueMessages().stream()
                .map(m -> contentText(((Message.UserMessage) m).content)).toList();
        List<String> followUp = agent.getFollowUpQueueMessages().stream()
                .map(m -> contentText(((Message.UserMessage) m).content)).toList();
        agent.clearAllQueues();
        emitQueueUpdate();
        return new ClearQueueResult(steering, followUp);
    }

    public int getPendingMessageCount() {
        return agent.getSteeringQueueMessages().size() + agent.getFollowUpQueueMessages().size();
    }

    public List<String> getSteeringMessages() {
        return agent.getSteeringQueueMessages().stream()
                .map(m -> contentText(((Message.UserMessage) m).content)).toList();
    }

    public List<String> getFollowUpMessages() {
        return agent.getFollowUpQueueMessages().stream()
                .map(m -> contentText(((Message.UserMessage) m).content)).toList();
    }

    /** Reload resources and refresh context (alias of refreshContext for pi's SDK naming). */
    public void reload() {
        refreshContext();
    }

    /** Current context token usage estimate for the active model. */
    public ContextUsage getContextUsage() {
        Model model = modelRuntime.currentModel();
        if (model == null || model.contextWindow <= 0) {
            return null;
        }
        long tokens = Compaction.estimateContextTokens(agent.getMessages());
        double percent = tokens * 100.0 / model.contextWindow;
        return new ContextUsage(tokens, model.contextWindow, percent);
    }

    /** User messages available for forking (entry id + text). */
    public record UserMessageForFork(String entryId, String text) {
    }

    public List<UserMessageForFork> getUserMessagesForForking() {
        List<UserMessageForFork> result = new ArrayList<>();
        for (SessionEntry entry : sessionManager.getBranch()) {
            if (entry instanceof SessionEntry.MessageEntry messageEntry
                    && messageEntry.message instanceof Message.UserMessage user) {
                result.add(new UserMessageForFork(entry.id(), contentText(user.content)));
            }
        }
        return result;
    }

    /** Result of tree navigation. */
    public record TreeNavigationResult(boolean cancelled, String editorText, String summary) {
    }

    /**
     * Navigate the session tree to an entry. Selecting a user message moves to its parent and
     * returns the text for the editor (pi's {@code resolveTreeNavigationTarget}). With
     * {@code summarize} the abandoned branch is summarized and attached at the target.
     */
    public TreeNavigationResult navigateTree(String targetId, NavigateTreeOptions options) {
        if (agent.isStreaming()) {
            throw new IllegalStateException("Wait for the current response to finish before navigating the session tree.");
        }
        NavigateTreeOptions opts = options == null ? new NavigateTreeOptions() : options;
        if (extensionRunner != null) {
            ExtensionEvent before = new ExtensionEvent("session_before_tree")
                    .put("targetId", targetId).put("options", opts);
            extensionRunner.emit(before);
            Map<String, Object> resultMap = extensionResult(before);
            if (before.handled || (resultMap != null && Boolean.TRUE.equals(resultMap.get("cancel")))) {
                return new TreeNavigationResult(true, null, null);
            }
        }
        SessionEntry target = sessionManager.getEntry(targetId);
        if (target == null) {
            throw new IllegalArgumentException("Entry not found: " + targetId);
        }
        String oldLeafId = sessionManager.getLeafId();
        String newLeafId;
        String editorText = null;
        if (target instanceof SessionEntry.MessageEntry messageEntry
                && messageEntry.message instanceof Message.UserMessage user) {
            newLeafId = target.parentId();
            editorText = contentText(user.content);
        } else if (target instanceof SessionEntry.CustomMessageEntry custom) {
            newLeafId = target.parentId();
            editorText = contentText(custom.content);
        } else {
            newLeafId = target.id();
        }
        if (targetId.equals(oldLeafId) && newLeafId != null && newLeafId.equals(targetId)) {
            return new TreeNavigationResult(false, editorText, null);
        }
        String summaryText = null;
        if (opts.summarize) {
            List<Message> messages = collectEntriesBetween(oldLeafId, newLeafId);
            if (!messages.isEmpty()) {
                Compaction.BranchSummaryResult summaryResult = Compaction.generateBranchSummary(
                        messages, modelRuntime.currentModel(), agent.streamFn, agent.getThinkingLevel(), null,
                        opts.customInstructions, opts.replaceInstructions);
                summaryText = summaryResult.summary();
                String summaryId = sessionManager.branchWithSummary(newLeafId, summaryText, null, false,
                        summaryResult.usage());
                if (opts.label != null) {
                    sessionManager.appendLabelChange(summaryId, opts.label);
                }
            } else if (newLeafId == null) {
                sessionManager.resetLeaf();
            } else {
                sessionManager.setLeafId(newLeafId);
            }
        } else if (newLeafId == null) {
            sessionManager.resetLeaf();
        } else {
            sessionManager.setLeafId(newLeafId);
        }
        if (opts.label != null && summaryText == null) {
            sessionManager.appendLabelChange(targetId, opts.label);
        }
        rebuildAgentMessagesFromProjection();
        return new TreeNavigationResult(false, editorText, summaryText);
    }

    public TreeNavigationResult navigateTree(String targetId) {
        return navigateTree(targetId, new NavigateTreeOptions());
    }

    public TreeNavigationResult navigateTree(String targetId, boolean summarize) {
        return navigateTree(targetId, new NavigateTreeOptions().summarize(summarize));
    }

    private List<Message> collectEntriesBetween(String oldLeafId, String newLeafId) {
        if (oldLeafId == null) {
            return List.of();
        }
        java.util.Set<String> oldIds = new java.util.HashSet<>();
        for (SessionEntry entry : sessionManager.getBranch(oldLeafId)) {
            oldIds.add(entry.id());
        }
        List<SessionEntry> newPath = newLeafId == null ? List.of() : sessionManager.getBranch(newLeafId);
        String commonAncestor = null;
        for (int i = newPath.size() - 1; i >= 0; i--) {
            if (oldIds.contains(newPath.get(i).id())) {
                commonAncestor = newPath.get(i).id();
                break;
            }
        }
        List<SessionEntry> entries = new ArrayList<>();
        String current = oldLeafId;
        while (current != null && !current.equals(commonAncestor)) {
            SessionEntry entry = sessionManager.getEntry(current);
            if (entry == null) {
                break;
            }
            entries.add(entry);
            current = entry.parentId();
        }
        java.util.Collections.reverse(entries);
        List<Message> messages = new ArrayList<>();
        for (SessionEntry entry : entries) {
            if (entry instanceof SessionEntry.MessageEntry messageEntry) {
                if (messageEntry.message instanceof Message.ToolResultMessage
                        || messageEntry.message instanceof Message.SystemMessage) {
                    continue;
                }
                messages.add(messageEntry.message);
            } else if (entry instanceof SessionEntry.CustomMessageEntry custom) {
                Object content = custom.content;
                List<Content> blocks;
                if (content instanceof String s) {
                    blocks = List.of(new Content.TextContent(s));
                } else if (content instanceof List<?> parts) {
                    blocks = new ArrayList<>();
                    for (Object part : parts) {
                        if (part instanceof Content c) {
                            blocks.add(c);
                        } else {
                            blocks.add(new Content.TextContent(String.valueOf(part)));
                        }
                    }
                } else {
                    blocks = List.of(new Content.TextContent(content == null ? "" : content.toString()));
                }
                messages.add(new Message.UserMessage(new ArrayList<>(blocks), System.currentTimeMillis()));
            } else if (entry instanceof SessionEntry.BranchSummaryEntry branch && branch.summary != null) {
                messages.add(new Message.UserMessage(List.of(new Content.TextContent(
                        SessionManager.BRANCH_SUMMARY_PREFIX + branch.summary + SessionManager.BRANCH_SUMMARY_SUFFIX)),
                        System.currentTimeMillis()));
            } else if (entry instanceof SessionEntry.CompactionEntry compaction && compaction.summary != null) {
                messages.add(new Message.UserMessage(List.of(new Content.TextContent(
                        SessionManager.COMPACTION_SUMMARY_PREFIX + compaction.summary
                                + SessionManager.COMPACTION_SUMMARY_SUFFIX)), System.currentTimeMillis()));
            }
        }
        return messages;
    }

    /** Export the session as JSONL text. */
    public String exportToJsonl() {
        return sessionManager.exportJsonl();
    }

    /** Export the session JSONL to a file and return the path. */
    public Path exportToJsonl(Path outputPath) {
        try {
            if (outputPath.getParent() != null) {
                java.nio.file.Files.createDirectories(outputPath.getParent());
            }
            java.nio.file.Files.writeString(outputPath, exportToJsonl());
            return outputPath;
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException("Could not export session to " + outputPath, e);
        }
    }

    // ---- system prompt ----

    private List<SystemPromptBuilder.ContextFile> contextFiles;
    private List<Skills.Skill> skills;
    private String systemPromptOverride;

    /** Override the system prompt (replaces the default preamble and tool/rule sections). */
    public void setSystemPrompt(String prompt) {
        this.systemPromptOverride = prompt;
        updateSystemPromptIfChanged(true);
    }

    /** Set explicit project context files. */
    public void setContextFiles(List<SystemPromptBuilder.ContextFile> files) {
        this.contextFiles = files;
        updateSystemPromptIfChanged(true);
    }

    /** Set explicit skills. */
    public void setSkills(List<Skills.Skill> skills) {
        this.skills = skills;
        updateSystemPromptIfChanged(true);
    }

    private void updateSystemPromptIfChanged() {
        updateSystemPromptIfChanged(false);
    }

    private void updateSystemPromptIfChanged(boolean force) {
        SystemPromptBuilder.Options options = sectionsOptions();
        Map<String, String> sections = SystemPromptBuilder.buildSections(options);
        if (!force && java.util.Objects.equals(currentSections, sections)) {
            return;
        }
        currentSections = sections;
        List<Message> messages = agent.getMessages();
        Message.SystemMessage updated = SystemPromptBuilder.buildState(options);
        for (int i = 0; i < messages.size(); i++) {
            if (messages.get(i) instanceof Message.SystemMessage) {
                messages.set(i, updated);
                return;
            }
        }
        messages.add(0, updated);
    }

    private SystemPromptBuilder.Options sectionsOptions() {
        SystemPromptBuilder.Options options = new SystemPromptBuilder.Options();
        options.cwd = cwd;
        options.model = modelRuntime.currentModel();
        options.selectedTools = tools.stream().map(AgentTool::name).toList();
        for (AgentTool tool : tools) {
            String snippet = Tools.snippet(tool.name());
            if (snippet != null) {
                options.toolSnippet(tool.name(), snippet);
            }
            options.toolGuideline(tool.name(), Tools.guidelines(tool.name()));
        }
        StringBuilder appendPrompt = new StringBuilder();
        if (settings.appendSystemPrompt() != null && !settings.appendSystemPrompt().isBlank()) {
            appendPrompt.append(settings.appendSystemPrompt());
        }
        if (resourceLoader.getAppendSystemPrompt() != null) {
            for (String part : resourceLoader.getAppendSystemPrompt()) {
                if (part != null && !part.isBlank()) {
                    if (appendPrompt.length() > 0) {
                        appendPrompt.append("\n\n");
                    }
                    appendPrompt.append(part);
                }
            }
        }
        options.appendSystemPrompt(appendPrompt.toString());
        options.contextFiles(contextFiles != null ? contextFiles
                : resourceLoader.getAgentsFiles().agentsFiles());
        options.skills(skills != null ? skills : resourceLoader.getSkills().skills());
        String customSystemPrompt = systemPromptOverride != null ? systemPromptOverride : resourceLoader.getSystemPrompt();
        if (customSystemPrompt != null) {
            options.customPrompt = customSystemPrompt;
        }
        return options;
    }

    /** Record a model_change entry when the active model differs from the last recorded one. */
    private void ensureModelChangeRecorded() {
        Model model = modelRuntime.currentModel();
        SessionManager.Projection projection = sessionManager.buildSessionProjection();
        SessionManager.ModelSelection recorded = projection != null ? projection.model() : null;
        if (recorded == null || !recorded.provider().equals(model.provider) || !recorded.modelId().equals(model.id)) {
            sessionManager.appendModelChange(model.provider, model.id);
        }
    }

    /** Loaded prompt templates (global/user + project + explicit paths). */
    public List<PromptTemplates.PromptTemplate> getPromptTemplates() {
        return List.copyOf(promptTemplates);
    }

    /** Replace the prompt template set. */
    public void setPromptTemplates(List<PromptTemplates.PromptTemplate> templates) {
        promptTemplates.clear();
        if (templates != null) {
            promptTemplates.addAll(templates);
        }
    }

    public boolean isExpandPromptTemplates() {
        return expandPromptTemplates;
    }

    public void setExpandPromptTemplates(boolean value) {
        this.expandPromptTemplates = value;
    }

    /** Expand a prompt template string without sending it. */
    public String expandPrompt(String text) {
        return PromptTemplates.expand(text, promptTemplates);
    }

    // ---- stats ----

    /** Aggregate statistics for the current session. */
    public SessionStats getSessionStats() {
        SessionStats stats = new SessionStats();
        stats.sessionId = sessionManager.getSessionId();
        stats.sessionFile = sessionManager.getSessionFile() != null ? sessionManager.getSessionFile().toString() : null;
        long input = 0;
        long output = 0;
        long cacheRead = 0;
        long cacheWrite = 0;
        for (SessionEntry entry : sessionManager.getEntries()) {
            if (!(entry instanceof SessionEntry.MessageEntry messageEntry) || !(messageEntry.message instanceof Message.AssistantMessage assistant)) {
                if (entry instanceof SessionEntry.MessageEntry m && m.message instanceof Message.UserMessage) {
                    stats.userMessages++;
                }
                continue;
            }
            stats.assistantMessages++;
            if (assistant.usage != null) {
                Usage usage = assistant.usage;
                input += usage.input;
                output += usage.output;
                cacheRead += usage.cacheRead;
                cacheWrite += usage.cacheWrite;
                if (usage.cost != null) {
                    stats.cost += usage.cost.total;
                }
                for (Content content : assistant.content) {
                    if (content instanceof Content.ToolCall) {
                        stats.toolCalls++;
                    }
                }
            }
        }
        for (SessionEntry entry : sessionManager.getEntries()) {
            if (entry instanceof SessionEntry.MessageEntry m && m.message instanceof Message.ToolResultMessage) {
                stats.toolResults++;
            }
        }
        stats.totalMessages = stats.userMessages + stats.assistantMessages + stats.toolResults;
        stats.tokensInput = input;
        stats.tokensOutput = output;
        stats.tokensCacheRead = cacheRead;
        stats.tokensCacheWrite = cacheWrite;
        stats.tokensTotal = input + output + cacheRead + cacheWrite;
        stats.contextUsage = getContextUsage();
        return stats;
    }

    private void dispatchExtensionEvent(AgentEvent event) {
        if (event instanceof AgentEvent.MessageStart e) {
            extensionRunner.emit(new ExtensionEvent("message_start").put("message", e.message()));
        } else if (event instanceof AgentEvent.MessageUpdate e) {
            extensionRunner.emit(new ExtensionEvent("message_update")
                    .put("message", e.message())
                    .put("assistantMessageEvent", e.assistantMessageEvent()));
        } else if (event instanceof AgentEvent.MessageEnd e) {
            extensionRunner.emit(new ExtensionEvent("message_end").put("message", e.message()));
        } else if (event instanceof AgentEvent.ToolExecutionStart e) {
            extensionRunner.emit(new ExtensionEvent("tool_execution_start")
                    .put("toolCallId", e.toolCallId()).put("toolName", e.toolName()).put("args", e.args()));
        } else if (event instanceof AgentEvent.ToolExecutionUpdate e) {
            extensionRunner.emit(new ExtensionEvent("tool_execution_update")
                    .put("toolCallId", e.toolCallId()).put("toolName", e.toolName())
                    .put("args", e.args()).put("partialResult", e.partialResult()));
        } else if (event instanceof AgentEvent.ToolExecutionEnd e) {
            extensionRunner.emit(new ExtensionEvent("tool_execution_end")
                    .put("toolCallId", e.toolCallId()).put("toolName", e.toolName())
                    .put("result", e.result()).put("isError", e.isError()));
        } else if (event instanceof AgentEvent.AgentStart) {
            extensionRunner.emit(new ExtensionEvent("agent_start"));
        } else if (event instanceof AgentEvent.AgentEnd e) {
            extensionRunner.emit(new ExtensionEvent("agent_end").put("messages", e.messages()));
        } else if (event instanceof AgentEvent.TurnStart) {
            extensionRunner.emit(new ExtensionEvent("turn_start"));
        } else if (event instanceof AgentEvent.TurnEnd e) {
            extensionRunner.emit(new ExtensionEvent("turn_end")
                    .put("message", e.message()).put("toolResults", e.toolResults()));
        }
    }

    private void checkDisposed() {
        if (disposed.get()) {
            throw new IllegalStateException("Session is disposed");
        }
    }

    /** Release subscriptions. The session cannot be used afterwards. */
    @Override
    public void close() {
        if (disposed.compareAndSet(false, true)) {
            if (extensionRunner != null) {
                extensionRunner.emit(new ExtensionEvent("session_shutdown"));
            }
            if (jsExtensionHost != null) {
                jsExtensionHost.close();
                jsExtensionHost = null;
            }
            if (agentSubscription != null) {
                agentSubscription.run();
            }
            for (Runnable hook : closeHooks) {
                try {
                    hook.run();
                } catch (RuntimeException ignored) {
                    // Best-effort resource cleanup.
                }
            }
            closeHooks.clear();
            SessionCleanup.cleanupSessionResources(sessionManager.getSessionId());
            listeners.clear();
        }
    }
}