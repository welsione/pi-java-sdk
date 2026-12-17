package welsione.pi.sdk.agent;

import com.fasterxml.jackson.databind.JsonNode;

/** Helper for defining custom agent tools (pi's {@code defineTool}). */
public final class AgentTools {

    @FunctionalInterface
    public interface Executor {
        AgentToolResult execute(String toolCallId, JsonNode args,
                                welsione.pi.sdk.util.CancellationToken signal,
                                java.util.function.Consumer<AgentToolResult> onUpdate);
    }

    private AgentTools() {
    }

    /** Create an {@link AgentTool} from name, description, JSON Schema, and executor. */
    public static AgentTool defineTool(String name, String description, JsonNode parameters, Executor executor) {
        return new AgentTool() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String description() {
                return description;
            }

            @Override
            public JsonNode parameters() {
                return parameters == null ? welsione.pi.sdk.util.Json.MAPPER.createObjectNode() : parameters;
            }

            @Override
            public AgentToolResult execute(String toolCallId, JsonNode args,
                                           welsione.pi.sdk.util.CancellationToken signal,
                                           java.util.function.Consumer<AgentToolResult> onUpdate) {
                return executor.execute(toolCallId, args, signal, onUpdate);
            }
        };
    }

    /** Overload with a simple args-only function. */
    public static AgentTool defineTool(String name, String description, JsonNode parameters,
                                       java.util.function.Function<JsonNode, AgentToolResult> handler) {
        return defineTool(name, description, parameters,
                (toolCallId, args, signal, onUpdate) -> handler.apply(args));
    }
}
