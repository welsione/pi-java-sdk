package welsione.pi.sdk.agent;

import welsione.pi.sdk.ai.Message;

import java.util.ArrayList;
import java.util.List;

/**
 * Context snapshot passed into the low-level agent loop (pi's {@code AgentContext}).
 *
 * <p>The message list is a defensive copy but stays mutable: the loop appends messages and
 * replaces streamed partials in place, exactly like the TypeScript implementation.</p>
 */
public final class AgentContext {

    /** Transcript visible to the model. */
    public final List<Message> messages;
    /** Tools available for execution in this run. */
    public final List<AgentTool> tools;

    public AgentContext(List<Message> messages, List<AgentTool> tools) {
        this.messages = messages == null ? new ArrayList<>() : new ArrayList<>(messages);
        this.tools = tools == null ? new ArrayList<>() : new ArrayList<>(tools);
    }

    public static AgentContext of(List<Message> messages) {
        return new AgentContext(messages, List.of());
    }
}