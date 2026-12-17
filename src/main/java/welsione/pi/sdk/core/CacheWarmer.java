package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.AssistantMessageEventStream;
import welsione.pi.sdk.ai.CacheWarming;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.StopReason;
import welsione.pi.sdk.ai.StreamOptions;
import welsione.pi.sdk.ai.Usage;
import welsione.pi.sdk.session.SessionEntry;
import welsione.pi.sdk.session.SessionManager;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;

/** Keeps one prompt-cache entry warm by replaying the last request (pi's {@code CacheWarmer}). */
public final class CacheWarmer {
    public record CacheWarmingDecisionEvent(String type, double warmCost, double missCost,
                                            double continuationProbability, String action) {
    }

    public record CacheWarmRequest(Model model, java.util.List<Message> context, StreamOptions options) {
    }

    public static final class CacheWarmingStatus {
        public String state = "inactive";
        public String reason;
        public Long nextWarmAt;
        public CacheWarming.Evaluation decision;
        public Boolean extensionOverride;
    }

    private static final ScheduledExecutorService SCHEDULER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "pi-cache-warmer");
        t.setDaemon(true);
        return t;
    });

    /** Functional interface for replaying a simple stream request. */
    @FunctionalInterface
    public interface StreamSimple {
        AssistantMessageEventStream streamSimple(Model model, java.util.List<Message> context, StreamOptions options);
    }

    private final StreamSimple models;
    private final SessionManager sessionManager;
    private final java.util.function.Supplier<String> getMode;
    private final Function<CacheWarmingDecisionEvent, String> decide;
    public Consumer<SessionEntry.UsageEntry> onWarmed;

    private CacheWarmingStatus inactive = inactive("waiting for first request");
    private volatile Run run;

    private static final class Run {
        Run(CacheWarmRequest request, BooleanSupplier isCurrent, long ttlMs, long delayMs) {
            this.request = request;
            this.isCurrent = isCurrent;
            this.ttlMs = ttlMs;
            this.delayMs = delayMs;
        }

        final CacheWarmRequest request;
        final BooleanSupplier isCurrent;
        final long ttlMs;
        final long delayMs;
        final long startedAt = System.currentTimeMillis();
        long nextWarmAt;
        long refreshDeadlineAt;
        volatile String phase = "streaming";
        volatile Boolean extensionOverride = false;
        volatile boolean active = true;
        volatile boolean refreshing;
        CancellationTokenHolder cancel = new CancellationTokenHolder();
        ScheduledFuture<?> timer;
    }

    // Helper holder avoids importing CancellationToken with a conflicting field name.
    private static final class CancellationTokenHolder {
        final welsione.pi.sdk.util.CancellationToken token = welsione.pi.sdk.util.CancellationToken.create();
        void cancel() {
            token.cancel();
            token.cancel();
        }
    }

    public CacheWarmer(StreamSimple models, SessionManager sessionManager, java.util.function.Supplier<String> getMode,
                       Function<CacheWarmingDecisionEvent, String> decide) {
        this.models = models;
        this.sessionManager = sessionManager;
        this.getMode = getMode;
        this.decide = decide;
    }

    public CacheWarmer(ModelRuntime models, SessionManager sessionManager, java.util.function.Supplier<String> getMode,
                       Function<CacheWarmingDecisionEvent, String> decide) {
        this(models::streamSimple, sessionManager, getMode, decide);
    }

    private static CacheWarmingStatus inactive(String reason) {
        CacheWarmingStatus status = new CacheWarmingStatus();
        status.state = "inactive";
        status.reason = reason;
        return status;
    }

    public CacheWarmingStatus getStatus() {
        if ("off".equals(getMode.get())) return inactive("cache warming disabled");
        Run current = run;
        if (current == null || !current.active) return inactive(inactive.reason);
        if (!current.isCurrent.getAsBoolean()) return inactive("conversation context changed");
        CacheWarming.Evaluation decision = evaluate(current);
        boolean refreshing = current.refreshing;
        if (!decision.economicsAvailable() && !refreshing) return inactive("cache economics unavailable");
        CacheWarmingStatus status = new CacheWarmingStatus();
        status.state = refreshing ? "refreshing" : "scheduled";
        status.nextWarmAt = current.nextWarmAt;
        status.decision = decision;
        status.extensionOverride = current.extensionOverride;
        return status;
    }

    /** Keep the prompt cache entry written by {@code request} warm while {@code isCurrent} holds. */
    public synchronized void start(CacheWarmRequest request, BooleanSupplier isCurrent) {
        clearRun();
        String mode = getMode.get();
        if ("off".equals(mode)) {
            stop("cache warming disabled", null);
            return;
        }
        Model model = request.model();
        boolean reasoning = request.options() != null && request.options().reasoning != null
                && request.options().reasoning != welsione.pi.sdk.ai.ThinkingLevel.OFF;
        if (!welsione.pi.sdk.ai.CacheWarming.isCacheWarmingReplayable(model, reasoning)) {
            stop("request cannot be replayed safely", null);
            return;
        }
        Long ttlMs = CacheWarming.getPromptCacheTtlMs(model,
                request.options() == null ? null : request.options().cacheRetention,
                request.options() == null ? null : request.options().env);
        if (ttlMs == null) {
            stop(request.options() != null && "none".equals(request.options().cacheRetention)
                    ? "request disabled prompt caching" : "cache lifetime unavailable", null);
            return;
        }
        Long delayMs = CacheWarming.getCacheWarmingDelayMs(ttlMs);
        if (delayMs == null) {
            stop("cache lifetime unavailable", null);
            return;
        }
        Run next = new Run(request, isCurrent, ttlMs, delayMs);
        run = next;
        schedule(next);
    }

    public synchronized void onAgentSettled() {
        Run current = run;
        if (current == null) return;
        if ("streaming".equals(getMode.get())) {
            stop("agent run settled", null);
            return;
        }
        current.phase = "idle";
        long deadline = current.startedAt + CacheWarming.CACHE_WARMING_MAX_IDLE_AGE_MS;
        if (current.nextWarmAt > deadline || System.currentTimeMillis() >= deadline) {
            stop("30-minute idle safety limit reached", null);
        }
    }

    public synchronized void onModeChanged() {
        Run current = run;
        if (current == null) return;
        String reason = modeStopReason(current);
        if (reason != null) stop(reason, null);
    }

    public synchronized void cancel() {
        stop("inactive", null);
    }

    private void clearRun() {
        Run current = run;
        run = null;
        if (current != null) {
            current.active = false;
            current.cancel.cancel();
            if (current.timer != null) current.timer.cancel(false);
            current.timer = null;
        }
    }

    private void stop(String reason, CacheWarmingStatus extra) {
        clearRun();
        inactive = inactive(reason);
        if (extra != null) {
            inactive.nextWarmAt = extra.nextWarmAt;
            inactive.decision = extra.decision;
            inactive.extensionOverride = extra.extensionOverride;
        }
    }

    private synchronized void schedule(Run target) {
        if (run != target) return;
        target.extensionOverride = false;
        target.nextWarmAt = System.currentTimeMillis() + target.delayMs;
        target.refreshDeadlineAt = target.nextWarmAt
                + (long) Math.floor((target.ttlMs - target.delayMs) / 2.0);
        long deadline = target.startedAt + ("idle".equals(target.phase)
                ? CacheWarming.CACHE_WARMING_MAX_IDLE_AGE_MS : CacheWarming.CACHE_WARMING_MAX_AGE_MS);
        if (target.nextWarmAt > deadline || System.currentTimeMillis() >= deadline) {
            stop("idle".equals(target.phase) ? "30-minute idle safety limit reached"
                    : "one-hour safety limit reached", null);
            return;
        }
        if (target.timer != null) target.timer.cancel(false);
        target.timer = SCHEDULER.schedule(() -> refresh(target),
                Math.max(0, target.nextWarmAt - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
    }

    private void refresh(Run target) {
        synchronized (this) {
            if (run != target) return;
            target.timer = null;
            target.refreshing = true;
        }
        try {
            if (!validateRun(target)) return;
            if (System.currentTimeMillis() > target.refreshDeadlineAt) {
                stop("cache refresh deadline missed", null);
                return;
            }
            CacheWarming.Evaluation decision = evaluate(target);
            String action = decision.action();
            if (decide != null) {
                try {
                    CacheWarmingDecisionEvent event = new CacheWarmingDecisionEvent("cache_warming_decision",
                            decision.warmCost(), decision.missCost(), decision.continuationProbability(), action);
                    String overridden = decide.apply(event);
                    if ("warm".equals(overridden) || "stop".equals(overridden)) action = overridden;
                } catch (RuntimeException ignored) {
                    // Extension failures fall back to pi's own decision.
                }
            }
            synchronized (this) {
                if (run != target) return;
                if (System.currentTimeMillis() > target.refreshDeadlineAt) {
                    stop("cache refresh deadline missed", null);
                    return;
                }
            }
            boolean extensionOverride = !action.equals(decision.action());
            target.extensionOverride = extensionOverride;
            if ("stop".equals(action)) {
                CacheWarmingStatus status = new CacheWarmingStatus();
                status.decision = decision;
                status.extensionOverride = extensionOverride;
                stop(extensionOverride ? "stopped by extension"
                        : decision.economicsAvailable() ? "expected savings below threshold"
                        : "cache economics unavailable", status);
                return;
            }
            StreamOptions opts = copyOptionsForWarm(target.request.options(), target.cancel.token);
            Message.AssistantMessage message;
            try {
                AssistantMessageEventStream stream = models.streamSimple(target.request.model(),
                        target.request.context(), opts);
                message = stream.result().get(30, TimeUnit.SECONDS);
            } catch (Exception ignored) {
                message = null;
            }
            if (!validateRun(target)) return;
            if (message != null && message.stopReason != StopReason.ERROR && message.stopReason != StopReason.ABORTED) {
                String modelId = message.responseModel != null ? message.responseModel : message.model;
                String entryId = sessionManager.appendUsage("cache_warm",
                        message.provider, modelId, message.usage,
                        extensionOverride ? "extension override" : null);
                SessionEntry appended = entryId == null ? null : sessionManager.getEntry(entryId);
                if (onWarmed != null && appended instanceof SessionEntry.UsageEntry usageEntry) {
                    onWarmed.accept(usageEntry);
                }
            }
            synchronized (this) {
                target.refreshing = false;
                if (run == target) schedule(target);
            }
        } finally {
            synchronized (this) {
                target.refreshing = false;
            }
        }
    }

    private static StreamOptions copyOptionsForWarm(StreamOptions original, welsione.pi.sdk.util.CancellationToken signal) {
        StreamOptions.Builder builder = StreamOptions.builder();
        if (original != null) {
            builder.apiKey(original.apiKey).temperature(original.temperature).maxTokens(1)
                    .reasoning(original.reasoning).toolChoice(original.toolChoice).sessionId(original.sessionId)
                    .timeoutMs(original.timeoutMs).maxRetries(0)
                    .cacheRetention(original.cacheRetention).transport(original.transport);
            if (original.headers != null) builder.headers(original.headers);
            if (original.env != null) builder.env = new java.util.LinkedHashMap<>(original.env);
            if (original.thinkingBudgets != null) builder.thinkingBudgets = new java.util.LinkedHashMap<>(original.thinkingBudgets);
            if (original.websocketConnectTimeoutMs != null) {
                builder.websocketConnectTimeoutMs(original.websocketConnectTimeoutMs);
            }
        } else {
            builder.maxTokens(1).maxRetries(0);
        }
        builder.signal(signal);
        return builder.build();
    }

    private synchronized boolean validateRun(Run target) {
        if (run != target) return false;
        String reason = modeStopReason(target);
        if (reason == null && !target.isCurrent.getAsBoolean()) reason = "conversation context changed";
        if (reason != null) {
            stop(reason, null);
            return false;
        }
        return true;
    }

    private String modeStopReason(Run target) {
        String mode = getMode.get();
        if ("off".equals(mode)) return "cache warming disabled";
        if ("streaming".equals(mode) && "idle".equals(target.phase)) return "agent run settled";
        return null;
    }

    private CacheWarming.Evaluation evaluate(Run target) {
        long promptTokens = 0;
        for (SessionEntry entry : sessionManager.getBranch()) {
            if (entry instanceof SessionEntry.MessageEntry messageEntry
                    && messageEntry.message instanceof Message.AssistantMessage assistant
                    && assistant.usage != null) {
                promptTokens = assistant.usage.input + assistant.usage.cacheRead + assistant.usage.cacheWrite;
            }
        }
        return CacheWarming.evaluateCacheWarming(target.request.model(), promptTokens, target.phase);
    }
}
