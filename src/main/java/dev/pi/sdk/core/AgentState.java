package dev.pi.sdk.core;

import dev.pi.sdk.agent.AgentTool;
import dev.pi.sdk.ai.Message;
import dev.pi.sdk.ai.Model;
import dev.pi.sdk.ai.ThinkingLevel;

import java.util.List;
import java.util.Set;

/** Snapshot of agent state (pi's {@code AgentState}). */
public final class AgentState {
    public String systemPrompt;
    public Model model;
    public ThinkingLevel thinkingLevel;
    public List<AgentTool> tools;
    public List<Message> messages;
    public boolean isStreaming;
    public Message streamingMessage;
    public Set<String> pendingToolCalls;
    public String errorMessage;
}
