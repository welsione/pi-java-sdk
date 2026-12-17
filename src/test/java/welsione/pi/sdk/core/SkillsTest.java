package welsione.pi.sdk.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Skill discovery with YAML frontmatter (parsed by Jackson YAML / SnakeYAML).
 */
class SkillsTest {

    @Test
    void loadsYamlFrontmatterIncludingMultilineAndColon(@TempDir Path tempDir) throws Exception {
        Path skillDir = tempDir.resolve("skills/demo");
        Files.createDirectories(skillDir);
        Files.writeString(skillDir.resolve("SKILL.md"), """
                ---
                name: demo-skill
                description: >
                  Handles tasks with colons: and quotes "like this"
                  across lines.
                disable-model-invocation: false
                ---

                # Instructions
                Body text.
                """);

        List<Skills.Skill> skills = Skills.loadDefault(tempDir, null);
        assertEquals(1, skills.size());
        Skills.Skill skill = skills.get(0);
        assertEquals("demo-skill", skill.name);
        org.junit.jupiter.api.Assertions.assertNotNull(skill.sourceInfo);
        assertEquals(skill.filePath.toString(), skill.sourceInfo.path);
        assertEquals("synthetic", Skills.createSyntheticSourceInfo("/x/SKILL.md").source);
        assertTrue(skill.description.contains("Handles tasks with colons:"));
        assertTrue(skill.description.contains("across lines."));
        assertFalse(skill.disableModelInvocation);

        String prompt = Skills.formatForPrompt(skills, "read");
        assertTrue(prompt.contains("<available_skills>"));
        assertTrue(prompt.contains("<name>demo-skill</name>"));
    }

    @Test
    void hiddenInvocationSkillsAreExcludedFromPrompt(@TempDir Path tempDir) throws Exception {
        Path skillDir = tempDir.resolve("skills/hidden");
        Files.createDirectories(skillDir);
        Files.writeString(skillDir.resolve("SKILL.md"), """
                ---
                description: Hidden skill
                disable-model-invocation: true
                ---
                body
                """);
        List<Skills.Skill> skills = Skills.loadDefault(tempDir, null);
        assertEquals(1, skills.size());
        assertEquals("hidden", skills.get(0).name); // falls back to directory name
        assertTrue(skills.get(0).disableModelInvocation);
        String prompt = Skills.formatForPrompt(skills, "read");
        assertEquals("", prompt);
    }

    @Test
    void missingDescriptionSkipsSkill(@TempDir Path tempDir) throws Exception {
        Path skillDir = tempDir.resolve("skills/nodesc");
        Files.createDirectories(skillDir);
        Files.writeString(skillDir.resolve("SKILL.md"), """
                ---
                name: nodesc
                ---
                body
                """);
        assertEquals(0, Skills.loadDefault(tempDir, null).size());
    }
}
