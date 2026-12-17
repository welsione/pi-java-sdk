package welsione.pi.sdk.ai;

import welsione.pi.sdk.util.CancellationToken;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Options for one streaming request, ported from pi's {@code SimpleStreamOptions}.
 * Built with {@link #builder()}.
 */
public final class StreamOptions {

    /** Explicit API key; when absent, credentials are resolved from the environment/auth store. */
    public String apiKey;
    public Double temperature;
    public Integer maxTokens;
    /** Requested reasoning level; {@code null} or {@code OFF} disables thinking. */
    public ThinkingLevel reasoning;
    /** Provider-neutral tool selection. */
    public String toolChoice;
    /** Session identifier for cache-aware backends. */
    public String sessionId;
    /** Cancellation signal for the request. */
    public CancellationToken signal;
    /** Extra headers merged over provider defaults (caller values win). */
    public Map<String, String> headers;
    /** Provider-scoped environment overrides. */
    public Map<String, String> env;
    /** Request timeout in milliseconds. */
    public Long timeoutMs;
    /** Maximum retry attempts for provider requests. */
    public Integer maxRetries;
    /** Custom token budgets for thinking levels (token-based providers only). */
    public Map<ThinkingLevel, Integer> thinkingBudgets;
    /** Prompt cache retention preference: {@code "short"}, {@code "long"}, or {@code "none"}. */
    public String cacheRetention;
    /** Transport preference for providers that support multiple transports (e.g. Codex: auto/websocket/sse). */
    public String transport;
    /** WebSocket connect timeout in milliseconds (Codex transport). */
    public Long websocketConnectTimeoutMs;
    /** Ask the provider for a deferred response (true or a map with a polling window). */
    public Object deferred;
    /** Transform fully assembled request headers (null values delete headers). */
    public java.util.function.UnaryOperator<java.util.Map<String, String>> transformHeaders;
    /** Modify the provider request payload before sending; null keeps the payload unchanged. */
    public java.util.function.BiFunction<Object, Model, Object> onPayload;
    /** Called with provider HTTP response metadata before the stream body is consumed. */
    public java.util.function.BiConsumer<ProviderResponse, Model> onResponse;
    /** Called for each parsed provider stream event before Pi normalization. */
    public java.util.function.BiConsumer<Object, Model> onProviderStreamEvent;

    private StreamOptions() {
    }

    public static Builder builder() {
        return new Builder();
    }

    public static StreamOptions defaults() {
        return builder().build();
    }

    /** Copy with another field set (used by the agent loop to inject resolved keys). */
    public StreamOptions withApiKey(String key) {
        Builder builder = from(this);
        builder.apiKey = key;
        return builder.build();
    }

    static Builder from(StreamOptions options) {
        Builder builder = builder();
        builder.apiKey = options.apiKey;
        builder.temperature = options.temperature;
        builder.maxTokens = options.maxTokens;
        builder.reasoning = options.reasoning;
        builder.toolChoice = options.toolChoice;
        builder.sessionId = options.sessionId;
        builder.signal = options.signal;
        builder.headers = options.headers;
        builder.env = options.env;
        builder.timeoutMs = options.timeoutMs;
        builder.maxRetries = options.maxRetries;
        builder.thinkingBudgets = options.thinkingBudgets;
        builder.cacheRetention = options.cacheRetention;
        builder.transport = options.transport;
        builder.websocketConnectTimeoutMs = options.websocketConnectTimeoutMs;
        builder.deferred = options.deferred;
        builder.transformHeaders = options.transformHeaders;
        builder.onPayload = options.onPayload;
        builder.onResponse = options.onResponse;
        builder.onProviderStreamEvent = options.onProviderStreamEvent;
        return builder;
    }

    public static final class Builder {
        public String apiKey;
        public Double temperature;
        public Integer maxTokens;
        public ThinkingLevel reasoning;
        public String toolChoice;
        public String sessionId;
        public CancellationToken signal;
        public Map<String, String> headers;
        public Map<String, String> env;
        public Long timeoutMs;
        public Integer maxRetries;
        public Map<ThinkingLevel, Integer> thinkingBudgets;
        public String cacheRetention;
        public String transport;
        public Long websocketConnectTimeoutMs;
        public Object deferred;
        public java.util.function.UnaryOperator<java.util.Map<String, String>> transformHeaders;
        public java.util.function.BiFunction<Object, Model, Object> onPayload;
        public java.util.function.BiConsumer<ProviderResponse, Model> onResponse;
        public java.util.function.BiConsumer<Object, Model> onProviderStreamEvent;

        public Builder apiKey(String value) {
            apiKey = value;
            return this;
        }

        public Builder temperature(Double value) {
            temperature = value;
            return this;
        }

        public Builder maxTokens(Integer value) {
            maxTokens = value;
            return this;
        }

        public Builder reasoning(ThinkingLevel value) {
            reasoning = value;
            return this;
        }

        public Builder toolChoice(String value) {
            toolChoice = value;
            return this;
        }

        public Builder sessionId(String value) {
            sessionId = value;
            return this;
        }

        public Builder signal(CancellationToken value) {
            signal = value;
            return this;
        }

        public Builder header(String name, String value) {
            if (headers == null) {
                headers = new LinkedHashMap<>();
            }
            headers.put(name, value);
            return this;
        }

        public Builder headers(Map<String, String> values) {
            if (values != null) {
                if (headers == null) {
                    headers = new LinkedHashMap<>();
                }
                headers.putAll(values);
            }
            return this;
        }

        public Builder env(String name, String value) {
            if (env == null) {
                env = new LinkedHashMap<>();
            }
            env.put(name, value);
            return this;
        }

        public Builder timeoutMs(Long value) {
            timeoutMs = value;
            return this;
        }

        public Builder maxRetries(Integer value) {
            maxRetries = value;
            return this;
        }

        public Builder thinkingBudget(ThinkingLevel level, Integer tokens) {
            if (thinkingBudgets == null) {
                thinkingBudgets = new LinkedHashMap<>();
            }
            thinkingBudgets.put(level, tokens);
            return this;
        }

        public Builder transport(String value) { transport = value; return this; }
        public Builder websocketConnectTimeoutMs(long value) { websocketConnectTimeoutMs = value; return this; }

        public Builder deferred(Object value) { deferred = value; return this; }
        public Builder transformHeaders(java.util.function.UnaryOperator<java.util.Map<String, String>> value) { transformHeaders = value; return this; }
        public Builder onPayload(java.util.function.BiFunction<Object, Model, Object> value) { onPayload = value; return this; }
        public Builder onResponse(java.util.function.BiConsumer<ProviderResponse, Model> value) { onResponse = value; return this; }
        public Builder onProviderStreamEvent(java.util.function.BiConsumer<Object, Model> value) { onProviderStreamEvent = value; return this; }

        public Builder cacheRetention(String value) {
            cacheRetention = value;
            return this;
        }

        public StreamOptions build() {
            StreamOptions options = new StreamOptions();
            options.apiKey = apiKey;
            options.temperature = temperature;
            options.maxTokens = maxTokens;
            options.reasoning = reasoning;
            options.toolChoice = toolChoice;
            options.sessionId = sessionId;
            options.signal = signal;
            options.headers = headers;
            options.env = env;
            options.timeoutMs = timeoutMs;
            options.maxRetries = maxRetries;
            options.thinkingBudgets = thinkingBudgets;
            options.cacheRetention = cacheRetention;
            options.transport = transport;
            options.websocketConnectTimeoutMs = websocketConnectTimeoutMs;
            options.deferred = deferred;
            options.transformHeaders = transformHeaders;
            options.onPayload = onPayload;
            options.onResponse = onResponse;
            options.onProviderStreamEvent = onProviderStreamEvent;
            return options;
        }
    }
}