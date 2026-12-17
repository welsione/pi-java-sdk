package welsione.pi.sdk.core;

import welsione.pi.sdk.agent.AgentTool;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.ThinkingLevel;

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
