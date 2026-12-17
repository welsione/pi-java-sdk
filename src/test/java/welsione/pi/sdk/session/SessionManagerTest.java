package welsione.pi.sdk.session;

import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.StopReason;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Session format tests: v3 JSONL round-trip, tree structure, context building,
 * and compaction summary markers.
 */
class SessionManagerTest {

    private static Message.UserMessage userMessage(String text) {
        return new Message.UserMessage(List.of(new Content.TextContent(text)), System.currentTimeMillis());
    }

    private static Message.AssistantMessage assistantMessage(String text) {
        Message.AssistantMessage message = new Message.AssistantMessage("anthropic-messages", "anthropic", "claude-test", System.currentTimeMillis());
        message.content = List.of(new Content.TextContent(text));
        message.stopReason = StopReason.STOP;
        return message;
    }

    @Test
    void inMemorySessionAppendsAndBuildsContext(@TempDir Path tempDir) {
        SessionManager manager = SessionManager.inMemory();
        manager.appendMessage(userMessage("hello"));
        manager.appendMessage(assistantMessage("hi there"));

        SessionManager.Projection projection = manager.buildSessionProjection();
        assertNotNull(projection);
        List<Message> messages = projection.messages();
        assertEquals(2, messages.size());
        assertTrue(messages.get(0) instanceof Message.UserMessage);
        assertTrue(messages.get(1) instanceof Message.AssistantMessage);
    }

    @Test
    void fileSessionRoundTripsJsonl(@TempDir Path tempDir) throws Exception {
        Path agentDir = tempDir.resolve("agent");
        SessionManager manager = SessionManager.create(tempDir, agentDir, "test-session");
        manager.appendMessage(userMessage("first"));
        manager.appendMessage(assistantMessage("second"));
        manager.appendModelChange("anthropic", "claude-test");

        Path sessionFile = manager.getSessionFile();
        assertTrue(Files.isRegularFile(sessionFile), "session file should exist");

        // Reopen and verify the tree survived the round-trip. (pi's getEntries() excludes the header.)
        SessionManager reopened = SessionManager.open(sessionFile);
        List<SessionEntry> entries = reopened.getEntries();
        assertEquals(3, entries.size());
        assertTrue(entries.get(0) instanceof SessionEntry.MessageEntry);
        assertTrue(entries.get(1) instanceof SessionEntry.MessageEntry);
        assertTrue(entries.get(2) instanceof SessionEntry.ModelChangeEntry);
        assertEquals("test-session", reopened.getSessionId());

        SessionManager.Projection projection = reopened.buildSessionProjection();
        assertEquals(2, projection.messages().size());
        assertEquals("anthropic", projection.model().provider());
        assertEquals("claude-test", projection.model().modelId());
    }

    @Test
    void entryTreeLinksParentAndChild(@TempDir Path tempDir) {
        SessionManager manager = SessionManager.inMemory();
        String userEntryId = manager.appendMessage(userMessage("hello"));
        String assistantEntryId = manager.appendMessage(assistantMessage("hi"));

        SessionEntry userEntry = manager.getEntry(userEntryId);
        SessionEntry assistantEntry = manager.getEntry(assistantEntryId);
        assertEquals(userEntryId, assistantEntry.parentId());
        assertEquals(assistantEntryId, manager.getLeafId());
    }

    @Test
    void contextEditDropsTargetFromContext(@TempDir Path tempDir) {
        SessionManager manager = SessionManager.inMemory();
        String firstId = manager.appendMessage(userMessage("keep me"));
        String droppedId = manager.appendMessage(userMessage("drop me"));
        manager.appendMessage(assistantMessage("response"));

        manager.appendContextEdit(droppedId, null);
        SessionManager.Projection projection = manager.buildSessionProjection();
        List<Message> messages = projection.messages();
        assertEquals(2, messages.size());
        assertTrue(welsione.pi.sdk.ai.Content.contentText(((Message.UserMessage) messages.get(0)).content).contains("keep me"));
    }

    @Test
    void compactionSummaryUsesPiMarkers(@TempDir Path tempDir) {
        SessionManager manager = SessionManager.inMemory();
        manager.appendMessage(userMessage("old conversation"));
        String summaryId = manager.appendCompaction("summary text", null, 100, null, null);
        manager.appendMessage(userMessage("new conversation"));

        SessionManager.Projection projection = manager.buildSessionProjection();
        // The compaction summary replaces the dropped history.
        boolean hasSummary = projection.messages().stream().anyMatch(m -> {
            if (m instanceof Message.UserMessage user) {
                String text = welsione.pi.sdk.ai.Content.contentText(user.content);
                return text.startsWith(SessionManager.COMPACTION_SUMMARY_PREFIX);
            }
            return false;
        });
        assertTrue(hasSummary, "compaction summary should be present with pi's prefix");
        assertNotNull(manager.getEntry(summaryId));
    }

    @Test
    void forkCreatesIndependentSession(@TempDir Path tempDir) {
        Path agentDir = tempDir.resolve("agent");
        SessionManager manager = SessionManager.create(tempDir, agentDir, "parent");
        manager.appendMessage(userMessage("hello"));

        SessionManager fork = manager.fork(agentDir);
        assertNotSame(manager.getSessionId(), fork.getSessionId());
        // The fork carries the parent's history.
        assertEquals(1, fork.buildSessionProjection().messages().size());
        fork.appendMessage(assistantMessage("forked"));
        assertEquals(2, fork.buildSessionProjection().messages().size());
        assertEquals(1, manager.buildSessionProjection().messages().size());
    }

    private static void assertNotSame(String a, String b) {
        assertFalse(a.equals(b), "expected different session ids");
    }
}