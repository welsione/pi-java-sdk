package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.Usage;
import welsione.pi.sdk.session.SessionEntry;
import welsione.pi.sdk.session.SessionManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Compaction token estimation, cut points, and compaction persistence.
 */
class CompactionTest {

    private static Model modelWithContext(int contextWindow) {
        Model model = new Model();
        model.id = "compact-test-model";
        model.name = "Compact Test";
        model.provider = "compact-test";
        model.api = "compact-test";
        model.contextWindow = contextWindow;
        model.maxTokens = 1000;
        model.input = List.of("text");
        return model;
    }

    private static Message.UserMessage user(String text) {
        return new Message.UserMessage(List.of(new Content.TextContent(text)), System.currentTimeMillis());
    }

    private static Message.AssistantMessage assistant(String text) {
        Message.AssistantMessage message = new Message.AssistantMessage(
                "compact-test", "compact-test", "compact-test-model", System.currentTimeMillis());
        message.content = List.of(new Content.TextContent(text));
        message.stopReason = welsione.pi.sdk.ai.StopReason.STOP;
        return message;
    }

    @Test
    void estimatesTokensAndTriggersCompaction() {
        Message.UserMessage user = user("a".repeat(400));
        assertEquals(100, Compaction.estimateTokens(user));
        assertEquals(100, Compaction.estimateContextTokens(List.of(user)));
        Compaction.Settings settings = new Compaction.Settings(true, 100, 200);
        assertTrue(Compaction.shouldCompact(950, 1000, settings));
        // 950 is NOT > 1000 - 100; use 901? shouldCompact is strict >.
        assertTrue(!Compaction.shouldCompact(900, 1000, settings));
        assertTrue(Compaction.shouldCompact(901, 1000, settings));
        assertTrue(!Compaction.shouldCompact(999, 1000, new Compaction.Settings(false, 100, 200)));
    }

    @Test
    void preparesCutPointAndCompactsSession(@TempDir Path tempDir) throws Exception {
        // Fake provider returning a fixed summary through the normal ApiRouter.
        welsione.pi.sdk.ai.api.ApiRouter.register("compact-test", (model, context, options) -> {
            welsione.pi.sdk.ai.AssistantMessageEventStream stream = new welsione.pi.sdk.ai.AssistantMessageEventStream();
            Message.AssistantMessage partial = new Message.AssistantMessage("compact-test", "compact-test", "compact-test-model", System.currentTimeMillis());
            stream.push(new welsione.pi.sdk.ai.AssistantMessageEvent.Start(partial));
            Message.AssistantMessage finalMessage = new Message.AssistantMessage("compact-test", "compact-test", "compact-test-model", System.currentTimeMillis());
            finalMessage.content = List.of(new Content.TextContent("## Goal\n- keep working"));
            finalMessage.stopReason = welsione.pi.sdk.ai.StopReason.STOP;
            finalMessage.usage = new Usage(5, 5, 0, 0);
            stream.push(new welsione.pi.sdk.ai.AssistantMessageEvent.Done(welsione.pi.sdk.ai.StopReason.STOP, finalMessage));
            stream.end(finalMessage);
            return stream;
        });

        SessionManager sessionManager = SessionManager.inMemory();
        String user1Entry = sessionManager.appendMessage(user("u".repeat(160))); // 40 tokens
        sessionManager.appendMessage(assistant("a".repeat(160)));                // 40 tokens
        String user2Entry = sessionManager.appendMessage(user("b".repeat(160))); // 40 tokens
        sessionManager.appendMessage(assistant("c".repeat(160)));                // 40 tokens

        Path settingsFile = tempDir.resolve("settings.json");
        Files.writeString(settingsFile, """
                {"compaction":{"enabled":true,"reserveTokens":10,"keepRecentTokens":50}}
                """);
        SettingsManager settings = new SettingsManager(settingsFile);
        Model model = modelWithContext(1000);
        AgentSession session = new AgentSession(new AgentSession.Options()
                .cwd(tempDir)
                .agentDir(tempDir)
                .model(model)
                .modelRuntime(ModelRuntime.forModelWithApiKey(model, "test-key"))
                .settings(settings)
                .sessionManager(sessionManager)
                .thinkingLevel(welsione.pi.sdk.ai.ThinkingLevel.OFF)
                .expandPromptTemplates(false));

        Compaction.Preparation preparation = Compaction.prepareCompaction(sessionManager, settings.compactionSettings());
        assertEquals(user2Entry, preparation.firstKeptEntryId());
        assertTrue(preparation.messagesToSummarize().size() >= 2);

        Compaction.Result result = session.compact("focus on decisions");
        assertTrue(result.summary().contains("## Goal"));
        List<SessionEntry> entries = sessionManager.getEntries();
        assertTrue(entries.get(entries.size() - 1) instanceof SessionEntry.CompactionEntry);
        SessionEntry.CompactionEntry compactionEntry = (SessionEntry.CompactionEntry) entries.get(entries.size() - 1);
        assertEquals(user2Entry, compactionEntry.firstKeptEntryId);

        // After compaction the transcript contains the checkpoint plus kept messages.
        SessionManager.Projection projection = sessionManager.buildSessionProjection();
        List<Message> messages = projection.messages();
        assertTrue(messages.stream().anyMatch(m -> {
            if (m instanceof Message.UserMessage u) {
                return Content.contentText(u.content).contains(SessionManager.COMPACTION_SUMMARY_PREFIX);
            }
            return false;
        }));
        // Kept entries after firstKeptEntryId remain visible.
        assertTrue(session.getAgent().getMessages().stream().anyMatch(m -> m instanceof Message.UserMessage u
                && Content.contentText(u.content).startsWith("bbbb")));
        session.close();
    }
}
