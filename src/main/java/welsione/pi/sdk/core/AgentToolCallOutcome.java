package welsione.pi.sdk.core;

import welsione.pi.sdk.agent.AgentToolResult;
import welsione.pi.sdk.ai.Content;

/** Final outcome of a nested/extension tool call (pi's {@code AgentToolCallOutcome}). */
public final class AgentToolCallOutcome {
    public Content.ToolCall toolCall;
    public AgentToolResult result;
    public boolean isError;
    public Long durationMs;
}
