package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.StopReason;
import welsione.pi.sdk.ai.Usage;
import welsione.pi.sdk.session.SessionEntry;
import welsione.pi.sdk.session.SessionManager;
import welsione.pi.sdk.tools.EditDiff;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Public helper exports: EditDiff, Config, compaction/trust helpers. */
class SdkExportsTest {

    @Test
    void editDiffHelpersProduceDiffAndPatch() {
        String diff = EditDiff.generateDiffString("a\nb\n", "a\nB\n");
        assertTrue(diff.contains("- b"));
        assertTrue(diff.contains("+ B"));
        String patch = EditDiff.generateUnifiedPatch("f.txt", "a\nb\n", "a\nB\n");
        assertTrue(patch.startsWith("--- a/f.txt"));
        assertTrue(patch.contains("+++ b/f.txt"));
    }

    @Test
    void configConstants() {
        assertEquals(".pi", Config.CONFIG_DIR_NAME);
        assertNotNull(Config.getAgentDir());
        assertNotNull(Config.getPackageDir());
    }

    @Test
    void compactionHelpersOnEntries() {
        SessionManager manager = SessionManager.inMemory();
        String u1 = manager.appendMessage(new Message.UserMessage(
                List.of(new Content.TextContent("one")), System.currentTimeMillis()));
        Message.AssistantMessage assistant = new Message.AssistantMessage("a", "p", "m", System.currentTimeMillis());
        assistant.content = List.of(new Content.TextContent("reply"));
        assistant.stopReason = StopReason.STOP;
        assistant.usage = new Usage(10, 5, 1, 0);
        String a1 = manager.appendMessage(assistant);
        String u2 = manager.appendMessage(new Message.UserMessage(
                List.of(new Content.TextContent("two")), System.currentTimeMillis()));

        List<SessionEntry> entries = manager.getEntries();
        assertEquals(entries.size() - 1, Compaction.findTurnStartIndex(entries, entries.size() - 1, 0));
        Usage usage = Compaction.getLastAssistantUsage(entries);
        assertNotNull(usage);
        assertEquals(10, usage.input);
        Compaction.BranchCollection collection = Compaction.collectEntriesForBranchSummary(manager, u2, a1);
        assertEquals(a1, collection.commonAncestorId());
        assertEquals(1, collection.entries().size());
        assertEquals(u2, collection.entries().get(0).id());
    }

    @Test
    void frontmatterAndImageMimeHelpers() {
        Frontmatter.Parsed parsed = Frontmatter.parse("---\nname: demo\n---\nbody text\n");
        assertEquals("demo", parsed.frontmatter().path("name").asText());
        assertEquals("body text\n", parsed.body());
        assertEquals("plain", Frontmatter.strip("plain"));
        assertEquals("image/png", ImageMime.detectSupportedImageMimeTypeFromPath("a/b/c.PNG"));
        assertEquals("image/jpeg", ImageMime.detectSupportedImageMimeTypeFromPath("x.jpg"));
        assertEquals(null, ImageMime.detectSupportedImageMimeTypeFromPath("x.txt"));
    }

    @Test
    void toolDefinitionsAndSessionParseHelpers(@TempDir Path tempDir) throws Exception {
        assertEquals("read", welsione.pi.sdk.tools.Tools.readToolDefinition().name);
        assertEquals("edit", welsione.pi.sdk.tools.Tools.definition("edit").name);
        assertTrue(welsione.pi.sdk.tools.Tools.lsToolDefinition().parameters.has("properties"));

        SessionManager manager = SessionManager.create(tempDir.resolve("cwd"), tempDir.resolve("agent"));
        manager.appendMessage(new Message.UserMessage(List.of(new Content.TextContent("hello")), System.currentTimeMillis()));
        String jsonl = manager.exportJsonl();
        List<SessionEntry> parsed = SessionManager.parseSessionEntries(jsonl);
        assertFalse(parsed.isEmpty());
        assertTrue(parsed.get(0) instanceof SessionEntry.Header);
    }

    @Test
    void trustStoreHelpers(@TempDir Path tempDir) {
        Path project = tempDir.resolve("a/b");
        assertEquals(tempDir.resolve("a").toAbsolutePath().normalize(),
                ProjectTrustStore.getProjectTrustParentPath(project));
        assertFalse(ProjectTrustStore.getProjectTrustOptions(project, false).isEmpty());
    }
}
