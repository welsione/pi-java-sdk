package welsione.pi.sdk.ai;

import java.util.List;

/**
 * Event protocol for {@link AssistantMessageEventStream}, ported from pi's
 * {@code AssistantMessageEvent}.
 *
 * <p>Successful streams emit {@link Start} before partial updates and terminate with
 * {@link Done}. Failures terminate with {@link Error}. {@code partial} is the shared
 * live response-so-far message, mutated in place by the provider as deltas arrive.</p>
 */
public sealed interface AssistantMessageEvent {

    /** The live partial message being streamed (shared, mutating). */
    Message.AssistantMessage partial();

    /** Stream opened; {@code partial} is the initial empty assistant message. */
    record Start(Message.AssistantMessage partial) implements AssistantMessageEvent {
    }

    /** A text block opened at {@code contentIndex}. */
    record TextStart(int contentIndex, Message.AssistantMessage partial) implements AssistantMessageEvent {
    }

    /** Text appended to the block at {@code contentIndex}. */
    record TextDelta(int contentIndex, String delta, Message.AssistantMessage partial) implements AssistantMessageEvent {
    }

    /** The text block at {@code contentIndex} finished. */
    record TextEnd(int contentIndex, String content, Message.AssistantMessage partial) implements AssistantMessageEvent {
    }

    /** A thinking block opened at {@code contentIndex}. */
    record ThinkingStart(int contentIndex, Message.AssistantMessage partial) implements AssistantMessageEvent {
    }

    /** Thinking appended to the block at {@code contentIndex}. */
    record ThinkingDelta(int contentIndex, String delta, Message.AssistantMessage partial) implements AssistantMessageEvent {
    }

    /** The thinking block at {@code contentIndex} finished. */
    record ThinkingEnd(int contentIndex, String content, Message.AssistantMessage partial) implements AssistantMessageEvent {
    }

    /** A tool call opened at {@code contentIndex}. */
    record ToolcallStart(int contentIndex, Message.AssistantMessage partial) implements AssistantMessageEvent {
    }

    /** Tool-call argument JSON appended to the call at {@code contentIndex}. */
    record ToolcallDelta(int contentIndex, String delta, Message.AssistantMessage partial) implements AssistantMessageEvent {
    }

    /** The tool call at {@code contentIndex} finished with its finalized arguments. */
    record ToolcallEnd(int contentIndex, Content.ToolCall toolCall, Message.AssistantMessage partial) implements AssistantMessageEvent {
    }

    /** Stream finished successfully. */
    record Done(StopReason reason, Message.AssistantMessage message) implements AssistantMessageEvent {
        @Override
        public Message.AssistantMessage partial() {
            return message;
        }
    }

    /** Stream failed or was aborted. */
    record Error(StopReason reason, Message.AssistantMessage error) implements AssistantMessageEvent {
        @Override
        public Message.AssistantMessage partial() {
            return error;
        }
    }

    /** Convenience: all text deltas concatenated (for quick consumers). */
    static String textOf(List<AssistantMessageEvent> events) {
        StringBuilder sb = new StringBuilder();
        for (AssistantMessageEvent event : events) {
            if (event instanceof TextDelta delta) {
                sb.append(delta.delta());
            }
        }
        return sb.toString();
    }
}