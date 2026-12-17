package welsione.pi.sdk.agent;

import com.fasterxml.jackson.databind.JsonNode;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Usage;

import java.util.List;

/**
 * Final or partial result produced by a tool, ported from pi's {@code AgentToolResult}.
 */
public final class AgentToolResult {

    /** Text or image content returned to the model. */
    public List<Content> content;
    /** Arbitrary structured details for logs or UI rendering. */
    public JsonNode details;
    /**
     * Machine-readable result matching the tool's output schema, for programmatic callers.
     * Not sent to the model; {@code content} remains the model-facing result.
     */
    public JsonNode structuredContent;
    /** Usage from the tool execution itself, if available. */
    public Usage usage;
    /**
     * Report a failure without throwing: the model sees {@code content} as an error result,
     * like a thrown error, but {@code details} and {@code structuredContent} are kept.
     */
    public boolean isError;
    /**
     * Hint that the agent should stop after the current tool batch. Early termination only
     * happens when every finalized tool result in the batch sets this to true.
     */
    public boolean terminate;

    public AgentToolResult() {
    }

    public AgentToolResult(List<Content> content, JsonNode details) {
        this.content = content;
        this.details = details;
    }

    public AgentToolResult(String text, JsonNode details) {
        this.content = List.of(new Content.TextContent(text));
        this.details = details;
    }

    /** A successful text result. */
    public static AgentToolResult text(String text) {
        return new AgentToolResult(List.of(new Content.TextContent(text)), null);
    }

    /** An error text result. */
    public static AgentToolResult error(String text) {
        AgentToolResult result = new AgentToolResult(List.of(new Content.TextContent(text)), null);
        result.isError = true;
        return result;
    }
}