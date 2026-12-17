package welsione.pi.sdk.core;

import com.fasterxml.jackson.databind.JsonNode;
import welsione.pi.sdk.agent.AgentEvent;
import welsione.pi.sdk.ai.ThinkingLevel;
import welsione.pi.sdk.session.SessionEntry;

/**
 * Session-level events, ported from pi's {@code AgentSessionEvent}: the core
 * {@link AgentEvent} stream plus session-specific events (settled, queue updates,
 * appended entries, model/thinking-level/name changes).
 */
public final class AgentSessionEvent {

    /** Event type discriminator. */
    public enum Type {
        AGENT_START,
        AGENT_END,
        TURN_START,
        TURN_END,
        MESSAGE_START,
        MESSAGE_UPDATE,
        MESSAGE_END,
        TOOL_EXECUTION_START,
        TOOL_EXECUTION_UPDATE,
        TOOL_EXECUTION_END,
        AGENT_SETTLED,
        QUEUE_UPDATE,
        ENTRY_APPENDED,
        MODEL_CHANGED,
        THINKING_LEVEL_CHANGED,
        SESSION_INFO_CHANGED,
        COMPACTION_START,
        COMPACTION_END,
        AUTO_COMPACTION_START,
        AUTO_COMPACTION_END,
        BASH_EXECUTION_UPDATE,
        AUTO_RETRY_START,
        AUTO_RETRY_END,
        NOTIFICATION,
        EXTENSION_UI_REQUEST
    }

    /** The core agent event for agent-stream types; {@code null} for session-specific types. */
    public final AgentEvent agentEvent;
    public final Type type;

    // Agent-settled.
    public final boolean aborted;

    // Queue-update.
    public final java.util.List<String> steering;
    public final java.util.List<String> followUp;

    // Entry-appended.
    public final SessionEntry entry;

    // Model-changed.
    public final String provider;
    public final String modelId;

    // Thinking-level-changed.
    public final ThinkingLevel thinkingLevel;

    // Session-info-changed.
    public final String name;

    // Auto-retry events.
    public final Integer attempt;
    public final Integer maxAttempts;
    public final Long delayMs;
    public final String errorMessage;
    public final Boolean success;
    public final String finalError;
    public final String message;
    public final String level;
    public final ExtensionUIContext.Request uiRequest;

    private AgentSessionEvent(Type type, AgentEvent agentEvent, boolean aborted,
                              java.util.List<String> steering, java.util.List<String> followUp,
                              SessionEntry entry, String provider, String modelId,
                              ThinkingLevel thinkingLevel, String name) {
        this(type, agentEvent, aborted, steering, followUp, entry, provider, modelId, thinkingLevel, name,
                null, null, null, null, null, null, null, null, null);
    }

    private AgentSessionEvent(Type type, AgentEvent agentEvent, boolean aborted,
                              java.util.List<String> steering, java.util.List<String> followUp,
                              SessionEntry entry, String provider, String modelId,
                              ThinkingLevel thinkingLevel, String name, Integer attempt, Integer maxAttempts,
                              Long delayMs, String errorMessage, Boolean success, String finalError,
                              String message, String level, ExtensionUIContext.Request uiRequest) {
        this.type = type;
        this.agentEvent = agentEvent;
        this.aborted = aborted;
        this.steering = steering;
        this.followUp = followUp;
        this.entry = entry;
        this.provider = provider;
        this.modelId = modelId;
        this.thinkingLevel = thinkingLevel;
        this.name = name;
        this.attempt = attempt;
        this.maxAttempts = maxAttempts;
        this.delayMs = delayMs;
        this.errorMessage = errorMessage;
        this.success = success;
        this.finalError = finalError;
        this.message = message;
        this.level = level;
        this.uiRequest = uiRequest;
    }

    // ---- factories ----

    /** Wrap a core agent event. */
    public static AgentSessionEvent of(AgentEvent event) {
        Type type;
        if (event instanceof AgentEvent.AgentStart) {
            type = Type.AGENT_START;
        } else if (event instanceof AgentEvent.AgentEnd) {
            type = Type.AGENT_END;
        } else if (event instanceof AgentEvent.TurnStart) {
            type = Type.TURN_START;
        } else if (event instanceof AgentEvent.TurnEnd) {
            type = Type.TURN_END;
        } else if (event instanceof AgentEvent.MessageStart) {
            type = Type.MESSAGE_START;
        } else if (event instanceof AgentEvent.MessageUpdate) {
            type = Type.MESSAGE_UPDATE;
        } else if (event instanceof AgentEvent.MessageEnd) {
            type = Type.MESSAGE_END;
        } else if (event instanceof AgentEvent.ToolExecutionStart) {
            type = Type.TOOL_EXECUTION_START;
        } else if (event instanceof AgentEvent.ToolExecutionUpdate) {
            type = Type.TOOL_EXECUTION_UPDATE;
        } else if (event instanceof AgentEvent.ToolExecutionEnd) {
            type = Type.TOOL_EXECUTION_END;
        } else {
            throw new IllegalArgumentException("Unknown agent event: " + event);
        }
        return new AgentSessionEvent(type, event, false, null, null, null, null, null, null, null);
    }

    /** A payload-free session event of the given type. */
    public static AgentSessionEvent ofType(Type type) {
        return new AgentSessionEvent(type, null, false, null, null, null, null, null, null, null);
    }

    /** The run settled (all listeners finished). */
    public static AgentSessionEvent settled(boolean aborted) {
        return new AgentSessionEvent(Type.AGENT_SETTLED, null, aborted, null, null, null, null, null, null, null);
    }

    /** Queue contents changed. */
    public static AgentSessionEvent queueUpdate(java.util.List<String> steering, java.util.List<String> followUp) {
        return new AgentSessionEvent(Type.QUEUE_UPDATE, null, false, steering, followUp, null, null, null, null, null);
    }

    /** A session entry was appended. */
    public static AgentSessionEvent entryAppended(SessionEntry entry) {
        return new AgentSessionEvent(Type.ENTRY_APPENDED, null, false, null, null, entry, null, null, null, null);
    }

    /** The active model changed. */
    public static AgentSessionEvent modelChanged(String provider, String modelId) {
        return new AgentSessionEvent(Type.MODEL_CHANGED, null, false, null, null, null, provider, modelId, null, null);
    }

    /** The thinking level changed. */
    public static AgentSessionEvent thinkingLevelChanged(ThinkingLevel level) {
        return new AgentSessionEvent(Type.THINKING_LEVEL_CHANGED, null, false, null, null, null, null, null, level, null);
    }

    /** Auto-retry scheduled an attempt. */
    public static AgentSessionEvent autoRetryStart(int attempt, int maxAttempts, long delayMs, String errorMessage) {
        return new AgentSessionEvent(Type.AUTO_RETRY_START, null, false, null, null, null, null, null, null, null,
                attempt, maxAttempts, delayMs, errorMessage, null, null, null, null, null);
    }

    /** Auto-retry finished (success or final failure/cancellation). */
    public static AgentSessionEvent autoRetryEnd(boolean success, int attempt, String finalError) {
        return new AgentSessionEvent(Type.AUTO_RETRY_END, null, false, null, null, null, null, null, null, null,
                attempt, null, null, null, success, finalError, null, null, null);
    }

    /** Extension/session notification for UI or logs. */
    public static AgentSessionEvent notification(String message, String level) {
        return new AgentSessionEvent(Type.NOTIFICATION, null, false, null, null, null, null, null, null, null,
                null, null, null, null, null, null, message, level, null);
    }

    /** An extension requested a UI interaction (dialog/status/title/etc.). */
    public static AgentSessionEvent extensionUiRequest(ExtensionUIContext.Request request) {
        return new AgentSessionEvent(Type.EXTENSION_UI_REQUEST, null, false, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, request);
    }

    /** The session name changed. */
    public static AgentSessionEvent sessionInfoChanged(String name) {
        return new AgentSessionEvent(Type.SESSION_INFO_CHANGED, null, false, null, null, null, null, null, null, name);
    }

    @Override
    public String toString() {
        return "AgentSessionEvent{" + type + (agentEvent != null ? ", " + agentEvent.getClass().getSimpleName() : "") + "}";
    }
}