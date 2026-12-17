package welsione.pi.sdk.core;

import com.fasterxml.jackson.databind.node.ObjectNode;
import welsione.pi.sdk.agent.AgentTool;
import welsione.pi.sdk.agent.AgentToolResult;
import welsione.pi.sdk.agent.AgentTools;
import welsione.pi.sdk.mcp.McpManager;
import welsione.pi.sdk.util.Json;

import java.util.ArrayList;
import welsione.pi.sdk.ai.Content;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/** Built-in Java extension factories matching pi's exported MCP / tool-search extensions. */
public final class Extensions {

    private Extensions() {
    }

    /**
     * MCP extension factory: connects servers from mcp.json and registers their tools as
     * {@code mcp__<server>__<tool>}, closing clients on session_shutdown.
     */
    public static ExtensionFactory createMcpExtension() {
        return api -> {
            AgentSession session = api.getSession();
            McpManager manager = McpManager.connectDefaults(session.getAgentDir(), session.getCwd());
            for (AgentTool tool : manager.tools()) {
                api.registerTool(tool);
            }
            api.on("session_shutdown", event -> manager.close());
        };
    }

    /** Built-in JS extension factory loaded through the Node bridge from the pi package. */
    private static ExtensionFactory piBuiltinJsExtension(String relativeModulePath) {
        return api -> {
            if (!JsExtensionHost.isAvailable()) {
                return;
            }
            Path piPackage = JsExtensionHost.findPiPackage();
            Path module = piPackage.resolve(relativeModulePath);
            try {
                JsExtensionHost host = JsExtensionHost.start(List.of(module.toString()),
                        api.getSession().getCwd(), api.getSession().getAgentDir());
                registerJsHost(api, host);
            } catch (IOException e) {
                throw new RuntimeException("Could not load built-in JS extension " + relativeModulePath
                        + ": " + e.getMessage(), e);
            }
        };
    }

    /** Codemode extension: loads pi's built-in JS codemode extension through the Node bridge. */
    public static ExtensionFactory createCodemodeExtension() {
        return piBuiltinJsExtension("dist/extensions/codemode/index.js");
    }

    /** Register tools, commands, and event forwarding from a JS extension host onto an ExtensionAPI. */
    public static void registerJsHost(ExtensionAPI api, JsExtensionHost host) {
        for (JsExtensionHost.ExtensionMeta extension : host.metadata().extensions()) {
            for (JsExtensionHost.ToolMeta meta : extension.tools()) {
                api.registerTool(new AgentTool() {
                    @Override
                    public String name() {
                        return meta.name();
                    }

                    @Override
                    public String description() {
                        return meta.description();
                    }

                    @Override
                    public com.fasterxml.jackson.databind.JsonNode parameters() {
                        return meta.parameters() == null ? Json.MAPPER.createObjectNode() : meta.parameters();
                    }

                    @Override
                    public AgentToolResult execute(String toolCallId, com.fasterxml.jackson.databind.JsonNode args,
                                                   welsione.pi.sdk.util.CancellationToken signal,
                                                   java.util.function.Consumer<AgentToolResult> onUpdate) {
                        try {
                            com.fasterxml.jackson.databind.JsonNode result = host.executeTool(meta.name(), toolCallId, args);
                            List<Content> content = new ArrayList<>();
                            com.fasterxml.jackson.databind.JsonNode contentNode = result.path("content");
                            if (contentNode.isArray()) {
                                for (com.fasterxml.jackson.databind.JsonNode item : contentNode) {
                                    if (item.isObject() && item.has("type")) {
                                        content.add(Content.ContentDeserializer.contentFrom(item));
                                    } else {
                                        content.add(new Content.TextContent(item.asText("")));
                                    }
                                }
                            }
                            AgentToolResult toolResult = new AgentToolResult(content, result.get("details"));
                            toolResult.isError = result.path("isError").asBoolean(false);
                            return toolResult;
                        } catch (IOException e) {
                            return AgentToolResult.error("JS extension tool failed: " + e.getMessage());
                        }
                    }
                });
            }
            for (JsExtensionHost.CommandMeta command : extension.commands()) {
                api.registerCommand(command.name(), ctx -> {
                    try {
                        host.executeCommand(command.name(), ctx.args(), ctx.argv());
                    } catch (IOException e) {
                        throw new RuntimeException(e);
                    }
                });
            }
        }
        api.on("*", event -> {
            try {
                ObjectNode data = event.data.isEmpty()
                        ? Json.MAPPER.createObjectNode()
                        : (ObjectNode) Json.MAPPER.valueToTree(event.data);
                com.fasterxml.jackson.databind.JsonNode result = host.emitEvent(event.type, data);
                if (result != null) {
                    if (result.path("block").asBoolean(false)) {
                        event.block = true;
                        event.reason = result.path("reason").asText(null);
                    }
                    if (result.has("handled")) {
                        event.handled = result.path("handled").asBoolean(false);
                    }
                    if (result.isObject() && !result.isEmpty()) {
                        event.result = Json.toPlain(result);
                    }
                }
            } catch (IOException | RuntimeException ignored) {
                // Extension failures should not break the agent loop.
            }
        });
        api.on("session_shutdown", event -> host.close());
    }

    /** Tool search extension: registers a {@code tool_search} tool over the session's configured tools. */
    public static ExtensionFactory createToolSearchExtension() {
        return api -> {
            ObjectNode schema = Json.MAPPER.createObjectNode();
            schema.put("type", "object");
            ObjectNode props = schema.putObject("properties");
            props.putObject("query").put("type", "string").put("description", "Search query for tools");
            props.putObject("limit").put("type", "number").put("description", "Maximum results");
            ((com.fasterxml.jackson.databind.node.ArrayNode) schema.putArray("required")).add("query");
            AgentTool search = AgentTools.defineTool("tool_search",
                    "Search available tools by name or description", schema, args -> {
                        String query = args.path("query").asText("").toLowerCase(Locale.ROOT);
                        int limit = args.has("limit") ? args.path("limit").asInt(10) : 10;
                        String[] terms = query.trim().isEmpty() ? new String[0] : query.trim().split("\\s+");
                        List<String> matches = new ArrayList<>();
                        for (ToolInfo tool : api.getSession().getAllTools()) {
                            String haystack = (tool.name() + " " + (tool.description() == null ? "" : tool.description()))
                                    .toLowerCase(Locale.ROOT);
                            boolean match = terms.length == 0;
                            for (String term : terms) {
                                if (!term.isEmpty() && haystack.contains(term)) {
                                    match = true;
                                    break;
                                }
                            }
                            if (match) {
                                matches.add(tool.name() + ": " + (tool.description() == null ? "" : tool.description()));
                                if (matches.size() >= limit) {
                                    break;
                                }
                            }
                        }
                        if (matches.isEmpty()) {
                            return AgentToolResult.text("No matching tools found");
                        }
                        return AgentToolResult.text(String.join("\n", matches));
                    });
            api.registerTool(search);
        };
    }

    /** Built-in llama.cpp extension provider registration (factory). */
    public static ExtensionFactory createLlamaExtension() {
        return LlamaExtension.factory();
    }
}
