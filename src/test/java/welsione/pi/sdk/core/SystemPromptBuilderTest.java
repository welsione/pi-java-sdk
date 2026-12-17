package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Model;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * System prompt construction tests: section order, tool snippets, rules, custom prompts,
 * and section diffing.
 */
class SystemPromptBuilderTest {

    private static SystemPromptBuilder.Options baseOptions() {
        SystemPromptBuilder.Options options = new SystemPromptBuilder.Options();
        options.cwd = java.nio.file.Path.of("/workspace/project");
        Model model = new Model();
        model.id = "claude-test";
        model.name = "Claude Test";
        model.provider = "anthropic";
        options.model = model;
        options.selectedTools = List.of("read", "bash", "edit", "write");
        options.toolSnippet("read", "Read file contents");
        options.toolSnippet("bash", "Execute bash commands");
        options.toolSnippet("edit", "Make precise file edits");
        options.toolSnippet("write", "Create or overwrite files");
        return options;
    }

    @Test
    void sectionsAreOrderedAndTagged() {
        Map<String, String> sections = SystemPromptBuilder.buildSections(baseOptions());
        List<String> keys = List.copyOf(sections.keySet());
        assertEquals("preamble", keys.get(0));
        assertTrue(keys.contains("tools"));
        assertTrue(keys.contains("rules"));
        assertTrue(keys.contains("model"));
        assertEquals(keys.size() - 1, keys.indexOf("cwd"), "cwd should be last built-in section");
        // Non-preamble sections are XML-tagged.
        assertTrue(sections.get("tools").startsWith("<tools>"));
        assertTrue(sections.get("tools").endsWith("</tools>"));
        assertTrue(sections.get("rules").startsWith("<rules>"));
    }

    @Test
    void toolsSectionListsSelectedTools() {
        Map<String, String> sections = SystemPromptBuilder.buildSections(baseOptions());
        String tools = sections.get("tools");
        assertTrue(tools.contains("- read: Read file contents"));
        assertTrue(tools.contains("- bash: Execute bash commands"));
        assertTrue(tools.contains("- edit: Make precise file edits"));
        assertTrue(tools.contains("- write: Create or overwrite files"));
    }

    @Test
    void customPromptReplacesPreambleAndRules() {
        SystemPromptBuilder.Options options = baseOptions();
        options.customPrompt = "You are a pirate.";
        Map<String, String> sections = SystemPromptBuilder.buildSections(options);
        assertEquals("You are a pirate.", sections.get("preamble"));
        assertFalse(sections.containsKey("rules"));
        assertFalse(sections.containsKey("tools"));
    }

    @Test
    void contextFilesAndSkillsAreIncluded() {
        SystemPromptBuilder.Options options = baseOptions();
        options.contextFiles = List.of(new SystemPromptBuilder.ContextFile("/workspace/project/AGENTS.md", "Be nice."));
        options.skills = List.of(new Skills.Skill("demo", "A demo skill",
                java.nio.file.Path.of("/skills/demo/SKILL.md"), java.nio.file.Path.of("/skills/demo"), false));
        Map<String, String> sections = SystemPromptBuilder.buildSections(options);
        assertTrue(sections.get("project_context").contains("Be nice."));
        assertTrue(sections.get("project_context").contains("AGENTS.md"));
        assertTrue(sections.get("skills").contains("<available_skills>"));
        assertTrue(sections.get("skills").contains("<name>demo</name>"));
        assertTrue(sections.get("skills").contains("A demo skill"));
    }

    @Test
    void appendSystemPromptBecomesAddendum() {
        SystemPromptBuilder.Options options = baseOptions();
        options.appendSystemPrompt("Always answer in French.");
        Map<String, String> sections = SystemPromptBuilder.buildSections(options);
        assertTrue(sections.get("addendum").contains("Always answer in French."));
    }

    @Test
    void modelSectionNamesTheModel() {
        Map<String, String> sections = SystemPromptBuilder.buildSections(baseOptions());
        assertTrue(sections.get("model").contains("Claude Test"));
        assertTrue(sections.get("model").contains("claude-test"));
    }

    @Test
    void forceSystemPromptIsOpaque() {
        SystemPromptBuilder.Options options = baseOptions();
        options.forceSystemPrompt = "completely custom prompt";
        Message.SystemMessage state = SystemPromptBuilder.buildState(options);
        assertEquals("completely custom prompt", state.content);
        assertNull(state.sections);
    }

    @Test
    void diffSectionsDetectsChanges() {
        Map<String, String> previous = new LinkedHashMap<>();
        previous.put("preamble", "old");
        previous.put("tools", "same");
        Map<String, String> current = new LinkedHashMap<>();
        current.put("preamble", "new");
        current.put("tools", "same");
        Map<String, String> patch = SystemPromptBuilder.diffSections(previous, current);
        assertNotNull(patch);
        assertEquals("new", patch.get("preamble"));
        assertFalse(patch.containsKey("tools"));

        assertNull(SystemPromptBuilder.diffSections(current, new LinkedHashMap<>(current)));
    }

    @Test
    void removedSectionIsNulledInPatch() {
        Map<String, String> previous = new LinkedHashMap<>();
        previous.put("preamble", "old");
        previous.put("skills", "gone soon");
        Map<String, String> current = new LinkedHashMap<>();
        current.put("preamble", "old");
        Map<String, String> patch = SystemPromptBuilder.diffSections(previous, current);
        assertNotNull(patch);
        assertTrue(patch.containsKey("skills"));
        assertNull(patch.get("skills"));
    }
}