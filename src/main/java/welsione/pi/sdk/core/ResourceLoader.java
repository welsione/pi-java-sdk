package welsione.pi.sdk.core;

import java.util.List;

/** Resource loader interface aligned with pi's SDK {@code ResourceLoader}. */
public interface ResourceLoader {

    record SkillsResult(List<Skills.Skill> skills, List<ResourceDiagnostic> diagnostics) {
    }

    record PromptsResult(List<PromptTemplates.PromptTemplate> prompts, List<ResourceDiagnostic> diagnostics) {
    }

    record AgentsFilesResult(List<SystemPromptBuilder.ContextFile> agentsFiles) {
    }

    record ThemesResult(List<Object> themes, List<ResourceDiagnostic> diagnostics) {
    }

    record SystemPromptSource(String path) {
    }

    record ResourcePaths(List<String> skillPaths, List<String> promptPaths) {
        public ResourcePaths {
            skillPaths = skillPaths == null ? List.of() : List.copyOf(skillPaths);
            promptPaths = promptPaths == null ? List.of() : List.copyOf(promptPaths);
        }
    }

    LoadExtensionsResult getExtensions();

    SkillsResult getSkills();

    PromptsResult getPrompts();

    ThemesResult getThemes();

    AgentsFilesResult getAgentsFiles();

    String getSystemPrompt();

    SystemPromptSource getSystemPromptSource();

    List<String> getAppendSystemPrompt();

    List<SystemPromptSource> getAppendSystemPromptSources();

    void extendResources(ResourcePaths paths);

    void reload();

    /** Load extensions under untrusted-project bootstrap rules (pi's {@code loadProjectTrustExtensions}). */
    default LoadExtensionsResult loadProjectTrustExtensions() {
        reload();
        return getExtensions();
    }
}
