package welsione.pi.sdk.ai;

import welsione.pi.sdk.util.CancellationToken;

import java.util.function.Supplier;

/** Retry helpers matching pi-ai's exported retry logic ({@code utils/retry.js}). */
public final class Retry {
    public static final long DEFAULT_MAX_AGENT_RETRY_DELAY_MS = 60_000;

    private static final java.util.regex.Pattern NON_RETRYABLE = java.util.regex.Pattern.compile(
            "GoUsageLimitError|FreeUsageLimitError|Monthly usage limit reached|available balance|insufficient_quota"
                    + "|out of budget|quota exceeded|billing|subscription_sharing_usage_limit_exceeded"
                    + "|subscription_sharing_workplace_individual_usage_limit_exceeded|\"code\"\\s*:\\s*\"?1308(?![0-9])"
                    + "|reached (?:your monthly|today's) .*?(?:allowance|limit)|Monthly Google AI Ultra allowance reached"
                    + "|is not available on the Google AI Ultra plan",
            java.util.regex.Pattern.CASE_INSENSITIVE);
    private static final java.util.regex.Pattern RETRYABLE = java.util.regex.Pattern.compile(
            "overloaded|server_busy|servers are currently busy|currently experiencing high demand|model is at capacity"
                    + "|admission ceiling|rate.?limit|too many requests|^throttling error:|rate increased too quickly"
                    + "|(?<![a-z0-9])(?:429|500|502|503|504|520|524|525)(?![a-z0-9])"
                    + "|service.?(?:is.?)?(?:temporarily.?)?unavailable|provider.?(?:is.?)?temporarily.?unavailable"
                    + "|server.?error|internal.?error|provider.?returned.?(?:an.?)?error|\"type\"\\s*:\\s*\"api_error\""
                    + "|exceeded request buffer limit while retrying upstream|unable to forward upstream"
                    + "|upstream.?request.?failed|upstream_stream_read_error|stream was interrupted|http/?2 stream failed"
                    + "|upstream.?sse.?stream.?failed|network.?error|connection.?error|connection.?refused|connection.?lost"
                    + "|connection.?closed|other side closed|fetch failed|request to \\S+ failed, reason:|getaddrinfo"
                    + "|(?<![a-z0-9_])(?:ECONNRESET|ECONNABORTED|ECONNREFUSED|ETIMEDOUT|EPIPE)(?![a-z0-9_])"
                    + "|connection reset by peer|ENOTFOUND|EAI_AGAIN|upstream.?connect|reset before headers|socket hang up"
                    + "|socket connection was closed|timed? out|timeout|terminated|websocket.?closed|websocket.?error"
                    + "|websocket.?connection.?limit.?reached|ended without|stream ended before message_stop"
                    + "|stream ended before a terminal response event|http2 request did not get a response"
                    + "|provider finish_reason: error|provider stopped with: error|provider stopped with: malformed_response"
                    + "|returned an empty response|stopped before completing the response|stream disconnected before completion"
                    + "|cut short after the reply had begun|ended the response before it was complete"
                    + "|connection to the provider was reset|reported a failure while generating the response"
                    + "|pending stream has been canceled|retry delay|you can retry your request|try your request again"
                    + "|please retry your request|repeat the request later|ResourceExhausted"
                    + "|subscription_sharing_usage_unavailable|subscription_sharing_user_unavailable",
            java.util.regex.Pattern.CASE_INSENSITIVE);

    private Retry() {
    }

    public static final class Policy {
        public boolean enabled;
        public int maxRetries;
        public long baseDelayMs;
        public Long maxAgentDelayMs;
    }

    public interface Callbacks {
        default void onRetryScheduled(int attempt, int maxAttempts, long delayMs, String errorMessage) {
        }

        default void onRetryAttemptStart() {
        }

        default void onRetryFinished(boolean succeeded, int attempt, String errorMessage) {
        }
    }

    public static long retryDelayMs(Policy policy, int attempt) {
        double delay = policy.baseDelayMs * Math.pow(2, Math.max(0, attempt - 1));
        long safe = delay >= Long.MAX_VALUE ? Long.MAX_VALUE : (long) delay;
        long cap = policy.maxAgentDelayMs == null ? DEFAULT_MAX_AGENT_RETRY_DELAY_MS : policy.maxAgentDelayMs;
        return Math.min(safe, cap);
    }

    public static boolean isRetryableAssistantError(Message.AssistantMessage message) {
        if (message == null || message.stopReason != StopReason.ERROR || message.errorMessage == null
                || message.errorMessage.isEmpty()) {
            return false;
        }
        if (NON_RETRYABLE.matcher(message.errorMessage).find()) return false;
        return RETRYABLE.matcher(message.errorMessage).find();
    }

    /** Run a single producing call with bounded retry and optional callbacks. */
    public static Message.AssistantMessage retryAssistantCall(Supplier<Message.AssistantMessage> produce, Policy policy,
                                                             CancellationToken signal, Callbacks callbacks) {
        int maxAttempts = policy != null && policy.enabled ? policy.maxRetries : 0;
        int attempt = 0;
        Integer lastAttempt = null;
        String lastError = null;
        for (;;) {
            Message.AssistantMessage response = produce.get();
            if (response.stopReason == StopReason.ABORTED) {
                if (lastAttempt != null && callbacks != null) callbacks.onRetryFinished(false, lastAttempt, lastError);
                return response;
            }
            if (response.stopReason != StopReason.ERROR) {
                if (lastAttempt != null && callbacks != null) callbacks.onRetryFinished(true, lastAttempt, null);
                return response;
            }
            if (attempt >= maxAttempts || !isRetryableAssistantError(response) || policy == null) {
                if (lastAttempt != null && callbacks != null) {
                    callbacks.onRetryFinished(false, lastAttempt, response.errorMessage);
                }
                return response;
            }
            attempt++;
            lastAttempt = attempt;
            lastError = response.errorMessage == null ? "Unknown error" : response.errorMessage;
            long delayMs = retryDelayMs(policy, attempt);
            if (callbacks != null) callbacks.onRetryScheduled(attempt, maxAttempts, delayMs, lastError);
            if (signal != null && signal.isCancelled()) {
                if (callbacks != null) callbacks.onRetryFinished(false, attempt, lastError);
                response.stopReason = StopReason.ABORTED;
                return response;
            }
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                if (callbacks != null) callbacks.onRetryFinished(false, attempt, lastError);
                response.stopReason = StopReason.ABORTED;
                return response;
            }
            if (signal != null && signal.isCancelled()) {
                if (callbacks != null) callbacks.onRetryFinished(false, attempt, lastError);
                response.stopReason = StopReason.ABORTED;
                return response;
            }
            if (callbacks != null) callbacks.onRetryAttemptStart();
        }
    }
}
