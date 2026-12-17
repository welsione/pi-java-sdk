package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.Message;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * System prompt construction, ported from pi's {@code core/system-prompt.js}.
 *
 * <p>The prompt is a set of named sections: {@code preamble} is untagged text; every other
 * section is wrapped in a tag of the same name so the model can match later updates to it.
 * These become {@code SystemMessage.sections} in the transcript.</p>
 */
public final class SystemPromptBuilder {

    /** Inputs for building the prompt sections. */
    public static final class Options {
        /** Custom system prompt (replaces the default preamble and tool/rule sections). */
        public String customPrompt;
        /** Exact full prompt replacement (opaque; lives in content with no sections). */
        public String forceSystemPrompt;
        /** Tools to include in the prompt. Default: read, bash, edit, write. */
        public List<String> selectedTools;
        /** One-line tool snippets keyed by tool name. */
        public Map<String, String> toolSnippets;
        /** Guideline bullets contributed by each tool, keyed by tool name. */
        public Map<String, List<String>> toolGuidelines;
        /** Additional guideline bullets appended to the default rules. */
        public List<String> promptGuidelines;
        /** Text appended from user configuration before project context, skills, and cwd. */
        public String appendSystemPrompt;
        /** Additional XML-wrapped prompt sections keyed by tag name. */
        public Map<String, String> sections;
        /** Model the prompt is sent to, rendered as the {@code model} section. */
        public welsione.pi.sdk.ai.Model model;
        /** Working directory. */
        public java.nio.file.Path cwd;
        /** Pre-loaded context files. */
        public List<ContextFile> contextFiles;
        /** Pre-loaded skills. */
        public List<Skills.Skill> skills;

        public Options cwd(java.nio.file.Path value) {
            cwd = value;
            return this;
        }

        public Options customPrompt(String value) {
            customPrompt = value;
            return this;
        }

        public Options selectedTools(List<String> value) {
            selectedTools = value;
            return this;
        }

        public Options appendSystemPrompt(String value) {
            appendSystemPrompt = value;
            return this;
        }

        public Options contextFiles(List<ContextFile> value) {
            contextFiles = value;
            return this;
        }

        public Options skills(List<Skills.Skill> value) {
            skills = value;
            return this;
        }

        public Options model(welsione.pi.sdk.ai.Model value) {
            model = value;
            return this;
        }

        public Options section(String name, String content) {
            if (sections == null) {
                sections = new LinkedHashMap<>();
            }
            sections.put(name, content);
            return this;
        }

        public Options toolGuideline(String toolName, List<String> guidelines) {
            if (toolGuidelines == null) {
                toolGuidelines = new LinkedHashMap<>();
            }
            toolGuidelines.put(toolName, guidelines);
            return this;
        }

        public Options toolSnippet(String toolName, String snippet) {
            if (toolSnippets == null) {
                toolSnippets = new LinkedHashMap<>();
            }
            toolSnippets.put(toolName, snippet);
            return this;
        }
    }

    /** A project context file (path plus content). */
    public record ContextFile(String path, String content) {
    }

    private SystemPromptBuilder() {
    }

    /** Build the ordered, independently replaceable sections of the structured system prompt. */
    public static Map<String, String> buildSections(Options input) {
        List<String> selectedTools = input.selectedTools != null ? input.selectedTools
                : List.of("read", "bash", "edit", "write");
        Map<String, String> toolSnippets = input.toolSnippets != null ? input.toolSnippets : Map.of();
        Map<String, List<String>> toolGuidelines = input.toolGuidelines != null ? input.toolGuidelines : Map.of();
        List<String> promptGuidelines = input.promptGuidelines != null ? input.promptGuidelines : List.of();
        String appendSystemPrompt = input.appendSystemPrompt != null ? input.appendSystemPrompt : "";
        List<ContextFile> contextFiles = input.contextFiles != null ? input.contextFiles : List.of();
        List<Skills.Skill> skills = input.skills != null ? input.skills : List.of();

        Map<String, String> promptSections = new LinkedHashMap<>();
        if (input.customPrompt != null && !input.customPrompt.isEmpty()) {
            promptSections.put("preamble", input.customPrompt);
        } else {
            promptSections.put("preamble",
                    "You are a coding assistant running inside pi-java-sdk, a Java port of the pi coding agent. "
                            + "Help users inspect files, run commands, and modify code.");
            List<String> visibleTools = selectedTools.stream().filter(toolSnippets::containsKey).toList();
            String tools = visibleTools.isEmpty() ? "(none)"
                    : visibleTools.stream().map(name -> "- " + name + ": " + toolSnippets.get(name)).reduce((a, b) -> a + "\n" + b).orElse("(none)");
            promptSections.put("tools", tools + "\n\nAdditional tools may be available.");
            promptSections.put("rules", buildRules(selectedTools, toolGuidelines, promptGuidelines));
        }
        if (!appendSystemPrompt.isEmpty()) {
            promptSections.put("addendum", appendSystemPrompt);
        }
        if (!contextFiles.isEmpty()) {
            promptSections.put("project_context", renderProjectContext(contextFiles));
        }
        boolean canReadSkillFiles = selectedTools.contains("read") || selectedTools.contains("bash");
        if (canReadSkillFiles && !skills.isEmpty()) {
            String skillsPrompt = Skills.formatForPrompt(skills, selectedTools.contains("read") ? "read" : "bash");
            if (!skillsPrompt.isBlank()) {
                promptSections.put("skills", skillsPrompt.strip());
            }
        }
        if (input.model != null) {
            promptSections.put("model", renderModel(input.model));
        }
        promptSections.put("cwd", (input.cwd == null ? "" : input.cwd.toString()).replace('\\', '/'));
        if (input.sections != null) {
            for (Map.Entry<String, String> entry : input.sections.entrySet()) {
                if (entry.getValue() != null && !entry.getValue().isEmpty()) {
                    promptSections.put(entry.getKey(), entry.getValue());
                }
            }
        }

        Map<String, String> sections = new LinkedHashMap<>();
        sections.put("preamble", promptSections.get("preamble"));
        for (Map.Entry<String, String> entry : promptSections.entrySet()) {
            if (!entry.getKey().equals("preamble")) {
                sections.put(entry.getKey(), "<" + entry.getKey() + ">\n" + entry.getValue() + "\n</" + entry.getKey() + ">");
            }
        }
        return sections;
    }

    /**
     * The complete prompt state: a forced prompt is opaque and lives in content with no
     * sections; otherwise content is empty and the structured sections carry the prompt.
     */
    public static Message.SystemMessage buildState(Options input) {
        Message.SystemMessage message = new Message.SystemMessage("", 0);
        if (input.forceSystemPrompt != null) {
            message.content = input.forceSystemPrompt;
            return message;
        }
        message.content = "";
        message.sections = buildSections(input);
        return message;
    }

    /** Build the system prompt text, rendered exactly as the transcript's system message replays it. */
    public static String build(Options input) {
        return welsione.pi.sdk.ai.Transcript.getSystemMessageText(buildState(input));
    }

    /**
     * Diff the sections the model currently has against the desired ones. Returns a
     * {@code SystemMessage.sections} patch, or {@code null} when nothing changed.
     */
    public static Map<String, String> diffSections(Map<String, String> previous, Map<String, String> current) {
        Map<String, String> patch = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : current.entrySet()) {
            if (!java.util.Objects.equals(previous.get(entry.getKey()), entry.getValue())) {
                patch.put(entry.getKey(), entry.getValue());
            }
        }
        for (String name : previous.keySet()) {
            if (!current.containsKey(name)) {
                patch.put(name, null);
            }
        }
        return patch.isEmpty() ? null : patch;
    }

    private static String renderProjectContext(List<ContextFile> contextFiles) {
        List<String> parts = new ArrayList<>();
        parts.add("Project-specific instructions and guidelines:");
        for (ContextFile file : contextFiles) {
            parts.add("<project_instructions path=\"" + file.path() + "\">\n" + file.content() + "\n</project_instructions>");
        }
        return String.join("\n\n", parts);
    }

    private static String buildRules(List<String> selectedTools, Map<String, List<String>> toolGuidelines,
                                     List<String> promptGuidelines) {
        List<String> rules = new ArrayList<>();
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        for (String name : selectedTools) {
            for (String rule : toolGuidelines.getOrDefault(name, List.of())) {
                addRule(rules, seen, rule);
            }
        }
        for (String rule : promptGuidelines) {
            addRule(rules, seen, rule);
        }
        addRule(rules, seen, "Be concise in your responses");
        addRule(rules, seen, "Show file paths clearly when working with files");
        return rules.stream().map(rule -> "- " + rule).reduce((a, b) -> a + "\n" + b).orElse("");
    }

    private static void addRule(List<String> rules, java.util.Set<String> seen, String rule) {
        String normalized = rule.trim();
        if (normalized.isEmpty() || seen.contains(normalized)) {
            return;
        }
        seen.add(normalized);
        rules.add(normalized);
    }

    private static String renderModel(welsione.pi.sdk.ai.Model model) {
        String details = java.util.Objects.equals(model.name, model.id)
                ? "provider: " + model.provider
                : "id: " + model.id + ", provider: " + model.provider;
        return "You are powered by the model " + model.name + " (" + details + ").";
    }
}