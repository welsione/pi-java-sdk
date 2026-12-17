package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.session.SessionEntry;
import welsione.pi.sdk.session.SessionManager;
import welsione.pi.sdk.session.SessionEntry.CompactionEntry;
import welsione.pi.sdk.tools.Truncate;
import welsione.pi.sdk.tools.TruncationOptions;
import welsione.pi.sdk.util.Json;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CoreExportsTest {
    @Test
    void truncateOptionsAndLineHelpers() {
        TruncationOptions options = new TruncationOptions().maxLines(2).maxBytes(1000);
        Truncate.TruncationResult head = Truncate.truncateHead("a\nb\nc", options);
        assertTrue(head.truncated);
        assertEquals("a\nb", head.content);
        assertEquals(3, head.totalLines);
        assertEquals(5, head.totalBytes);
        assertEquals(2, head.maxLines);
        assertEquals(1000, head.maxBytes);
        assertEquals("a\nb", Truncate.truncateHead("a\nb", options).content);
        Truncate.TruncationResult tail = Truncate.truncateTail("a\nb\nc", options);
        assertEquals("b\nc", tail.content);
        assertTrue(tail.truncated);

        Truncate.LineTruncation notTruncated = Truncate.truncateLine("short line", 20);
        assertFalse(notTruncated.wasTruncated());
        assertEquals("short line", notTruncated.text());
        Truncate.LineTruncation truncated = Truncate.truncateLine("abcdefghij", 4);
        assertTrue(truncated.wasTruncated());
        assertEquals("abcd... [truncated]", truncated.text());
        assertTrue(Truncate.truncateLine("x".repeat(600)).wasTruncated());
        assertEquals("ab", Truncate.sliceHead("abc", 2));
        assertEquals("bc", Truncate.sliceTail("abc", 2));
        assertEquals("", Truncate.sliceTail("abc", 0));
        assertEquals(500, Truncate.GREP_MAX_LINE_LENGTH);
        assertEquals("1.0KB", Truncate.formatSize(1024));
    }

    @Test
    void compactionCutPointsAndBranchPreparation() {
        SessionEntry.MessageEntry user1 = new SessionEntry.MessageEntry();
        user1.id = "u1"; user1.timestamp = "2026-01-01T00:00:00.000Z";
        user1.message = new Message.UserMessage(List.of(new Content.TextContent("hello")), 1L);
        SessionEntry.MessageEntry assistant1 = new SessionEntry.MessageEntry();
        assistant1.id = "a1"; assistant1.timestamp = "2026-01-01T00:00:00.000Z";
        Message.AssistantMessage a1 = new Message.AssistantMessage("api", "p", "m", 2L);
        a1.content = List.of(new Content.ToolCall("c1", "read", Json.parse("{\"path\":\"a.txt\"}")));
        assistant1.message = a1;
        SessionEntry.MessageEntry toolResult = new SessionEntry.MessageEntry();
        toolResult.id = "t1"; toolResult.timestamp = "2026-01-01T00:00:00.000Z";
        toolResult.message = new Message.ToolResultMessage("c1", "read", List.of(new Content.TextContent("a")), false, 3L);
        SessionEntry.MessageEntry assistant2 = new SessionEntry.MessageEntry();
        assistant2.id = "a2"; assistant2.timestamp = "2026-01-01T00:00:00.000Z";
        Message.AssistantMessage a2 = new Message.AssistantMessage("api", "p", "m", 4L);
        a2.content = List.of(new Content.TextContent("done"));
        assistant2.message = a2;
        SessionEntry.MessageEntry user2 = new SessionEntry.MessageEntry();
        user2.id = "u2"; user2.timestamp = "2026-01-01T00:00:00.000Z";
        user2.message = new Message.UserMessage(List.of(new Content.TextContent("next")), 5L);
        SessionEntry.Header header = new SessionEntry.Header();
        header.id = "h"; header.version = 3;
        List<SessionEntry> entries = List.of(header, user1, assistant1, toolResult, assistant2, user2);
        Compaction.CutPointResult all = Compaction.findCutPoint(entries, 1, 6, 100_000);
        assertEquals(1, all.firstKeptEntryIndex());
        assertEquals(-1, all.turnStartIndex());
        assertFalse(all.isSplitTurn());
        Compaction.CutPointResult recent = Compaction.findCutPoint(entries, 1, 6, 1);
        assertEquals(5, recent.firstKeptEntryIndex());
        assertFalse(recent.isSplitTurn());
        Compaction.CutPointResult split = Compaction.findCutPoint(List.of(header, user1, assistant2), 1, 3, 1);
        assertEquals(2, split.firstKeptEntryIndex());
        assertEquals(1, split.turnStartIndex());
        assertTrue(split.isSplitTurn());

        SessionEntry.BranchSummaryEntry branch = new SessionEntry.BranchSummaryEntry();
        branch.id = "b1"; branch.timestamp = "2026-01-01T00:00:00.000Z"; branch.summary = "old branch";
        branch.fromHook = false;
        branch.details = Json.parse("{\"readFiles\":[\"old.txt\"],\"modifiedFiles\":[\"mod.txt\"]}");
        Message.AssistantMessage ops = new Message.AssistantMessage("api", "p", "m", 6L);
        ops.content = List.of(
                new Content.ToolCall("c2", "read", Json.parse("{\"path\":\"a.txt\"}")),
                new Content.ToolCall("c3", "edit", Json.parse("{\"path\":\"b.txt\"}")),
                new Content.ToolCall("c4", "write", Json.parse("{\"path\":\"c.txt\"}")));
        SessionEntry.MessageEntry opsEntry = new SessionEntry.MessageEntry();
        opsEntry.id = "ops"; opsEntry.timestamp = "2026-01-01T00:00:00.000Z"; opsEntry.message = ops;
        SessionEntry.CustomMessageEntry custom = new SessionEntry.CustomMessageEntry();
        custom.id = "cm"; custom.timestamp = "2026-01-01T00:00:00.000Z"; custom.customType = "note";
        custom.content = List.of(new Content.TextContent("custom note"));
        SessionEntry.ContextEditEntry edit = new SessionEntry.ContextEditEntry();
        edit.id = "edit"; edit.timestamp = "2026-01-01T00:00:00.000Z"; edit.targetId = "a2"; edit.replacement = null;
        List<SessionEntry> branchEntries = List.of(branch, opsEntry, custom, toolResult, assistant2, edit, user2);
        Compaction.BranchPreparation prep = Compaction.prepareBranchEntries(branchEntries, 0);
        assertTrue(prep.fileOps().read.contains("old.txt"));
        assertTrue(prep.fileOps().read.contains("a.txt"));
        assertTrue(prep.fileOps().edited.contains("mod.txt"));
        assertTrue(prep.fileOps().edited.contains("b.txt"));
        assertTrue(prep.fileOps().written.contains("c.txt"));
        assertEquals(4, prep.messages().size()); // branch summary, ops assistant, custom note, user2 (a2 omitted by edit, toolResult skipped)
        assertTrue(prep.totalTokens() > 0);
        long lastTokens = Compaction.estimateTokens(prep.messages().get(prep.messages().size() - 1));
        Compaction.BranchPreparation limited = Compaction.prepareBranchEntries(branchEntries, lastTokens + 1);
        assertEquals(1, limited.messages().size());
    }

    @Test
    void sessionContextHelpersArePublic() {
        SessionManager manager = SessionManager.inMemory();
        Message.UserMessage user = new Message.UserMessage(List.of(new Content.TextContent("hello")), 1L);
        manager.appendMessage(user);
        manager.appendMessage(new Message.AssistantMessage("api", "p", "m", 2L));
        manager.appendCompaction("summary", null, 10, null, false, null);
        manager.appendCompaction("latest", null, 5, null, false, null);
        List<SessionEntry> entries = manager.getEntries();
        CompactionEntry latest = SessionManager.getLatestCompactionEntry(entries);
        assertNotNull(latest);
        assertEquals("latest", latest.summary);
        SessionEntry messageEntry = entries.stream().filter(e -> e instanceof SessionEntry.MessageEntry).findFirst().orElseThrow();
        List<Message> converted = SessionManager.sessionEntryToContextMessages(messageEntry);
        assertEquals(1, converted.size());
        assertEquals("hello", Content.contentText(((Message.UserMessage) converted.get(0)).content));
        List<SessionEntry> contextEntries = SessionManager.buildContextEntries(entries, manager.getLeafId());
        assertFalse(contextEntries.isEmpty());
        assertTrue(contextEntries.stream().anyMatch(e -> e instanceof CompactionEntry c && "latest".equals(c.summary)));
        assertNotNull(Json.MAPPER);
    }
}
