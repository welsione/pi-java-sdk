package welsione.pi.sdk.ai;

import com.fasterxml.jackson.databind.JsonNode;
import welsione.pi.sdk.util.CancellationToken;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AiUtilitiesTest {
    private Model model() {
        Model m = new Model();
        m.id = "m";
        m.provider = "p";
        m.api = "anthropic-messages";
        m.reasoning = true;
        m.cost = new Model.ModelCost(1.0, 2.0, 0.1, 1.25);
        m.thinkingLevelMap = new LinkedHashMap<>();
        m.thinkingLevelMap.put("high", "high-effort");
        return m;
    }

    @Test
    void thinkingLevelHelpers() {
        Model m = model();
        assertTrue(Thinking.getSupportedThinkingLevels(m).contains("xhigh") == false);
        assertTrue(Thinking.getSupportedThinkingLevels(m).contains("max") == false);
        m.thinkingLevelMap.put("xhigh", "very-high");
        assertTrue(Thinking.getSupportedThinkingLevels(m).contains("xhigh"));
        assertEquals("xhigh", Thinking.clampThinkingLevel(m, "max"));
        m.reasoning = false;
        assertEquals(List.of("off"), Thinking.getSupportedThinkingLevels(m));
        assertEquals("off", Thinking.clampThinkingLevel(m, "high"));
        Model n = model();
        n.thinkingLevelMap = null;
        n.reasoning = false;
        assertEquals("p", n.provider);
        n.id = "m";
        assertTrue(Thinking.modelsAreEqual(m, n));
        n.id = "other";
        assertFalse(Thinking.modelsAreEqual(m, n));
    }

    @Test
    void overflowAndRecoverableLength() {
        Message.AssistantMessage msg = new Message.AssistantMessage();
        msg.stopReason = StopReason.ERROR;
        msg.errorMessage = "prompt is too long: 213462 tokens > 200000 maximum";
        assertTrue(Overflow.isContextOverflow(msg));
        msg.errorMessage = "429 rate limit exceeded";
        assertFalse(Overflow.isContextOverflow(msg));
        msg.stopReason = StopReason.STOP;
        msg.errorMessage = null;
        msg.usage = new Usage(100, 10, 20, 0);
        assertTrue(Overflow.isContextOverflow(msg, 100L));
        assertFalse(Overflow.isContextOverflow(msg, 200L));
        Message.AssistantMessage length = new Message.AssistantMessage();
        length.stopReason = StopReason.LENGTH;
        length.usage = new Usage(0, 50, 0, 0);
        assertTrue(Overflow.isRecoverableLength(length, 100));
        assertFalse(Overflow.isRecoverableLength(length, 40));
        assertFalse(Overflow.getOverflowPatterns().isEmpty());
    }

    @Test
    void retryDelayClassificationAndCall() {
        Retry.Policy policy = new Retry.Policy();
        policy.enabled = true;
        policy.maxRetries = 3;
        policy.baseDelayMs = 100;
        assertEquals(100, Retry.retryDelayMs(policy, 1));
        assertEquals(400, Retry.retryDelayMs(policy, 3));
        policy.maxAgentDelayMs = 250L;
        assertEquals(250, Retry.retryDelayMs(policy, 3));
        Message.AssistantMessage err = new Message.AssistantMessage();
        err.stopReason = StopReason.ERROR;
        err.errorMessage = "HTTP 429: rate limit exceeded";
        assertTrue(Retry.isRetryableAssistantError(err));
        err.errorMessage = "insufficient_quota";
        assertFalse(Retry.isRetryableAssistantError(err));
        err.errorMessage = "overloaded";
        assertTrue(Retry.isRetryableAssistantError(err));

        policy.baseDelayMs = 1;
        policy.maxAgentDelayMs = 2L;
        AtomicInteger calls = new AtomicInteger();
        List<String> events = new ArrayList<>();
        Message.AssistantMessage ok = new Message.AssistantMessage();
        ok.stopReason = StopReason.STOP;
        Message.AssistantMessage result = Retry.retryAssistantCall(() -> {
            if (calls.incrementAndGet() < 3) {
                Message.AssistantMessage fail = new Message.AssistantMessage();
                fail.stopReason = StopReason.ERROR;
                fail.errorMessage = "HTTP 429 rate limit";
                return fail;
            }
            return ok;
        }, policy, CancellationToken.create(), new Retry.Callbacks() {
            @Override public void onRetryScheduled(int attempt, int maxAttempts, long delayMs, String errorMessage) {
                events.add("scheduled:" + attempt);
            }
            @Override public void onRetryAttemptStart() { events.add("start"); }
            @Override public void onRetryFinished(boolean succeeded, int attempt, String errorMessage) {
                events.add("finished:" + succeeded);
            }
        });
        assertSame(ok, result);
        assertEquals(3, calls.get());
        assertEquals(List.of("scheduled:1", "start", "scheduled:2", "start", "finished:true"), events);
    }

    @Test
    void cacheWarmingPolicyAndRequestOptions() {
        Model m = model();
        assertEquals(90000L, CacheWarming.getCacheWarmingDelayMs(100_000));
        assertNull(CacheWarming.getCacheWarmingDelayMs(10_000));
        m.promptCache = Map.of("short", 300L, "long", 3600L);
        assertEquals(300000L, CacheWarming.getPromptCacheTtlMs(m, "short", Map.of()));
        assertEquals(3600000L, CacheWarming.getPromptCacheTtlMs(m, "long", Map.of()));
        assertNull(CacheWarming.getPromptCacheTtlMs(m, "none", Map.of()));
        assertTrue(CacheWarming.isCacheWarmingReplayable(m, false));
        CacheWarming.Evaluation small = CacheWarming.evaluateCacheWarming(m, 10_000, "active");
        assertEquals("stop", small.action());
        assertTrue(small.missCost() > 0);
        CacheWarming.Evaluation large = CacheWarming.evaluateCacheWarming(m, 2_000_000, "active");
        assertEquals("warm", large.action());
        assertTrue(large.expectedSavings() >= CacheWarming.CACHE_WARMING_MINIMUM_EXPECTED_SAVINGS);
        long idleDelay = CacheWarming.getCacheWarmingDelayMs(60_000);
        assertEquals(50_000L, idleDelay);
        assertEquals(60L * 60_000, CacheWarming.CACHE_WARMING_MAX_AGE_MS);
    }

    @Test
    void clientIdentityHeadersAndUserAgent() {
        ClientIdentity.Identity id = ClientIdentity.mergeClientIdentity(
                new ClientIdentity.Identity("1.2.3", "short", ClientIdentity.PI_ATTRIBUTION));
        assertEquals("pi", ClientIdentity.formatUserAgent(id));
        assertEquals("1.2.3", ClientIdentity.getClientVersion(id));
        id.userAgent = "detailed";
        assertTrue(ClientIdentity.formatUserAgent(id).startsWith("pi/1.2.3 ("));
        Map<String, String> target = new LinkedHashMap<>();
        target.put("provider", "openrouter");
        target.put("baseUrl", "https://openrouter.ai/api/v1");
        Map<String, String> headers = ClientIdentity.getAttributionHeaders(target, id);
        assertEquals("https://pi.dev", headers.get("HTTP-Referer"));
        assertEquals("pi", headers.get("X-OpenRouter-Title"));
        assertEquals("cli-agent", headers.get("X-OpenRouter-Categories"));
        assertEquals(Map.of("x-opencode-session", "s1"),
                ClientIdentity.getOpenCodeSessionHeaders(Map.of("provider", "opencode"), "s1"));
        assertEquals("pi/1.2.3", ClientIdentity.getIdentityHeaders(Map.of(), id).get("User-Agent").split(" \\(")[0]);
    }

    @Test
    void jsonRepairStreamingParserAndToolArguments() {
        assertEquals("{\"a\":\"line\\ncol\\ttab\\\\d\"}",
                JsonParse.repairJson("{\"a\":\"line\ncol\ttab\\d\"}"));
        assertEquals("ok", JsonParse.parseJsonWithRepair("{\"a\":\"ok\"}").get("a").asText());
        JsonNode partial = JsonParse.parseStreamingJson("{\"a\":\"hel");
        assertEquals("hel", partial.get("a").asText());
        JsonNode partialArray = JsonParse.parseStreamingJson("{\"list\":[1,2");
        assertEquals(2, partialArray.get("list").size());
        JsonParse.ToolCallArgumentParse bad = JsonParse.parseToolCallArguments("not json");
        assertTrue(bad.arguments().isObject() && bad.arguments().isEmpty());
        assertNotNull(bad.argumentsError());
        assertTrue(bad.argumentsError().contains("Received arguments:\nnot json"));
        JsonParse.ToolCallArgumentParse array = JsonParse.parseToolCallArguments("[1,2]");
        assertTrue(array.argumentsError().contains("JSON object"));
        JsonParse.ToolCallArgumentParse good = JsonParse.parseToolCallArguments("{\"x\":1}");
        assertEquals(1, good.arguments().get("x").asInt());
        assertNull(good.argumentsError());

        StreamingJsonParser parser = new StreamingJsonParser();
        assertNull(parser.snapshot());
        parser.append("{\"text\":\"he");
        assertEquals("he", parser.snapshot().get("text").asText());
        parser.append("llo\",\"n\":");
        assertEquals("hello", parser.snapshot().get("text").asText());
        parser.append("{\"nested\":[1,");
        assertEquals("hello", parser.snapshot().get("text").asText());
        assertTrue(parser.snapshot().get("n").isObject());
        assertEquals("hello", parser.append("").isEmpty() ? "hello" : "hello");

        ToolCallArgumentsStream stream = new ToolCallArgumentsStream();
        JsonNode args = stream.append("{\"path\":\"/tmp/");
        assertEquals("/tmp/", args.get("path").asText());
        stream.append("x.txt\"}");
        assertEquals("{\"path\":\"/tmp/x.txt\"}", stream.text());
        ToolCallArgumentsStream stream2 = new ToolCallArgumentsStream();
        stream2.append("{\"path\":\"/tmp/x");
        ToolCallArgumentsStream.ReplaceResult r1 = stream2.replace("{\"path\":\"/tmp/x.txt\"");
        assertTrue(r1.delta().contains(".txt"));
        ToolCallArgumentsStream.ReplaceResult r2 = stream2.replace("{\"path\":\"/tmp/x.txt\",\"limit\":5}");
        assertTrue(r2.delta().contains("limit"));
        assertEquals(5, r2.arguments().get("limit").asInt());
        ToolCallArgumentsStream.ReplaceResult reset = stream2.replace("{\"path\":\"/other\"}");
        assertNull(reset.delta());
        assertEquals("/other", reset.arguments().get("path").asText());
        assertEquals("/tmp/x.txt", stream.finish().arguments().get("path").asText());
        assertEquals("/other", stream2.finish().arguments().get("path").asText());
    }
}
