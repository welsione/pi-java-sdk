package welsione.pi.sdk.agent;

import com.fasterxml.jackson.databind.JsonNode;
import welsione.pi.sdk.ai.AssistantMessageEvent;
import welsione.pi.sdk.ai.Message;

import java.util.List;

/**
 * Events emitted by the {@link Agent} for UI updates, ported from pi's {@code AgentEvent}.
 *
 * <p>{@code AgentEnd} is the last event emitted for a run, but the agent becomes idle only
 * after all listeners for that event finish.</p>
 */
public sealed interface AgentEvent {

    /** A run started. */
    record AgentStart() implements AgentEvent {
    }

    /** A run ended with all messages it produced. */
    record AgentEnd(List<Message> messages) implements AgentEvent {
    }

    /** A conversational turn started. */
    record TurnStart() implements AgentEvent {
    }

    /** A turn ended: the assistant message and its tool results. */
    record TurnEnd(Message message, List<Message> toolResults) implements AgentEvent {
    }

    /** A message started streaming (or was appended, for non-streamed messages). */
    record MessageStart(Message message) implements AgentEvent {
    }

    /** A streamed update of the live partial message. */
    record MessageUpdate(Message message, AssistantMessageEvent assistantMessageEvent) implements AgentEvent {
    }

    /** A message finished; {@code message} is authoritative. */
    record MessageEnd(Message message) implements AgentEvent {
    }

    /** A tool call started executing. */
    record ToolExecutionStart(String toolCallId, String toolName, JsonNode args) implements AgentEvent {
    }

    /** A tool call streamed a partial result. */
    record ToolExecutionUpdate(String toolCallId, String toolName, JsonNode args, AgentToolResult partialResult) implements AgentEvent {
    }

    /** A tool call finished. {@code durationMs} is absent when the tool did not run. */
    record ToolExecutionEnd(String toolCallId, String toolName, AgentToolResult result, boolean isError, Long durationMs) implements AgentEvent {
    }
}