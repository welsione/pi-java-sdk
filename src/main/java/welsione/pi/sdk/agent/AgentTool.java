package welsione.pi.sdk.agent;

import com.fasterxml.jackson.databind.JsonNode;
import welsione.pi.sdk.ai.Tool;
import welsione.pi.sdk.util.CancellationToken;

import java.util.function.Consumer;

/**
 * An executable tool, ported from pi-agent-core's {@code AgentTool}.
 *
 * <p>{@code execute} throws on failure or returns a result with {@code isError} set; it must
 * not only describe the failure in {@code content}. Partial execution updates are streamed
 * through the {@code onUpdate} callback.</p>
 */
public interface AgentTool {

    /** Tool name as declared to the model. */
    String name();

    /** Tool description as declared to the model. */
    String description();

    /** JSON Schema of the tool's arguments. */
    JsonNode parameters();

    /** Human-readable label for UI display. Defaults to the tool name. */
    default String label() {
        return name();
    }

    /** Per-tool execution mode override; {@code null} uses the loop default. */
    default ToolExecutionMode executionMode() {
        return null;
    }

    /**
     * Optional compatibility shim for raw tool-call arguments before schema validation.
     * The default returns the arguments unchanged.
     */
    default JsonNode prepareArguments(JsonNode args) {
        return args;
    }

    /**
     * Execute the tool call.
     *
     * @param toolCallId the id of the tool call being executed
     * @param args       validated (and coerced) arguments
     * @param signal     cancellation signal for the current run
     * @param onUpdate   callback for partial execution updates
     */
    AgentToolResult execute(String toolCallId, JsonNode args, CancellationToken signal, Consumer<AgentToolResult> onUpdate);

    /** Convert to a transcript/declaration {@link Tool} (executable fields are dropped). */
    default Tool toTool() {
        Tool tool = new Tool();
        tool.name = name();
        tool.description = description();
        tool.parameters = parameters() == null ? null : welsione.pi.sdk.util.Json.canonical(parameters());
        return tool;
    }
}