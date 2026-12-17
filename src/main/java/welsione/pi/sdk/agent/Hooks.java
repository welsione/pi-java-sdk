package welsione.pi.sdk.agent;

import com.fasterxml.jackson.databind.JsonNode;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Usage;

import java.util.List;

/**
 * Tool-call hooks and lifecycle callbacks, ported from pi-agent-core's hook types.
 */
public final class Hooks {

    private Hooks() {
    }

    /** Context passed to {@link BeforeToolCall}. */
    public record BeforeToolCallContext(Message.AssistantMessage assistantMessage,
                                        Content.ToolCall toolCall,
                                        JsonNode args,
                                        AgentContext context) {
    }

    /** Result of {@link BeforeToolCall}: {@code block} prevents execution. */
    public record BeforeToolCallResult(Boolean block, String reason, Boolean terminate) {
        public static BeforeToolCallResult allow() {
            return new BeforeToolCallResult(false, null, null);
        }

        public static BeforeToolCallResult block(String reason) {
            return new BeforeToolCallResult(true, reason, null);
        }

        public static BeforeToolCallResult block(String reason, boolean terminate) {
            return new BeforeToolCallResult(true, reason, terminate);
        }
    }

    /** Callback invoked before a tool executes, after arguments have been validated. */
    @FunctionalInterface
    public interface BeforeToolCall {
        BeforeToolCallResult apply(BeforeToolCallContext context);
    }

    /** Context passed to {@link AfterToolCall}. */
    public record AfterToolCallContext(Message.AssistantMessage assistantMessage,
                                       Content.ToolCall toolCall,
                                       JsonNode args,
                                       AgentToolResult result,
                                       boolean isError,
                                       AgentContext context) {
    }

    /**
     * Partial override returned from {@link AfterToolCall}. Merge semantics are
     * field-by-field: provided fields replace the executed result's fields in full;
     * omitted fields keep the original values.
     */
    public static final class AfterToolCallResult {
        public List<Content> content;
        public JsonNode details;
        public JsonNode structuredContent;
        public Boolean isError;
        public Usage usage;
        public Boolean terminate;

        public AfterToolCallResult content(List<Content> value) {
            content = value;
            return this;
        }

        public AfterToolCallResult details(JsonNode value) {
            details = value;
            return this;
        }

        public AfterToolCallResult isError(Boolean value) {
            isError = value;
            return this;
        }

        public AfterToolCallResult usage(Usage value) {
            usage = value;
            return this;
        }

        public AfterToolCallResult terminate(Boolean value) {
            terminate = value;
            return this;
        }

        public AfterToolCallResult structuredContent(JsonNode value) {
            structuredContent = value;
            return this;
        }
    }

    /** Callback invoked after a tool finishes, before its end event is emitted. */
    @FunctionalInterface
    public interface AfterToolCall {
        AfterToolCallResult apply(AfterToolCallContext context);
    }

    /** Context passed to {@link FinishTurn}. */
    public record TurnContext(Message.AssistantMessage message,
                              List<Message> toolResults,
                              AgentContext context,
                              List<Message> newMessages) {
    }

    /** Decision returned by {@link FinishTurn}; {@code null} preserves normal scheduling. */
    public record TurnDecision(String action) {
        public static TurnDecision continueRun() {
            return new TurnDecision("continue");
        }

        public static TurnDecision end() {
            return new TurnDecision("end");
        }
    }

    /**
     * Called after a completed assistant turn and all of its tool-result messages, but before
     * {@code turn_end}. {@code end} ends the run without polling queues; {@code continue}
     * ensures one next provider request.
     */
    @FunctionalInterface
    public interface FinishTurn {
        TurnDecision apply(TurnContext turn);
    }

    /** Replacement runtime state for the provider request being prepared. */
    public static final class RequestUpdate {
        public AgentContext context;
        public welsione.pi.sdk.ai.Model model;
        public welsione.pi.sdk.ai.ThinkingLevel thinkingLevel;

        public RequestUpdate context(AgentContext value) {
            context = value;
            return this;
        }

        public RequestUpdate model(welsione.pi.sdk.ai.Model value) {
            model = value;
            return this;
        }

        public RequestUpdate thinkingLevel(welsione.pi.sdk.ai.ThinkingLevel value) {
            thinkingLevel = value;
            return this;
        }
    }

    /** Called immediately before every conversational provider request, including the first. */
    @FunctionalInterface
    public interface PrepareRequest {
        RequestUpdate apply(AgentContext context, welsione.pi.sdk.ai.Model model, welsione.pi.sdk.ai.ThinkingLevel thinkingLevel);
    }

    /** Replacement runtime state used before starting another provider request. */
    public static final class TurnUpdate {
        public AgentContext context;
        public List<Message> messages;
        public welsione.pi.sdk.ai.Model model;
        public welsione.pi.sdk.ai.ThinkingLevel thinkingLevel;

        public TurnUpdate context(AgentContext value) {
            context = value;
            return this;
        }

        public TurnUpdate messages(List<Message> value) {
            messages = value;
            return this;
        }

        public TurnUpdate model(welsione.pi.sdk.ai.Model value) {
            model = value;
            return this;
        }

        public TurnUpdate thinkingLevel(welsione.pi.sdk.ai.ThinkingLevel value) {
            thinkingLevel = value;
            return this;
        }
    }

    /** Called after {@code turn_end} when the loop will continue, before the next turn starts. */
    @FunctionalInterface
    public interface PrepareNextTurn {
        TurnUpdate apply(TurnContext turn);
    }
}