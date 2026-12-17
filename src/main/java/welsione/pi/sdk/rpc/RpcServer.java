package welsione.pi.sdk.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.ai.Message;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.Models;
import welsione.pi.sdk.ai.ThinkingLevel;
import welsione.pi.sdk.ai.Usage;
import welsione.pi.sdk.core.AgentSession;
import welsione.pi.sdk.core.AgentSessionEvent;
import welsione.pi.sdk.core.AgentSessionRuntime;
import welsione.pi.sdk.core.AgentSessionServices;
import welsione.pi.sdk.core.ContextUsage;
import welsione.pi.sdk.core.CreateAgentSessionRuntimeFactory;
import welsione.pi.sdk.core.CreateAgentSessionRuntimeResult;
import welsione.pi.sdk.core.Pi;
import welsione.pi.sdk.core.PromptOptions;
import welsione.pi.sdk.core.ScopedModel;
import welsione.pi.sdk.session.SessionEntry;
import welsione.pi.sdk.util.Json;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Headless JSONL RPC mode, ported from pi's {@code modes/rpc/rpc-mode.js}. Commands are
 * read from an input stream as JSON lines; responses and AgentSession events are written
 * through a line writer (typically stdout).
 */
public final class RpcServer implements AutoCloseable {

    /** Line-oriented JSON output sink (serializes compact JSON + newline). */
    @FunctionalInterface
    public interface Output {
        void write(JsonNode message);

        default void writeLine(JsonNode message) {
            synchronized (this) {
                write(message);
            }
        }
    }

    private final AgentSessionRuntime runtime;
    private final Output output;
    private AgentSession session;
    private Runnable unsubscribe;
    private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "pi-rpc-worker");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean closed = new AtomicBoolean(false);

    public RpcServer(AgentSessionRuntime runtime, Output output) {
        this.runtime = runtime;
        this.session = runtime.getSession();
        this.output = output;
        bindSession();
    }

    /** Output to a stream as JSON lines. */
    public static Output streamOutput(java.io.OutputStream out) {
        java.io.PrintWriter writer = new java.io.PrintWriter(
                new java.io.OutputStreamWriter(out, StandardCharsets.UTF_8), true);
        return message -> {
            writer.println(Json.stringify(message));
            writer.flush();
        };
    }

    private synchronized void bindSession() {
        if (unsubscribe != null) {
            unsubscribe.run();
            unsubscribe = null;
        }
        this.session = runtime.getSession();
        unsubscribe = session.subscribe(event -> {
            ObjectNode node = serializeEvent(event);
            output.writeLine(node);
        });
    }

    /** Read JSONL commands from {@code in} until EOF. */
    public void run(InputStream in) throws IOException {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (closed.get()) {
                    break;
                }
                if (line.isBlank()) {
                    continue;
                }
                JsonNode command;
                try {
                    command = Json.parse(line);
                } catch (RuntimeException e) {
                    continue;
                }
                ObjectNode response = dispatch(command);
                if (response != null) {
                    output.writeLine(response);
                }
            }
        }
    }

    /** Handle one RPC command synchronously (prompt is dispatched on a worker thread). */
    public ObjectNode dispatch(JsonNode command) {
        String type = command.path("type").asText("");
        JsonNode idNode = command.get("id");
        String id = idNode == null || idNode.isNull() ? null : idNode.asText();
        switch (type) {
            case "prompt": {
                String message = command.path("message").asText("");
                PromptOptions options = new PromptOptions();
                if (command.has("images") && command.get("images").isArray()) {
                    List<Content.ImageContent> images = new ArrayList<>();
                    for (JsonNode node : command.get("images")) {
                        try {
                            images.add((Content.ImageContent) Content.ContentDeserializer.contentFrom(node));
                        } catch (RuntimeException ignored) {
                            // Skip malformed image blocks.
                        }
                    }
                    options.images = images.isEmpty() ? null : images;
                }
                if (command.has("streamingBehavior") && command.get("streamingBehavior").isTextual()) {
                    options.streamingBehavior = command.get("streamingBehavior").asText();
                }
                try {
                    if (session.isStreaming() && options.streamingBehavior == null) {
                        return error(id, type, "Agent is already processing. Specify streamingBehavior to queue the message.");
                    }
                } catch (RuntimeException e) {
                    return error(id, type, e.getMessage());
                }
                executor.execute(() -> {
                    try {
                        session.prompt(message, options);
                    } catch (RuntimeException e) {
                        ObjectNode event = Json.MAPPER.createObjectNode();
                        event.put("type", "extension_error");
                        event.put("error", e.getMessage() == null ? e.toString() : e.getMessage());
                        output.writeLine(event);
                    }
                });
                ObjectNode data = Json.MAPPER.createObjectNode();
                data.put("disposition", "started");
                return success(id, type, data);
            }
            case "steer":
            case "follow_up": {
                String message = command.path("message").asText("");
                List<Content.ImageContent> images = imagesFrom(command.get("images"));
                String disposition = type.equals("steer")
                        ? session.steer(message, images)
                        : session.followUp(message, images);
                ObjectNode data = Json.MAPPER.createObjectNode();
                data.put("disposition", disposition);
                return success(id, type, data);
            }
            case "abort":
                session.abort().join();
                return success(id, type, null);
            case "clear_queue": {
                AgentSession.ClearQueueResult result = session.clearQueue();
                ObjectNode data = Json.MAPPER.createObjectNode();
                data.set("steering", Json.MAPPER.valueToTree(result.steering()));
                data.set("followUp", Json.MAPPER.valueToTree(result.followUp()));
                return success(id, type, data);
            }
            case "new_session": {
                AgentSessionRuntime.RuntimeResult result = runtime.newSession(
                        command.has("parentSession") ? command.get("parentSession").asText(null) : null, null);
                bindSession();
                ObjectNode data = Json.MAPPER.createObjectNode();
                data.put("cancelled", result.cancelled());
                return success(id, type, data);
            }
            case "get_state":
                return success(id, type, sessionState());
            case "set_model": {
                String provider = command.path("provider").asText("");
                String modelId = command.path("modelId").asText("");
                Model model = Models.getModel(provider, modelId);
                if (model == null) {
                    return error(id, type, "Model not found: " + provider + "/" + modelId);
                }
                session.setModel(model);
                return success(id, type, Json.MAPPER.valueToTree(model));
            }
            case "cycle_model": {
                var result = session.cycleModel();
                if (result == null) {
                    return success(id, type, null);
                }
                ObjectNode data = Json.MAPPER.createObjectNode();
                data.set("model", Json.MAPPER.valueToTree(result.model()));
                data.put("thinkingLevel", result.thinkingLevel().wire());
                data.put("isScoped", result.isScoped());
                return success(id, type, data);
            }
            case "get_available_models": {
                ObjectNode data = Json.MAPPER.createObjectNode();
                data.set("models", Json.MAPPER.valueToTree(session.getModelRuntime().getAvailableSnapshot()));
                return success(id, type, data);
            }
            case "set_thinking_level": {
                try {
                    session.setThinkingLevel(ThinkingLevel.fromWire(command.path("level").asText("off")));
                } catch (RuntimeException e) {
                    return error(id, type, e.getMessage());
                }
                return success(id, type, null);
            }
            case "cycle_thinking_level": {
                ThinkingLevel level = session.cycleThinkingLevel();
                if (level == null) {
                    return success(id, type, null);
                }
                ObjectNode data = Json.MAPPER.createObjectNode();
                data.put("level", level.wire());
                return success(id, type, data);
            }
            case "get_available_thinking_levels": {
                ObjectNode data = Json.MAPPER.createObjectNode();
                ArrayNode levels = data.putArray("levels");
                for (ThinkingLevel level : session.getAvailableThinkingLevels()) {
                    levels.add(level.wire());
                }
                return success(id, type, data);
            }
            case "set_steering_mode": {
                try {
                    session.setSteeringMode(command.path("mode").asText("one-at-a-time"));
                } catch (RuntimeException e) {
                    return error(id, type, e.getMessage());
                }
                return success(id, type, null);
            }
            case "set_follow_up_mode": {
                try {
                    session.setFollowUpMode(command.path("mode").asText("one-at-a-time"));
                } catch (RuntimeException e) {
                    return error(id, type, e.getMessage());
                }
                return success(id, type, null);
            }
            case "compact": {
                try {
                    var result = session.compact(command.has("customInstructions")
                            ? command.get("customInstructions").asText(null) : null);
                    if (result == null) {
                        return success(id, type, null);
                    }
                    ObjectNode data = Json.MAPPER.createObjectNode();
                    data.put("summary", result.summary());
                    data.put("firstKeptEntryId", result.firstKeptEntryId());
                    data.put("tokensBefore", result.tokensBefore());
                    if (result.usage() != null) data.set("usage", Json.MAPPER.valueToTree(result.usage()));
                    return success(id, type, data);
                } catch (RuntimeException e) {
                    return error(id, type, e.getMessage());
                }
            }
            case "set_auto_compaction":
                session.setAutoCompactionEnabled(command.path("enabled").asBoolean(false));
                return success(id, type, null);
            case "set_auto_retry":
                session.setAutoRetryEnabled(command.path("enabled").asBoolean(false));
                return success(id, type, null);
            case "abort_retry":
                session.abortRetry();
                return success(id, type, null);
            case "bash": {
                var result = session.executeBash(command.path("command").asText(""), null,
                        command.path("excludeFromContext").asBoolean(false));
                ObjectNode data = Json.MAPPER.createObjectNode();
                data.put("output", result.output());
                if (result.exitCode() == null) data.putNull("exitCode"); else data.put("exitCode", result.exitCode());
                data.put("cancelled", result.cancelled());
                data.put("truncated", result.truncated());
                if (result.fullOutputPath() != null) data.put("fullOutputPath", result.fullOutputPath());
                return success(id, type, data);
            }
            case "abort_bash":
                session.abortBash();
                return success(id, type, null);
            case "get_session_stats":
                return success(id, type, statsJson());
            case "export_html": {
                java.nio.file.Path path = command.has("outputPath") && command.get("outputPath").isTextual()
                        ? java.nio.file.Path.of(command.get("outputPath").asText()) : null;
                java.nio.file.Path exported = session.exportToHtml(path);
                ObjectNode data = Json.MAPPER.createObjectNode();
                data.put("path", exported.toString());
                return success(id, type, data);
            }
            case "switch_session": {
                String path = command.path("sessionPath").asText("");
                try {
                    var result = runtime.switchSession(java.nio.file.Path.of(path));
                    bindSession();
                    ObjectNode data = Json.MAPPER.createObjectNode();
                    data.put("cancelled", result.cancelled());
                    return success(id, type, data);
                } catch (RuntimeException e) {
                    return error(id, type, e.getMessage());
                }
            }
            case "fork": {
                var result = runtime.fork(command.path("entryId").asText(""));
                bindSession();
                ObjectNode data = Json.MAPPER.createObjectNode();
                data.put("cancelled", result.cancelled());
                if (result.selectedText() != null) data.put("text", result.selectedText());
                return success(id, type, data);
            }
            case "clone": {
                String leafId = session.getSessionManager().getLeafId();
                if (leafId == null) {
                    return error(id, type, "Cannot clone session: no current entry selected");
                }
                var result = runtime.fork(leafId);
                bindSession();
                ObjectNode data = Json.MAPPER.createObjectNode();
                data.put("cancelled", result.cancelled());
                return success(id, type, data);
            }
            case "get_fork_messages": {
                ArrayNode messages = Json.MAPPER.createArrayNode();
                for (var item : session.getUserMessagesForForking()) {
                    ObjectNode node = messages.addObject();
                    node.put("entryId", item.entryId());
                    node.put("text", item.text());
                }
                ObjectNode data = Json.MAPPER.createObjectNode();
                data.set("messages", messages);
                return success(id, type, data);
            }
            case "get_entries": {
                List<SessionEntry> entries = session.getSessionManager().getEntries();
                ArrayNode array = Json.MAPPER.createArrayNode();
                if (command.has("since") && command.get("since").isTextual()) {
                    String since = command.get("since").asText();
                    int sinceIndex = -1;
                    for (int i = 0; i < entries.size(); i++) {
                        if (entries.get(i).id().equals(since)) {
                            sinceIndex = i;
                            break;
                        }
                    }
                    if (sinceIndex < 0) {
                        return error(id, type, "Entry not found: " + since);
                    }
                    entries = entries.subList(sinceIndex + 1, entries.size());
                }
                for (SessionEntry entry : entries) {
                    array.add(SessionEntry.SessionEntryCodec.toJson(entry));
                }
                ObjectNode data = Json.MAPPER.createObjectNode();
                data.set("entries", array);
                if (session.getSessionManager().getLeafId() == null) data.putNull("leafId");
                else data.put("leafId", session.getSessionManager().getLeafId());
                return success(id, type, data);
            }
            case "get_tree": {
                // SessionTreeNode serialization.
                ObjectNode data = Json.MAPPER.createObjectNode();
                ArrayNode tree = data.putArray("tree");
                for (var node : session.getSessionManager().getTree()) {
                    tree.add(treeJson(node));
                }
                if (session.getSessionManager().getLeafId() == null) data.putNull("leafId");
                else data.put("leafId", session.getSessionManager().getLeafId());
                return success(id, type, data);
            }
            case "get_last_assistant_text": {
                ObjectNode data = Json.MAPPER.createObjectNode();
                String text = session.getLastAssistantText();
                if (text == null) data.putNull("text"); else data.put("text", text);
                return success(id, type, data);
            }
            case "set_session_name": {
                String name = command.path("name").asText("").trim();
                if (name.isEmpty()) {
                    return error(id, type, "Session name cannot be empty");
                }
                session.setSessionName(name);
                return success(id, type, null);
            }
            case "get_messages": {
                ObjectNode data = Json.MAPPER.createObjectNode();
                data.set("messages", Json.MAPPER.valueToTree(session.getMessages()));
                return success(id, type, data);
            }
            case "get_commands": {
                ArrayNode commands = Json.MAPPER.createArrayNode();
                for (var template : session.getPromptTemplates()) {
                    ObjectNode node = commands.addObject();
                    node.put("name", template.name());
                    node.put("description", template.description());
                    node.put("source", "prompt");
                }
                for (var skill : session.getResourceLoader().getSkills().skills()) {
                    ObjectNode node = commands.addObject();
                    node.put("name", "skill:" + skill.name);
                    node.put("description", skill.description);
                    node.put("source", "skill");
                }
                ObjectNode data = Json.MAPPER.createObjectNode();
                data.set("commands", commands);
                return success(id, type, data);
            }
            default:
                return error(id, type, "Unknown command: " + type);
        }
    }

    private static List<Content.ImageContent> imagesFrom(JsonNode node) {
        if (node == null || !node.isArray()) {
            return null;
        }
        List<Content.ImageContent> images = new ArrayList<>();
        for (JsonNode item : node) {
            try {
                images.add((Content.ImageContent) Content.ContentDeserializer.contentFrom(item));
            } catch (RuntimeException ignored) {
                // Skip malformed images.
            }
        }
        return images.isEmpty() ? null : images;
    }

    private ObjectNode sessionState() {
        ObjectNode state = Json.MAPPER.createObjectNode();
        if (session.getModel() != null) state.set("model", Json.MAPPER.valueToTree(session.getModel()));
        state.put("thinkingLevel", session.getThinkingLevel().wire());
        state.put("isStreaming", session.isStreaming());
        state.put("isCompacting", session.isCompacting());
        state.put("steeringMode", session.getSteeringMode());
        state.put("followUpMode", session.getFollowUpMode());
        if (session.getSessionFile() == null) state.putNull("sessionFile");
        else state.put("sessionFile", session.getSessionFile().toString());
        state.put("sessionId", session.getSessionId());
        if (session.getSessionName() == null) state.putNull("sessionName");
        else state.put("sessionName", session.getSessionName());
        state.put("autoCompactionEnabled", session.getAutoCompactionEnabled());
        state.put("messageCount", session.getMessages().size());
        state.put("pendingMessageCount", session.getPendingMessageCount());
        return state;
    }

    private ObjectNode statsJson() {
        AgentSession.SessionStats stats = session.getSessionStats();
        ObjectNode data = Json.MAPPER.createObjectNode();
        if (stats.sessionFile == null) data.putNull("sessionFile"); else data.put("sessionFile", stats.sessionFile);
        data.put("sessionId", stats.sessionId);
        data.put("userMessages", stats.userMessages);
        data.put("assistantMessages", stats.assistantMessages);
        data.put("toolCalls", stats.toolCalls);
        data.put("toolResults", stats.toolResults);
        data.put("totalMessages", stats.totalMessages);
        ObjectNode tokens = data.putObject("tokens");
        tokens.put("input", stats.tokensInput);
        tokens.put("output", stats.tokensOutput);
        tokens.put("cacheRead", stats.tokensCacheRead);
        tokens.put("cacheWrite", stats.tokensCacheWrite);
        tokens.put("total", stats.tokensTotal);
        data.put("cost", stats.cost);
        if (stats.contextUsage != null) {
            ObjectNode usage = data.putObject("contextUsage");
            if (stats.contextUsage.tokens() == null) usage.putNull("tokens");
            else usage.put("tokens", stats.contextUsage.tokens());
            usage.put("contextWindow", stats.contextUsage.contextWindow());
            if (stats.contextUsage.percent() == null) usage.putNull("percent");
            else usage.put("percent", stats.contextUsage.percent());
        }
        return data;
    }

    private static ObjectNode treeJson(welsione.pi.sdk.session.SessionManager.SessionTreeNode node) {
        ObjectNode obj = Json.MAPPER.createObjectNode();
        obj.set("entry", SessionEntry.SessionEntryCodec.toJson(node.entry()));
        ArrayNode children = obj.putArray("children");
        for (var child : node.children()) {
            children.add(treeJson(child));
        }
        return obj;
    }

    private static ObjectNode success(String id, String command, JsonNode data) {
        ObjectNode response = Json.MAPPER.createObjectNode();
        if (id == null) response.putNull("id"); else response.put("id", id);
        response.put("type", "response");
        response.put("command", command);
        response.put("success", true);
        if (data != null) response.set("data", data);
        return response;
    }

    private static ObjectNode error(String id, String command, String message) {
        ObjectNode response = Json.MAPPER.createObjectNode();
        if (id == null) response.putNull("id"); else response.put("id", id);
        response.put("type", "response");
        response.put("command", command);
        response.put("success", false);
        response.put("error", message == null ? "Unknown error" : message);
        return response;
    }

    private static ObjectNode serializeEvent(AgentSessionEvent event) {
        ObjectNode node = Json.MAPPER.createObjectNode();
        String type = switch (event.type) {
            case AGENT_START -> "agent_start";
            case AGENT_END -> "agent_end";
            case TURN_START -> "turn_start";
            case TURN_END -> "turn_end";
            case MESSAGE_START -> "message_start";
            case MESSAGE_UPDATE -> "message_update";
            case MESSAGE_END -> "message_end";
            case TOOL_EXECUTION_START -> "tool_execution_start";
            case TOOL_EXECUTION_UPDATE -> "tool_execution_update";
            case TOOL_EXECUTION_END -> "tool_execution_end";
            case AGENT_SETTLED -> "agent_settled";
            case QUEUE_UPDATE -> "queue_update";
            case ENTRY_APPENDED -> "entry_appended";
            case MODEL_CHANGED -> "model_changed";
            case THINKING_LEVEL_CHANGED -> "thinking_level_changed";
            case SESSION_INFO_CHANGED -> "session_info_changed";
            default -> event.type.name().toLowerCase();
        };
        node.put("type", type);
        switch (event.type) {
            case AGENT_END -> {
                if (event.agentEvent instanceof welsione.pi.sdk.agent.AgentEvent.AgentEnd end) {
                    node.set("messages", Json.MAPPER.valueToTree(end.messages()));
                }
            }
            case TURN_END -> {
                if (event.agentEvent instanceof welsione.pi.sdk.agent.AgentEvent.TurnEnd end) {
                    node.set("message", Json.MAPPER.valueToTree(end.message()));
                    node.set("toolResults", Json.MAPPER.valueToTree(end.toolResults()));
                }
            }
            case MESSAGE_START -> {
                if (event.agentEvent instanceof welsione.pi.sdk.agent.AgentEvent.MessageStart start) {
                    node.set("message", Json.MAPPER.valueToTree(start.message()));
                }
            }
            case MESSAGE_UPDATE -> {
                if (event.agentEvent instanceof welsione.pi.sdk.agent.AgentEvent.MessageUpdate update) {
                    node.set("message", Json.MAPPER.valueToTree(update.message()));
                    node.set("assistantMessageEvent", Json.MAPPER.valueToTree(update.assistantMessageEvent()));
                }
            }
            case MESSAGE_END -> {
                if (event.agentEvent instanceof welsione.pi.sdk.agent.AgentEvent.MessageEnd end) {
                    node.set("message", Json.MAPPER.valueToTree(end.message()));
                }
            }
            case TOOL_EXECUTION_START -> {
                if (event.agentEvent instanceof welsione.pi.sdk.agent.AgentEvent.ToolExecutionStart start) {
                    node.put("toolCallId", start.toolCallId());
                    node.put("toolName", start.toolName());
                    node.set("args", start.args());
                }
            }
            case TOOL_EXECUTION_UPDATE -> {
                if (event.agentEvent instanceof welsione.pi.sdk.agent.AgentEvent.ToolExecutionUpdate update) {
                    node.put("toolCallId", update.toolCallId());
                    node.put("toolName", update.toolName());
                    node.set("args", update.args());
                    node.set("partialResult", Json.MAPPER.valueToTree(update.partialResult()));
                }
            }
            case TOOL_EXECUTION_END -> {
                if (event.agentEvent instanceof welsione.pi.sdk.agent.AgentEvent.ToolExecutionEnd end) {
                    node.put("toolCallId", end.toolCallId());
                    node.put("toolName", end.toolName());
                    node.set("result", Json.MAPPER.valueToTree(end.result()));
                    node.put("isError", end.isError());
                }
            }
            case AGENT_SETTLED -> node.put("aborted", event.aborted);
            case QUEUE_UPDATE -> {
                node.set("steering", Json.MAPPER.valueToTree(event.steering == null ? List.of() : event.steering));
                node.set("followUp", Json.MAPPER.valueToTree(event.followUp == null ? List.of() : event.followUp));
            }
            case ENTRY_APPENDED -> {
                if (event.entry != null) {
                    node.set("entry", SessionEntry.SessionEntryCodec.toJson(event.entry));
                }
            }
            case MODEL_CHANGED -> {
                node.put("provider", event.provider);
                node.put("modelId", event.modelId);
            }
            case THINKING_LEVEL_CHANGED -> {
                if (event.thinkingLevel != null) node.put("level", event.thinkingLevel.wire());
            }
            case SESSION_INFO_CHANGED -> {
                if (event.name == null) node.putNull("name"); else node.put("name", event.name);
            }
            default -> {
                // No extra fields.
            }
        }
        return node;
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            if (unsubscribe != null) {
                unsubscribe.run();
                unsubscribe = null;
            }
            executor.shutdownNow();
        }
    }
}
