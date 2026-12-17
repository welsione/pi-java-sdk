package welsione.pi.sdk.core;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Default resource discovery (skills, prompt templates, context files, system prompt). */
public final class DefaultResourceLoader implements ResourceLoader {

    /** Options aligned with pi's {@code DefaultResourceLoaderOptions}. */
    public static final class Options {
        public Path cwd;
        public Path agentDir;
        public SettingsManager settingsManager;
        public List<String> additionalExtensionPaths;
        public List<String> additionalSkillPaths;
        public List<String> additionalPromptTemplatePaths;
        public List<String> additionalThemePaths;
        public List<Object> extensionFactories;
        public boolean noExtensions;
        public List<String> disabledBuiltinExtensions;
        public boolean noSkills;
        public boolean noPromptTemplates;
        public boolean noThemes;
        public boolean noContextFiles;
        public String systemPrompt;
        public List<String> appendSystemPrompt;
        public java.util.function.UnaryOperator<LoadExtensionsResult> extensionsOverride;
        public java.util.function.UnaryOperator<SkillsResult> skillsOverride;
        public java.util.function.UnaryOperator<PromptsResult> promptsOverride;
        public java.util.function.UnaryOperator<ThemesResult> themesOverride;
        public java.util.function.UnaryOperator<AgentsFilesResult> agentsFilesOverride;
        public java.util.function.UnaryOperator<String> systemPromptOverride;
        public java.util.function.UnaryOperator<List<String>> appendSystemPromptOverride;

        public Options cwd(Path value) { cwd = value; return this; }
        public Options agentDir(Path value) { agentDir = value; return this; }
        public Options settingsManager(SettingsManager value) { settingsManager = value; return this; }
        public Options additionalSkillPaths(List<String> value) { additionalSkillPaths = value; return this; }
        public Options additionalExtensionPaths(List<String> value) { additionalExtensionPaths = value; return this; }
        public Options additionalPromptTemplatePaths(List<String> value) { additionalPromptTemplatePaths = value; return this; }
        public Options extensionFactories(List<Object> value) { extensionFactories = value; return this; }
        public Options noExtensions(boolean value) { noExtensions = value; return this; }
        public Options noSkills(boolean value) { noSkills = value; return this; }
        public Options noPromptTemplates(boolean value) { noPromptTemplates = value; return this; }
        public Options noThemes(boolean value) { noThemes = value; return this; }
        public Options noContextFiles(boolean value) { noContextFiles = value; return this; }
        public Options systemPrompt(String value) { systemPrompt = value; return this; }
        public Options appendSystemPrompt(List<String> value) { appendSystemPrompt = value; return this; }

        public Options extensionFactory(ExtensionFactory value) {
            if (extensionFactories == null) {
                extensionFactories = new ArrayList<>();
            }
            extensionFactories.add(value);
            return this;
        }
        public Options skillsOverride(java.util.function.UnaryOperator<ResourceLoader.SkillsResult> value) { skillsOverride = value; return this; }
        public Options promptsOverride(java.util.function.UnaryOperator<ResourceLoader.PromptsResult> value) { promptsOverride = value; return this; }
        public Options themesOverride(java.util.function.UnaryOperator<ResourceLoader.ThemesResult> value) { themesOverride = value; return this; }
        public Options agentsFilesOverride(java.util.function.UnaryOperator<ResourceLoader.AgentsFilesResult> value) { agentsFilesOverride = value; return this; }
        public Options systemPromptOverride(java.util.function.UnaryOperator<String> value) { systemPromptOverride = value; return this; }
        public Options appendSystemPromptOverride(java.util.function.UnaryOperator<List<String>> value) { appendSystemPromptOverride = value; return this; }

    }

    private final Path cwd;
    private final Path agentDir;
    private final SettingsManager settingsManager;
    private final List<String> additionalSkillPaths = new ArrayList<>();
    private final List<String> additionalExtensionPaths = new ArrayList<>();
    private final boolean noExtensions;
    private final List<String> additionalPromptTemplatePaths = new ArrayList<>();
    private final boolean noSkills;
    private final boolean noPromptTemplates;
    private final boolean noContextFiles;
    private final String systemPromptOverride;
    private final List<String> appendSystemPrompt;
    private final LoadExtensionsResult extensions = new LoadExtensionsResult();
    private final List<Object> extensionFactoryInputs = new ArrayList<>();

    private final java.util.function.UnaryOperator<SkillsResult> skillsOverride;
    private final java.util.function.UnaryOperator<PromptsResult> promptsOverride;
    private final java.util.function.UnaryOperator<ThemesResult> themesOverride;
    private final java.util.function.UnaryOperator<AgentsFilesResult> agentsFilesOverride;
    private final java.util.function.UnaryOperator<String> systemPromptOverrideFn;
    private final java.util.function.UnaryOperator<List<String>> appendSystemPromptOverrideFn;
    private List<Skills.Skill> skills = List.of();
    private List<PromptTemplates.PromptTemplate> prompts = List.of();
    private List<SystemPromptBuilder.ContextFile> agentsFiles = List.of();
    private List<ResourceDiagnostic> skillDiagnostics = List.of();
    private List<ResourceDiagnostic> promptDiagnostics = List.of();
    private List<ResourceDiagnostic> themeDiagnostics = List.of();

    public DefaultResourceLoader(Options options) {
        this.cwd = options.cwd != null ? options.cwd : Path.of(System.getProperty("user.dir"));
        this.agentDir = options.agentDir;
        this.settingsManager = options.settingsManager;
        this.noSkills = options.noSkills;
        this.noExtensions = options.noExtensions;
        this.noPromptTemplates = options.noPromptTemplates;
        this.noContextFiles = options.noContextFiles;
        this.systemPromptOverride = options.systemPrompt;
        this.appendSystemPrompt = options.appendSystemPrompt == null ? new ArrayList<>() : new ArrayList<>(options.appendSystemPrompt);
        this.skillsOverride = options.skillsOverride;
        this.promptsOverride = options.promptsOverride;
        this.themesOverride = options.themesOverride;
        this.agentsFilesOverride = options.agentsFilesOverride;
        this.systemPromptOverrideFn = options.systemPromptOverride;
        this.appendSystemPromptOverrideFn = options.appendSystemPromptOverride;
        if (options.additionalSkillPaths != null) {
            this.additionalSkillPaths.addAll(options.additionalSkillPaths);
        }
        if (options.additionalExtensionPaths != null) {
            this.additionalExtensionPaths.addAll(options.additionalExtensionPaths);
        }
        if (options.additionalPromptTemplatePaths != null) {
            this.additionalPromptTemplatePaths.addAll(options.additionalPromptTemplatePaths);
        }
        if (options.extensionFactories != null) {
            this.extensionFactoryInputs.addAll(options.extensionFactories);
        }
        reload();
    }

    private Path effectiveAgentDir() {
        if (agentDir != null) {
            return agentDir;
        }
        if (settingsManager != null) {
            Path file = settingsManager.settingsFile();
            if (file != null && file.getParent() != null) {
                return file.getParent();
            }
        }
        return SettingsManager.agentDir();
    }

    @Override
    public LoadExtensionsResult loadProjectTrustExtensions() {
        if (settingsManager != null) {
            settingsManager.setProjectTrusted(false);
            settingsManager.reload();
        }
        reload();
        return getExtensions();
    }

    @Override
    public void reload() {
        extensions.extensions.clear();
        extensions.jsExtensionPaths.clear();
        if (!noExtensions) {
            Path projectExtensions = cwd.resolve(".pi").resolve("extensions");
            if (Files.isDirectory(projectExtensions)) {
                extensions.jsExtensionPaths.add(projectExtensions.toString());
            }
            Path userExtensions = effectiveAgentDir().resolve("extensions");
            if (Files.isDirectory(userExtensions)) {
                extensions.jsExtensionPaths.add(userExtensions.toString());
            }
            for (String configured : additionalExtensionPaths) {
                Path p = Path.of(configured);
                Path resolved = p.isAbsolute() ? p : cwd.resolve(p);
                if (Files.exists(resolved)) {
                    extensions.jsExtensionPaths.add(resolved.toString());
                }
            }
        }
        for (Object factory : extensionFactoryInputs) {
            if (factory instanceof ExtensionFactory) {
                extensions.extensions.add(factory);
            } else {
                extensions.errors.add(new LoadExtensionsResult.ExtensionError(
                        String.valueOf(factory), "JS extension files are not executed by the Java SDK; use ExtensionFactory"));
            }
        }
        if (noSkills) {
            skills = List.of();
        } else {
            skills = Skills.loadFromPaths(effectiveAgentDir(), cwd, additionalSkillPaths, true);
        }
        if (skillsOverride != null) {
            SkillsResult overridden = skillsOverride.apply(new SkillsResult(List.copyOf(skills), skillDiagnostics));
            skills = overridden.skills() == null ? List.of() : overridden.skills();
            skillDiagnostics = overridden.diagnostics() == null ? List.of() : overridden.diagnostics();
        }
        if (noPromptTemplates) {
            prompts = List.of();
        } else {
            prompts = PromptTemplates.load(cwd, effectiveAgentDir(), additionalPromptTemplatePaths, true);
        }
        if (promptsOverride != null) {
            PromptsResult overridden = promptsOverride.apply(new PromptsResult(List.copyOf(prompts), promptDiagnostics));
            prompts = overridden.prompts() == null ? List.of() : overridden.prompts();
            promptDiagnostics = overridden.diagnostics() == null ? List.of() : overridden.diagnostics();
        }
        agentsFiles = noContextFiles ? List.of() : ContextFiles.load(cwd);
        if (agentsFilesOverride != null) {
            AgentsFilesResult overridden = agentsFilesOverride.apply(new AgentsFilesResult(List.copyOf(agentsFiles)));
            agentsFiles = overridden.agentsFiles() == null ? List.of() : overridden.agentsFiles();
        }
    }

    @Override
    public LoadExtensionsResult getExtensions() {
        return extensions;
    }

    @Override
    public SkillsResult getSkills() {
        return new SkillsResult(List.copyOf(skills), skillDiagnostics);
    }

    @Override
    public PromptsResult getPrompts() {
        return new PromptsResult(List.copyOf(prompts), promptDiagnostics);
    }

    @Override
    public ThemesResult getThemes() {
        return new ThemesResult(List.of(), themeDiagnostics);
    }

    @Override
    public AgentsFilesResult getAgentsFiles() {
        return new AgentsFilesResult(List.copyOf(agentsFiles));
    }

    @Override
    public String getSystemPrompt() {
        String base = systemPromptOverride;
        if (base == null) {
            Path systemFile = effectiveAgentDir().resolve("SYSTEM.md");
            if (Files.isRegularFile(systemFile)) {
                try {
                    base = Files.readString(systemFile, StandardCharsets.UTF_8);
                } catch (Exception ignored) {
                    // Unreadable system prompt file.
                }
            }
        }
        return systemPromptOverrideFn != null ? systemPromptOverrideFn.apply(base) : base;
    }

    @Override
    public SystemPromptSource getSystemPromptSource() {
        if (systemPromptOverride != null) {
            return null;
        }
        Path systemFile = effectiveAgentDir().resolve("SYSTEM.md");
        return Files.isRegularFile(systemFile) ? new SystemPromptSource(systemFile.toString()) : null;
    }

    @Override
    public List<String> getAppendSystemPrompt() {
        List<String> result = new ArrayList<>(appendSystemPrompt);
        Path appendFile = effectiveAgentDir().resolve("APPEND_SYSTEM.md");
        if (Files.isRegularFile(appendFile)) {
            try {
                result.add(Files.readString(appendFile, StandardCharsets.UTF_8));
            } catch (Exception ignored) {
                // Unreadable append file.
            }
        }
        return appendSystemPromptOverrideFn != null ? appendSystemPromptOverrideFn.apply(result) : result;
    }

    @Override
    public List<SystemPromptSource> getAppendSystemPromptSources() {
        Path appendFile = effectiveAgentDir().resolve("APPEND_SYSTEM.md");
        return Files.isRegularFile(appendFile) ? List.of(new SystemPromptSource(appendFile.toString())) : List.of();
    }

    @Override
    public void extendResources(ResourcePaths paths) {
        boolean changed = false;
        if (paths != null) {
            if (paths.skillPaths() != null && !paths.skillPaths().isEmpty()) {
                additionalSkillPaths.addAll(paths.skillPaths());
                changed = true;
            }
            if (paths.promptPaths() != null && !paths.promptPaths().isEmpty()) {
                additionalPromptTemplatePaths.addAll(paths.promptPaths());
                changed = true;
            }
        }
        if (changed) {
            reload();
        }
    }
}
