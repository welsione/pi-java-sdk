package welsione.pi.sdk.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Prompt template loading, argument parsing/substitution, and AgentSession expansion.
 */
class PromptTemplatesTest {

    @Test
    void parseCommandArgsHandlesQuotesAndEscapes() {
        assertEquals(List.of("a", "b c", "d"), PromptTemplates.parseCommandArgs("a \"b c\" d"));
        assertEquals(List.of(""), PromptTemplates.parseCommandArgs("\"\""));
        assertEquals(List.of("say \"hi\""), PromptTemplates.parseCommandArgs("\"say \\\"hi\\\"\""));
        assertEquals(List.of("it's"), PromptTemplates.parseCommandArgs("it's"));
        assertEquals(List.of("\"unclosed"), PromptTemplates.parseCommandArgs("\"unclosed"));
    }

    @Test
    void substituteArgsSupportsPositionalDefaultsAndSlices() {
        List<String> args = List.of("one", "two", "three");
        assertEquals("one-two-three", PromptTemplates.substituteArgs("$1-$2-$3", args));
        assertEquals("one two three", PromptTemplates.substituteArgs("$@", args));
        assertEquals("one two three", PromptTemplates.substituteArgs("$ARGUMENTS", args));
        assertEquals("fallback", PromptTemplates.substituteArgs("${2:-fallback}", List.of("one")));
        assertEquals("two three", PromptTemplates.substituteArgs("${@:2}", args));
        assertEquals("two three", PromptTemplates.substituteArgs("${@:2:2}", args));
        assertEquals("two", PromptTemplates.substituteArgs("$2", args));
        // Argument values containing placeholders are not recursively substituted.
        assertEquals("$2", PromptTemplates.substituteArgs("$1", List.of("$2")));
    }

    @Test
    void loadsAndExpandsTemplateFromProjectDir(@TempDir Path tempDir) throws Exception {
        Path prompts = tempDir.resolve(".pi/prompts");
        Files.createDirectories(prompts);
        Files.writeString(prompts.resolve("review.md"), """
                ---
                description: Review a file
                argument-hint: <path>
                ---
                Please review $1 with focus on ${2:-correctness}.
                """);
        List<PromptTemplates.PromptTemplate> templates = PromptTemplates.load(
                tempDir, tempDir.resolve("agent"), List.of(), true);
        assertEquals(1, templates.size());
        assertEquals("review", templates.get(0).name());
        assertEquals("Review a file", templates.get(0).description());
        assertEquals("<path>", templates.get(0).argumentHint());

        String expanded = PromptTemplates.expand("/review src/App.java", templates);
        assertEquals("Please review src/App.java with focus on correctness.",
                expanded.strip());
        // Unknown templates stay unchanged.
        assertEquals("/unknown x", PromptTemplates.expand("/unknown x", templates));
        assertTrue(PromptTemplates.expand("plain text", templates).equals("plain text"));
    }
}
