package welsione.pi.sdk.core;

import welsione.pi.sdk.agent.AgentTool;
import welsione.pi.sdk.ai.Credentials;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.Models;
import welsione.pi.sdk.ai.ThinkingLevel;
import welsione.pi.sdk.session.SessionManager;
import welsione.pi.sdk.tools.Tools;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The SDK entry point, aligned with pi's {@code createAgentSession}: resolves resources,
 * settings, model runtime, tools, and session persistence, then returns a
 * {@link CreateAgentSessionResult} containing the {@link AgentSession}.
 */
public final class Pi {

    private Pi() {
    }

    /** Options for {@link #createAgentSession(Options)}, aligned with pi's {@code CreateAgentSessionOptions}. */
    public static final class Options {
        /** Working directory for project-local discovery. Default: the process cwd. */
        public Path cwd;
        /** Global config directory. Default: ~/.pi/agent. */
        public Path agentDir;
        /** Model runtime to use. Default: a runtime over the default catalog + agentDir/models.json. */
        public ModelRuntime modelRuntime;
        /** Model to use. Default: restored session model, else from settings, else the catalog default. */
        public Model model;
        /** Model id or {@code provider/id}; resolved after loading models.json. */
        public String modelId;
        /** Thinking level. Default: from settings, else medium (clamped to the model). */
        public ThinkingLevel thinkingLevel;
        /** Models available for cycling. */
        public List<ScopedModel> scopedModels;
        /** Default tool suppression mode: {@code "all"} or {@code "builtin"}. */
        public String noTools;
        /** Allowlist of tool names or patterns ({@code *}), or only {@code +name}/{@code -name} modifiers. */
        public List<String> toolNames;
        /** Denylist of tool names or patterns applied after {@link #toolNames}. */
        public List<String> excludeTools;
        /** Additional custom tools. */
        public List<AgentTool> customTools;
        /** Resource loader (default: {@link DefaultResourceLoader}). */
        public ResourceLoader resourceLoader;
        /** Existing session manager (e.g. to continue a stored session). */
        public SessionManager sessionManager;
        /** Settings manager override. */
        public SettingsManager settings;
        /** Custom system prompt (replaces the default preamble and tool/rule sections). */
        public String systemPrompt;
        /** Explicit project context files (overrides discovery). */
        public List<SystemPromptBuilder.ContextFile> contextFiles;
        /** Explicit skills (overrides discovery). */
        public List<Skills.Skill> skills;
        /** Additional prompt template files or directories (besides the default prompt dirs). */
        public List<String> promptPaths;
        /** Additional skill files or directories. */
        public List<String> skillPaths;
        /** Additional JS/TS extension files or directories. */
        public List<String> extensionPaths;
        /** Load MCP servers from mcp.json. SDK default is false (pi's SDK requires the MCP extension explicitly). */
        public boolean mcpEnabled = false;
        /** Session start event metadata passed to extension {@code session_start} handlers. */
        public Object sessionStartEvent;

        public Options cwd(Path value) { cwd = value; return this; }
        public Options agentDir(Path value) { agentDir = value; return this; }
        public Options modelRuntime(ModelRuntime value) { modelRuntime = value; return this; }
        public Options model(Model value) { model = value; return this; }
        public Options model(String providerAndId) { modelId = providerAndId; model = null; return this; }
        public Options thinkingLevel(ThinkingLevel value) { thinkingLevel = value; return this; }
        public Options scopedModels(List<ScopedModel> value) { scopedModels = value; return this; }
        public Options noTools(String value) { noTools = value; return this; }
        public Options toolNames(List<String> value) { toolNames = value; return this; }
        public Options tools(List<String> value) { toolNames = value; return this; }
        public Options excludeTools(List<String> value) { excludeTools = value; return this; }
        public Options customTools(List<AgentTool> value) { customTools = value; return this; }
        public Options resourceLoader(ResourceLoader value) { resourceLoader = value; return this; }
        public Options sessionManager(SessionManager value) { sessionManager = value; return this; }
        public Options settings(SettingsManager value) { settings = value; return this; }
        public Options settingsManager(SettingsManager value) { settings = value; return this; }
        public Options systemPrompt(String value) { systemPrompt = value; return this; }
        public Options contextFiles(List<SystemPromptBuilder.ContextFile> value) { contextFiles = value; return this; }
        public Options skills(List<Skills.Skill> value) { skills = value; return this; }
        public Options promptPaths(List<String> value) { promptPaths = value; return this; }
        public Options skillPaths(List<String> value) { skillPaths = value; return this; }
        public Options extensionPaths(List<String> value) { extensionPaths = value; return this; }
        public Options mcpEnabled(boolean value) { mcpEnabled = value; return this; }
        public Options sessionStartEvent(Object value) { sessionStartEvent = value; return this; }
    }

    /** Create a session with default options. */
    public static CreateAgentSessionResult createAgentSession() {
        return createAgentSession(new Options());
    }

    /** Create an AgentSession with the specified options (pi's {@code createAgentSession}). */
    public static CreateAgentSessionResult createAgentSession(Options options) {
        Options opts = options == null ? new Options() : options;
        Path cwd = opts.cwd != null ? opts.cwd : Path.of(System.getProperty("user.dir"));
        Path agentDir = opts.agentDir != null ? opts.agentDir : Credentials.defaultAgentDir();
        Models.loadCustomModels(agentDir.resolve("models.json"));
        SettingsManager settings = opts.settings != null ? opts.settings
                : new SettingsManager(agentDir.resolve("settings.json"));

        ResourceLoader resourceLoader = opts.resourceLoader;
        if (resourceLoader == null) {
            DefaultResourceLoader.Options loaderOptions = new DefaultResourceLoader.Options()
                    .cwd(cwd)
                    .agentDir(agentDir)
                    .settingsManager(settings)
                    .noSkills(opts.skills != null)
                    .noPromptTemplates(opts.promptPaths != null && !opts.promptPaths.isEmpty())
                    .additionalSkillPaths(opts.skillPaths)
                    .additionalPromptTemplatePaths(opts.promptPaths)
                    .additionalExtensionPaths(opts.extensionPaths)
                    .systemPrompt(opts.systemPrompt);
            resourceLoader = new DefaultResourceLoader(loaderOptions);
        }

        SessionManager sessionManager = opts.sessionManager != null
                ? opts.sessionManager : SessionManager.create(cwd, agentDir);

        String modelFallbackMessage = null;
        Model model;
        if (opts.model != null) {
            model = opts.model;
        } else if (opts.modelId != null) {
            model = resolveModelId(opts.modelId);
        } else {
            SessionManager.ModelSelection recorded = null;
            try {
                SessionManager.Projection projection = sessionManager.buildSessionProjection();
                recorded = projection == null ? null : projection.model();
            } catch (RuntimeException ignored) {
                // A fresh/empty session has no recorded model.
            }
            Model restored = null;
            if (recorded != null) {
                restored = Models.getModel(recorded.provider(), recorded.modelId());
                if (restored != null && Credentials.resolve(restored.provider, agentDir) == null) {
                    restored = null;
                }
            }
            if (restored != null) {
                model = restored;
            } else {
                model = settings.resolveDefaultModel();
                if (recorded != null) {
                    modelFallbackMessage = "Could not restore model " + recorded.provider()
                            + "/" + recorded.modelId() + ". Using " + model.provider + "/" + model.id;
                }
            }
        }

        ThinkingLevel thinking = opts.thinkingLevel;
        if (thinking == null) {
            String configured = settings.defaultThinkingLevel();
            thinking = configured == null || configured.isBlank()
                    ? ThinkingLevel.MEDIUM : ThinkingLevel.fromWire(configured);
        }
        thinking = model.clampThinkingLevel(thinking);

        ModelRuntime modelRuntime = opts.modelRuntime != null
                ? opts.modelRuntime
                : ModelRuntime.forModel(model).withAgentDir(agentDir);
        if (opts.modelRuntime != null) {
            modelRuntime.setModel(model);
        }

        List<Runnable> closeHooks = new ArrayList<>();
        List<AgentTool> tools = resolveTools(opts, settings, cwd, agentDir, closeHooks);

        AgentSession.Options sessionOptions = new AgentSession.Options()
                .cwd(cwd)
                .model(model)
                .modelRuntime(modelRuntime)
                .settings(settings)
                .sessionManager(sessionManager)
                .agentDir(agentDir)
                .resourceLoader(resourceLoader)
                .scopedModels(opts.scopedModels)
                .promptPaths(opts.promptPaths)
                .tools(tools)
                .thinkingLevel(thinking)
                .sessionStartEvent(opts.sessionStartEvent)
                .closeHooks(closeHooks);
        AgentSession session = new AgentSession(sessionOptions);
        if (opts.systemPrompt != null) {
            session.setSystemPrompt(opts.systemPrompt);
        }
        if (opts.contextFiles != null) {
            session.setContextFiles(opts.contextFiles);
        }
        if (opts.skills != null) {
            session.setSkills(opts.skills);
        }
        return new CreateAgentSessionResult(session, resourceLoader.getExtensions(), modelFallbackMessage);
    }

    static Model resolveModelId(String modelId) {
        java.util.Optional<Model> found = Models.find(modelId);
        if (found.isPresent()) {
            return found.get();
        }
        for (Model candidate : Models.getAllModels()) {
            if (candidate.id.equals(modelId)) {
                return candidate;
            }
        }
        throw new IllegalArgumentException("Unknown model: " + modelId);
    }

    // ---- tools ----

    private static List<AgentTool> resolveTools(Options options, SettingsManager settings, Path cwd,
                                                Path agentDir, List<Runnable> closeHooks) {
        boolean hasModifiers = options.toolNames != null
                && options.toolNames.stream().anyMatch(Pi::isToolModifier);
        boolean hasPlain = options.toolNames != null
                && options.toolNames.stream().anyMatch(name -> !isToolModifier(name));
        if (hasModifiers && hasPlain) {
            throw new IllegalArgumentException(
                    "tools list cannot mix plain names with +name/-name modifiers");
        }
        if (hasModifiers) {
            for (String entry : options.toolNames) {
                String name = entry.substring(1);
                if (name.isBlank() || name.contains("*")) {
                    throw new IllegalArgumentException("Tool modifier must be an exact tool name: " + entry);
                }
            }
        }

        // Default tools: settings defaultTools or pi's default built-ins (read, bash, edit, write).
        List<String> defaults = new ArrayList<>();
        Object configuredDefaultTools = settings.get("defaultTools");
        if (configuredDefaultTools instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof String name) {
                    defaults.add(name);
                }
            }
        } else {
            defaults.addAll(Tools.CODING_TOOL_NAMES);
        }

        List<String> currentNames = new ArrayList<>();
        if (hasModifiers) {
            currentNames.addAll(defaults);
            for (String entry : options.toolNames) {
                String name = entry.substring(1);
                if (entry.startsWith("+")) {
                    if (!currentNames.contains(name)) {
                        currentNames.add(name);
                    }
                } else {
                    currentNames.remove(name);
                }
            }
        } else if (options.toolNames != null) {
            currentNames.addAll(options.toolNames);
        } else if ("all".equals(options.noTools) || "builtin".equals(options.noTools)) {
            // no built-in defaults enabled
        } else {
            currentNames.addAll(defaults);
        }

        Map<String, AgentTool> registry = new LinkedHashMap<>();
        List<String> builtinNames = new ArrayList<>(Tools.ALL_TOOL_NAMES);
        if ("all".equals(options.noTools) || "builtin".equals(options.noTools)) {
            // Built-in tools remain registered for explicit +name or named allowlist entries.
        }
        for (String name : builtinNames) {
            registry.put(name, Tools.createTool(name, cwd));
        }
        if (options.mcpEnabled) {
            welsione.pi.sdk.mcp.McpManager mcpManager = welsione.pi.sdk.mcp.McpManager.connectDefaults(agentDir, cwd);
            closeHooks.add(mcpManager::close);
            for (AgentTool tool : mcpManager.tools()) {
                registry.put(tool.name(), tool);
            }
        }
        if (options.customTools != null) {
            for (AgentTool tool : options.customTools) {
                registry.put(tool.name(), tool);
            }
        }

        List<AgentTool> selected = new ArrayList<>();
        boolean allowlist = options.toolNames != null && !hasModifiers && !options.toolNames.isEmpty();
        if (allowlist) {
            for (String pattern : options.toolNames) {
                Pattern compiled = wildcardPattern(pattern);
                for (AgentTool tool : registry.values()) {
                    if (compiled.matcher(tool.name()).matches() && !selected.contains(tool)) {
                        selected.add(tool);
                    }
                }
            }
        } else {
            for (String name : currentNames) {
                if (name.contains("*")) {
                    Pattern compiled = wildcardPattern(name);
                    for (AgentTool tool : registry.values()) {
                        if (compiled.matcher(tool.name()).matches() && !selected.contains(tool)) {
                            selected.add(tool);
                        }
                    }
                } else if (registry.containsKey(name) && !selected.contains(registry.get(name))) {
                    selected.add(registry.get(name));
                }
            }
            if (options.customTools != null && !"all".equals(options.noTools)) {
                for (AgentTool tool : options.customTools) {
                    if (!selected.contains(tool)) {
                        selected.add(tool);
                    }
                }
            }
        }
        if (options.excludeTools != null && !options.excludeTools.isEmpty()) {
            List<Pattern> excludes = options.excludeTools.stream().map(Pi::wildcardPattern).toList();
            selected.removeIf(tool -> excludes.stream().anyMatch(p -> p.matcher(tool.name()).matches()));
        }
        return selected;
    }

    private static boolean isToolModifier(String entry) {
        return entry != null && (entry.startsWith("+") || entry.startsWith("-")) && entry.length() > 1;
    }

    private static Pattern wildcardPattern(String pattern) {
        StringBuilder sb = new StringBuilder();
        for (char c : pattern.toCharArray()) {
            if (c == '*') {
                sb.append(".*");
            } else if ("\\.[]{}()+-^$|?".indexOf(c) >= 0) {
                sb.append('\\').append(c);
            } else {
                sb.append(c);
            }
        }
        return Pattern.compile(sb.toString());
    }

    // ---- services and runtime (pi's agent-session-services / agent-session-runtime) ----

    /** Options for creating cwd-bound services. */
    public static final class ServicesOptions {
        public Path cwd;
        public Path agentDir;
        public SettingsManager settingsManager;
        public ModelRuntime modelRuntime;
        public ResourceLoader resourceLoader;
        public DefaultResourceLoader.Options resourceLoaderOptions;

        public ServicesOptions cwd(Path value) { cwd = value; return this; }
        public ServicesOptions agentDir(Path value) { agentDir = value; return this; }
        public ServicesOptions settingsManager(SettingsManager value) { settingsManager = value; return this; }
        public ServicesOptions modelRuntime(ModelRuntime value) { modelRuntime = value; return this; }
        public ServicesOptions resourceLoader(ResourceLoader value) { resourceLoader = value; return this; }
        public ServicesOptions resourceLoaderOptions(DefaultResourceLoader.Options value) { resourceLoaderOptions = value; return this; }
    }

    /** Create cwd-bound services (settings, model runtime, resource loader). */
    public static AgentSessionServices createAgentSessionServices(ServicesOptions options) {
        ServicesOptions opts = options == null ? new ServicesOptions() : options;
        Path cwd = opts.cwd != null ? opts.cwd : Path.of(System.getProperty("user.dir"));
        Path agentDir = opts.agentDir != null ? opts.agentDir : Credentials.defaultAgentDir();
        Models.loadCustomModels(agentDir.resolve("models.json"));
        SettingsManager settings = opts.settingsManager != null ? opts.settingsManager
                : new SettingsManager(agentDir.resolve("settings.json"));
        ResourceLoader resourceLoader = opts.resourceLoader;
        if (resourceLoader == null) {
            DefaultResourceLoader.Options loaderOptions = opts.resourceLoaderOptions;
            if (loaderOptions == null) {
                loaderOptions = new DefaultResourceLoader.Options();
            }
            if (loaderOptions.cwd == null) loaderOptions.cwd = cwd;
            if (loaderOptions.agentDir == null) loaderOptions.agentDir = agentDir;
            if (loaderOptions.settingsManager == null) loaderOptions.settingsManager = settings;
            resourceLoader = new DefaultResourceLoader(loaderOptions);
        }
        ModelRuntime modelRuntime = opts.modelRuntime != null ? opts.modelRuntime
                : ModelRuntime.forModel(settings.resolveDefaultModel()).withAgentDir(agentDir);
        List<ResourceDiagnostic> diagnostics = new ArrayList<>();
        return new AgentSessionServices(cwd, agentDir, modelRuntime, settings, resourceLoader, diagnostics);
    }

    /** Options for creating a session from existing services. */
    public static final class FromServicesOptions {
        public AgentSessionServices services;
        public SessionManager sessionManager;
        public Model model;
        public ThinkingLevel thinkingLevel;
        public List<ScopedModel> scopedModels;
        public List<String> tools;
        public List<String> excludeTools;
        public String noTools;
        public List<AgentTool> customTools;

        public FromServicesOptions services(AgentSessionServices value) { services = value; return this; }
        public FromServicesOptions sessionManager(SessionManager value) { sessionManager = value; return this; }
        public FromServicesOptions model(Model value) { model = value; return this; }
        public FromServicesOptions thinkingLevel(ThinkingLevel value) { thinkingLevel = value; return this; }
        public FromServicesOptions scopedModels(List<ScopedModel> value) { scopedModels = value; return this; }
        public FromServicesOptions tools(List<String> value) { tools = value; return this; }
        public FromServicesOptions excludeTools(List<String> value) { excludeTools = value; return this; }
        public FromServicesOptions noTools(String value) { noTools = value; return this; }
        public FromServicesOptions customTools(List<AgentTool> value) { customTools = value; return this; }
    }

    /** Create a session from previously created services. */
    public static CreateAgentSessionResult createAgentSessionFromServices(FromServicesOptions options) {
        AgentSessionServices services = options.services;
        if (services == null) {
            throw new IllegalArgumentException("services is required");
        }
        SessionManager sessionManager = options.sessionManager != null
                ? options.sessionManager : SessionManager.create(services.cwd, services.agentDir);
        Options opts = new Options()
                .cwd(services.cwd)
                .agentDir(services.agentDir)
                .settings(services.settingsManager)
                .modelRuntime(services.modelRuntime)
                .resourceLoader(services.resourceLoader)
                .sessionManager(sessionManager);
        if (options.model != null) opts.model(options.model);
        if (options.thinkingLevel != null) opts.thinkingLevel(options.thinkingLevel);
        if (options.scopedModels != null) opts.scopedModels(options.scopedModels);
        if (options.tools != null) opts.toolNames(options.tools);
        if (options.excludeTools != null) opts.excludeTools(options.excludeTools);
        if (options.noTools != null) opts.noTools(options.noTools);
        if (options.customTools != null) opts.customTools(options.customTools);
        return createAgentSession(opts);
    }

    /** Options for creating an {@link AgentSessionRuntime}. */
    public static final class RuntimeOptions {
        public Path cwd;
        public Path agentDir;
        public SessionManager sessionManager;
        public Object sessionStartEvent;

        public RuntimeOptions cwd(Path value) { cwd = value; return this; }
        public RuntimeOptions agentDir(Path value) { agentDir = value; return this; }
        public RuntimeOptions sessionManager(SessionManager value) { sessionManager = value; return this; }
        public RuntimeOptions sessionStartEvent(Object value) { sessionStartEvent = value; return this; }
    }

    /** Create the initial AgentSessionRuntime from a factory and initial session target. */
    public static AgentSessionRuntime createAgentSessionRuntime(CreateAgentSessionRuntimeFactory factory,
                                                                RuntimeOptions options) {
        RuntimeOptions opts = options == null ? new RuntimeOptions() : options;
        Path cwd = opts.cwd != null ? opts.cwd : Path.of(System.getProperty("user.dir"));
        Path agentDir = opts.agentDir != null ? opts.agentDir : Credentials.defaultAgentDir();
        SessionManager sessionManager = opts.sessionManager != null
                ? opts.sessionManager : SessionManager.create(cwd, agentDir);
        CreateAgentSessionRuntimeResult result = factory.create(
                new CreateAgentSessionRuntimeFactory.Context(cwd, agentDir, sessionManager, opts.sessionStartEvent));
        return new AgentSessionRuntime(result.session, result.services, factory,
                result.diagnostics, result.modelFallbackMessage);
    }

    /** Open a session continuing a stored session file. */
    public static CreateAgentSessionResult openSession(Path sessionFile) {
        SessionManager sessionManager = SessionManager.open(sessionFile);
        return createAgentSession(new Options()
                .sessionManager(sessionManager)
                .cwd(sessionManagerCwd(sessionManager)));
    }

    private static Path sessionManagerCwd(SessionManager sessionManager) {
        for (welsione.pi.sdk.session.SessionEntry entry : sessionManager.getEntries()) {
            if (entry instanceof welsione.pi.sdk.session.SessionEntry.Header header && header.cwd != null) {
                return Path.of(header.cwd);
            }
        }
        return Path.of(System.getProperty("user.dir"));
    }
}
