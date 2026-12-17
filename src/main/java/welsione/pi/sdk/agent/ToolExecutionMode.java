package welsione.pi.sdk.agent;

/** How tool calls from one assistant message are executed (pi's {@code ToolExecutionMode}). */
public enum ToolExecutionMode {
    /** Each tool call is prepared, executed, and finalized before the next starts. */
    SEQUENTIAL,
    /** Tool calls are prepared sequentially, then allowed tools execute concurrently. */
    PARALLEL
}