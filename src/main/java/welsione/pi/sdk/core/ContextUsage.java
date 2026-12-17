package welsione.pi.sdk.core;

/** Current context token usage estimate for the active model. */
public record ContextUsage(Long tokens, int contextWindow, Double percent) {
}
