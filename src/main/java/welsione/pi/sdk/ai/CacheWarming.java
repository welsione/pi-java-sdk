package welsione.pi.sdk.ai;

import java.util.Map;

/** Cache-warming policy helpers matching pi-ai's {@code cache-warming.js}. */
public final class CacheWarming {
    public static final long CACHE_WARMING_MAX_AGE_MS = 60L * 60_000;
    public static final long CACHE_WARMING_MAX_IDLE_AGE_MS = 30L * 60_000;
    public static final double CACHE_WARMING_MINIMUM_EXPECTED_SAVINGS = 0.05;
    public static final double CACHE_WARMING_IDLE_CONTINUATION_PROBABILITY = 0.15;

    private CacheWarming() {
    }

    public static Long getCacheWarmingDelayMs(long ttlMs) {
        if (ttlMs <= 10_000) return null;
        return Math.max(1, (long) Math.floor(Math.min(ttlMs * 0.9, ttlMs - 10_000)));
    }

    public static Long getPromptCacheTtlMs(Model model, String cacheRetention, Map<String, String> env) {
        if (model == null || model.promptCache == null) return null;
        String envRetention = env == null ? System.getenv("PI_CACHE_RETENTION") : env.get("PI_CACHE_RETENTION");
        String retention = cacheRetention != null ? cacheRetention
                : ("long".equals(envRetention) ? "long" : "short");
        if ("none".equals(retention)) return null;
        Long seconds = model.promptCache.get(retention);
        return seconds == null ? null : seconds * 1000;
    }

    public static boolean isCacheWarmingReplayable(Model model, boolean reasoning) {
        if (!reasoning || model == null || !"anthropic-messages".equals(model.api)) return true;
        return model.compat != null && Boolean.TRUE.equals(model.compat.get("forceAdaptiveThinking"));
    }

    public record Evaluation(String phase, double warmCost, double missCost, double continuationProbability,
                             double expectedSavings, boolean economicsAvailable, String action) {
    }

    public static Evaluation evaluateCacheWarming(Model model, long promptTokens, String phase) {
        double cacheHitCost = price(model, new Usage(0, 0, promptTokens, 0));
        double cacheMissCost = price(model, model != null && model.cost != null && model.cost.cacheWrite > 0
                ? new Usage(0, 0, 0, promptTokens) : new Usage(promptTokens, 0, 0, 0));
        double warmCost = price(model, new Usage(0, 1, promptTokens, 0));
        double missCost = Math.max(0, cacheMissCost - cacheHitCost);
        double continuationProbability = "idle".equals(phase) ? CACHE_WARMING_IDLE_CONTINUATION_PROBABILITY : 1.0;
        boolean economicsAvailable = promptTokens > 0 && (cacheHitCost > 0 || cacheMissCost > 0);
        double expectedSavings = continuationProbability * missCost - warmCost;
        String action = expectedSavings >= CACHE_WARMING_MINIMUM_EXPECTED_SAVINGS ? "warm" : "stop";
        return new Evaluation(phase, warmCost, missCost, continuationProbability, expectedSavings,
                economicsAvailable, action);
    }

    /** Options for one warm refresh: maxTokens=1, no retries, provided signal. */
    public static StreamOptions getCacheWarmingRequestOptions(StreamOptions options, welsione.pi.sdk.util.CancellationToken signal) {
        StreamOptions original = options == null ? StreamOptions.defaults() : options;
        StreamOptions.Builder builder = StreamOptions.builder();
        builder.apiKey(original.apiKey).temperature(original.temperature).maxTokens(1)
                .reasoning(original.reasoning).toolChoice(original.toolChoice).sessionId(original.sessionId)
                .signal(signal).timeoutMs(original.timeoutMs).maxRetries(0)
                .cacheRetention(original.cacheRetention).transport(original.transport)
                .transformHeaders(original.transformHeaders).onPayload(original.onPayload)
                .onResponse(original.onResponse).onProviderStreamEvent(original.onProviderStreamEvent);
        builder.deferred = original.deferred;
        if (original.headers != null) builder.headers(original.headers);
        if (original.env != null) builder.env = new java.util.LinkedHashMap<>(original.env);
        if (original.thinkingBudgets != null) builder.thinkingBudgets = new java.util.LinkedHashMap<>(original.thinkingBudgets);
        if (original.websocketConnectTimeoutMs != null) builder.websocketConnectTimeoutMs(original.websocketConnectTimeoutMs);
        return builder.build();
    }

    private static double price(Model model, Usage usage) {
        ModelCosts.calculateCost(model, usage);
        return usage.cost.total;
    }
}
