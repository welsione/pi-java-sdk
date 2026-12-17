package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.AssistantMessageEvent;
import welsione.pi.sdk.ai.AssistantMessageEventStream;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.StopReason;
import welsione.pi.sdk.ai.StreamOptions;
import welsione.pi.sdk.ai.Usage;
import welsione.pi.sdk.session.SessionEntry;
import welsione.pi.sdk.session.SessionManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class CacheWarmerTest {
    private Model model() {
        Model m = new Model();
        m.id = "warm-model";
        m.name = "Warm";
        m.api = "anthropic-messages";
        m.provider = "p";
        m.cost = new Model.ModelCost(1.0, 2.0, 0.1, 1.25);
        m.promptCache = Map.of("short", 11L, "long", 3600L);
        return m;
    }

    @Test
    void settingsPersistCacheWarmingModeGlobally(@TempDir Path dir) {
        Path global = dir.resolve("settings.json");
        Path project = dir.resolve("project-settings.json");
        try {
            java.nio.file.Files.writeString(project, "{\"cacheWarming\":\"off\"}");
        } catch (java.io.IOException e) {
            throw new RuntimeException(e);
        }
        SettingsManager settings = new SettingsManager(global, project);
        assertEquals("idle", settings.getCacheWarmingMode());
        settings.setCacheWarmingMode("streaming");
        assertEquals("streaming", settings.getCacheWarmingMode());
        SettingsManager reloaded = new SettingsManager(global, project);
        assertEquals("streaming", reloaded.getCacheWarmingMode());
        settings.setCacheWarmingMode("bogus");
        assertEquals("idle", settings.getCacheWarmingMode());
    }

    @Test
    void warmerRefreshesAndAppendsUsageEntry() throws Exception {
        Model m = model();
        SessionManager sessionManager = SessionManager.inMemory();
        sessionManager.appendMessage(new Message.UserMessage(List.of(new Content.TextContent("hi")), 1L));
        Message.AssistantMessage assistant = new Message.AssistantMessage("anthropic-messages", "p", m.id, 2L);
        assistant.content = List.of(new Content.TextContent("ok"));
        assistant.stopReason = StopReason.STOP;
        assistant.usage = new Usage(2_000_000, 10, 0, 0);
        sessionManager.appendMessage(assistant);

        AtomicReference<StreamOptions> warmOptions = new AtomicReference<>();
        CountDownLatch warmed = new CountDownLatch(1);
        CacheWarmer warmer = new CacheWarmer((model, context, options) -> {
            warmOptions.set(options);
            AssistantMessageEventStream stream = new AssistantMessageEventStream();
            Message.AssistantMessage response = new Message.AssistantMessage(
                    model.api, model.provider, model.id, System.currentTimeMillis());
            response.content = List.of(new Content.TextContent(""));
            response.stopReason = StopReason.STOP;
            response.usage = new Usage(2_000_000, 1, 0, 0);
            stream.push(new AssistantMessageEvent.Done(StopReason.STOP, response));
            stream.end(response);
            return stream;
        }, sessionManager, () -> "idle", event -> event.action());
        warmer.onWarmed = entry -> {
            if ("cache_warm".equals(entry.kind)) warmed.countDown();
        };
        StreamOptions options = StreamOptions.builder().reasoning(welsione.pi.sdk.ai.ThinkingLevel.OFF).build();
        warmer.start(new CacheWarmer.CacheWarmRequest(m, List.of(assistant), options), () -> true);
        List<SessionEntry> usageBefore = sessionManager.getEntries();
        int beforeCount = usageBefore.size();
        assertEquals("scheduled", warmer.getStatus().state);
        warmer.onAgentSettled();
        assertTrue(warmed.await(5, TimeUnit.SECONDS), "cache warmer should fire within a few seconds");
        assertNotNull(warmOptions.get());
        assertEquals(1, warmOptions.get().maxTokens);
        assertEquals(0, warmOptions.get().maxRetries);
        assertNotNull(warmOptions.get().signal);
        assertEquals(beforeCount + 1, sessionManager.getEntries().size());
        SessionEntry appended = sessionManager.getEntries().get(sessionManager.getEntries().size() - 1);
        assertTrue(appended instanceof SessionEntry.UsageEntry);
        SessionEntry.UsageEntry usageEntry = (SessionEntry.UsageEntry) appended;
        assertEquals("cache_warm", usageEntry.kind);
        assertEquals("p", usageEntry.provider);
        assertEquals(m.id, usageEntry.model);
        warmer.cancel();
        assertEquals("inactive", warmer.getStatus().state);
    }
}
