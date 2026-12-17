package dev.pi.sdk.core;

import dev.pi.sdk.agent.AgentToolResult;
import dev.pi.sdk.ai.Content;

/** Final outcome of a nested/extension tool call (pi's {@code AgentToolCallOutcome}). */
public final class AgentToolCallOutcome {
    public Content.ToolCall toolCall;
    public AgentToolResult result;
    public boolean isError;
    public Long durationMs;
}
