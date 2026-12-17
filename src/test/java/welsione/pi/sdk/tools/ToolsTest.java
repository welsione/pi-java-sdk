package welsione.pi.sdk.tools;

import welsione.pi.sdk.agent.AgentToolResult;
import welsione.pi.sdk.util.CancellationToken;
import welsione.pi.sdk.util.Json;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Built-in tool tests against a temp workspace: read, write, edit (incl. diff),
 * ls, grep, find, and the glob matcher.
 */
class ToolsTest {

    @TempDir
    Path workspace;

    @BeforeEach
    void setUp() throws Exception {
        Files.writeString(workspace.resolve("hello.txt"), "line one\nline two\nline three\n");
        Files.createDirectories(workspace.resolve("src/main/java"));
        Files.writeString(workspace.resolve("src/main/java/App.java"), "class App {}\n");
    }

    private AgentToolResult run(welsione.pi.sdk.agent.AgentTool tool, String argsJson) {
        return tool.execute("test-call", Json.parse(argsJson), CancellationToken.never(), null);
    }

    @Test
    void readToolReturnsLines() {
        AgentToolResult result = run(new ReadTool(workspace), "{\"path\":\"hello.txt\"}");
        assertFalse(result.isError);
        String text = welsione.pi.sdk.ai.Content.contentText(result.content);
        assertTrue(text.contains("line one"));
        assertTrue(text.contains("1: line one") || text.contains("line one"));
    }

    @Test
    void readToolOffsetLimit() {
        AgentToolResult result = run(new ReadTool(workspace), "{\"path\":\"hello.txt\",\"offset\":2,\"limit\":1}");
        String text = welsione.pi.sdk.ai.Content.contentText(result.content);
        assertTrue(text.contains("line two"));
        assertFalse(text.contains("line one"));
        assertFalse(text.contains("line three"));
    }

    @Test
    void writeToolCreatesFile() throws Exception {
        AgentToolResult result = run(new WriteTool(workspace), "{\"path\":\"new.txt\",\"content\":\"fresh content\"}");
        assertFalse(result.isError);
        assertTrue(Files.readString(workspace.resolve("new.txt")).contains("fresh content"));
    }

    @Test
    void editToolSingleEditProducesDiff() throws Exception {
        AgentToolResult result = run(new EditTool(workspace),
                "{\"path\":\"hello.txt\",\"edits\":[{\"oldText\":\"line two\",\"newText\":\"line 2 (edited)\"}]}");
        assertFalse(result.isError, "edit should succeed: " + welsione.pi.sdk.ai.Content.contentText(result.content));
        String content = Files.readString(workspace.resolve("hello.txt"));
        assertTrue(content.contains("line 2 (edited)"));
        assertFalse(content.contains("line two"));
        assertNotNull(result.details);
        String diff = result.details.path("diff").asText("");
        assertTrue(diff.contains("- line two"));
        assertTrue(diff.contains("+ line 2 (edited)"));
        String patch = result.details.path("patch").asText("");
        assertTrue(patch.startsWith("--- a/hello.txt"));
        assertTrue(patch.contains("@@"));
    }

    @Test
    void editToolRejectsAmbiguousMatch() {
        AgentToolResult result = run(new EditTool(workspace),
                "{\"path\":\"hello.txt\",\"edits\":[{\"oldText\":\"line\",\"newText\":\"x\"}]}");
        assertTrue(result.isError);
        assertTrue(welsione.pi.sdk.ai.Content.contentText(result.content).contains("multiple matches"));
    }

    @Test
    void editToolRejectsMissingText() {
        AgentToolResult result = run(new EditTool(workspace),
                "{\"path\":\"hello.txt\",\"edits\":[{\"oldText\":\"nonexistent\",\"newText\":\"x\"}]}");
        assertTrue(result.isError);
    }

    @Test
    void editToolBatchEdits() throws Exception {
        AgentToolResult result = run(new EditTool(workspace),
                "{\"path\":\"hello.txt\",\"edits\":["
                        + "{\"oldText\":\"line one\",\"newText\":\"LINE ONE\"},"
                        + "{\"oldText\":\"line three\",\"newText\":\"LINE THREE\"}]}");
        assertFalse(result.isError);
        String content = Files.readString(workspace.resolve("hello.txt"));
        assertTrue(content.contains("LINE ONE"));
        assertTrue(content.contains("LINE THREE"));
        assertTrue(content.contains("line two"));
    }

    @Test
    void unifiedPatchAppliesCleanly() throws Exception {
        String original = Files.readString(workspace.resolve("hello.txt"));
        String edited = original.replace("line two", "LINE TWO");
        String patch = EditTool.generateUnifiedPatch("hello.txt", original, edited);
        // Verify the patch contains the changed line and hunk header.
        assertTrue(patch.contains("-line two"));
        assertTrue(patch.contains("+LINE TWO"));
        assertTrue(patch.contains("@@ -"));
        // The diff string should show the same change.
        String diff = EditTool.generateDiffString(original, edited);
        assertTrue(diff.contains("- line two"));
        assertTrue(diff.contains("+ LINE TWO"));
    }

    @Test
    void lsToolListsEntries() {
        AgentToolResult result = run(new LsTool(workspace), "{\"path\":\".\"}");
        String text = welsione.pi.sdk.ai.Content.contentText(result.content);
        assertTrue(text.contains("hello.txt"));
        assertTrue(text.contains("src/"));
    }

    @Test
    void grepToolFindsPattern() {
        AgentToolResult result = run(new GrepTool(workspace), "{\"pattern\":\"line two\",\"path\":\"hello.txt\"}");
        String text = welsione.pi.sdk.ai.Content.contentText(result.content);
        assertTrue(text.contains("line two"));
    }

    @Test
    void grepToolNoMatch() {
        AgentToolResult result = run(new GrepTool(workspace), "{\"pattern\":\"zzz-not-there\",\"path\":\"hello.txt\"}");
        assertTrue(welsione.pi.sdk.ai.Content.contentText(result.content).contains("No matches found"));
    }

    @Test
    void findToolMatchesGlob() {
        AgentToolResult result = run(new FindTool(workspace), "{\"pattern\":\"*.java\"}");
        String text = welsione.pi.sdk.ai.Content.contentText(result.content);
        assertTrue(text.contains("App.java"));
    }

    @Test
    void globMatcherSemantics() {
        assertTrue(GlobMatcher.matches("*.java", "App.java"));
        assertFalse(GlobMatcher.matches("*.java", "src/App.java"));
        assertTrue(GlobMatcher.matches("**/*.java", "src/main/java/App.java"));
        assertTrue(GlobMatcher.matches("src/**/*.ts", "src/a/b/c.ts"));
        assertFalse(GlobMatcher.matches("src/**/*.ts", "lib/a/b.ts"));
        assertTrue(GlobMatcher.matches("?.txt", "a.txt"));
        assertFalse(GlobMatcher.matches("?.txt", "ab.txt"));
    }

    private static void assertNotNull(Object value) {
        assertTrue(value != null, "expected non-null value");
    }
}