package welsione.pi.sdk.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import welsione.pi.sdk.util.Json;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Client for the JSONL RPC protocol, aligned with pi's {@code RpcClient}. Works over
 * arbitrary streams; {@link #connect(InputStream, OutputStream)} attaches to an in-process
 * or piped RPC server.
 */
public final class RpcClient implements AutoCloseable {

    private final InputStream in;
    private final BufferedWriter out;
    private final AtomicInteger nextId = new AtomicInteger(1);
    private final Map<String, CompletableFuture<JsonNode>> pending = new ConcurrentHashMap<>();
    private final List<Consumer<JsonNode>> eventListeners = new CopyOnWriteArrayList<>();
    private final Thread reader;
    private volatile String lastError;

    public RpcClient(InputStream in, OutputStream out) {
        this.in = in;
        this.out = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
        this.reader = new Thread(this::readLoop, "pi-rpc-client-reader");
        this.reader.setDaemon(true);
        this.reader.start();
    }

    public static RpcClient connect(InputStream in, OutputStream out) {
        return new RpcClient(in, out);
    }

    private void readLoop() {
        try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isBlank()) continue;
                JsonNode message;
                try {
                    message = Json.parse(line);
                } catch (RuntimeException e) {
                    continue;
                }
                if ("response".equals(message.path("type").asText())) {
                    String id = message.path("id").asText(null);
                    CompletableFuture<JsonNode> future = id == null ? null : pending.remove(id);
                    if (future != null) {
                        if (message.path("success").asBoolean(false)) {
                            future.complete(message.has("data") ? message.get("data") : Json.MAPPER.nullNode());
                        } else {
                            String error = message.path("error").asText("RPC request failed");
                            future.completeExceptionally(new IllegalStateException(error));
                            lastError = error;
                        }
                    }
                } else {
                    for (Consumer<JsonNode> listener : eventListeners) {
                        try {
                            listener.accept(message);
                        } catch (RuntimeException ignored) {
                            // Listener failure must not kill the reader.
                        }
                    }
                }
            }
        } catch (IOException ignored) {
            // Stream closed.
        } finally {
            for (CompletableFuture<JsonNode> future : pending.values()) {
                future.completeExceptionally(new IOException("RPC connection closed"));
            }
            pending.clear();
        }
    }

    /** Subscribe to agent events; returns an unsubscribe callback. */
    public Runnable onEvent(Consumer<JsonNode> listener) {
        eventListeners.add(listener);
        return () -> eventListeners.remove(listener);
    }

    public String getStderr() {
        return lastError;
    }

    /** Send a command and wait for its response data. */
    public JsonNode request(ObjectNode command) {
        String id = String.valueOf(nextId.getAndIncrement());
        command.put("id", id);
        CompletableFuture<JsonNode> future = new CompletableFuture<>();
        pending.put(id, future);
        try {
            synchronized (out) {
                out.write(command.toString());
                out.write('\n');
                out.flush();
            }
        } catch (IOException e) {
            pending.remove(id);
            throw new IllegalStateException("Could not write RPC command: " + e.getMessage(), e);
        }
        try {
            return future.get(120, TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new IllegalStateException(cause.getMessage() == null ? cause.toString() : cause.getMessage(), cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted waiting for RPC response", e);
        } catch (java.util.concurrent.TimeoutException e) {
            pending.remove(id);
            throw new IllegalStateException("RPC request timed out", e);
        }
    }

    private ObjectNode command(String type) {
        ObjectNode node = Json.MAPPER.createObjectNode();
        node.put("type", type);
        return node;
    }

    public String prompt(String message, List<JsonNode> images, String streamingBehavior) {
        ObjectNode cmd = command("prompt");
        cmd.put("message", message);
        if (images != null) cmd.set("images", Json.MAPPER.valueToTree(images));
        if (streamingBehavior != null) cmd.put("streamingBehavior", streamingBehavior);
        JsonNode data = request(cmd);
        return data.path("disposition").asText("started");
    }

    public String prompt(String message) {
        return prompt(message, null, null);
    }

    public String steer(String message) {
        ObjectNode cmd = command("steer");
        cmd.put("message", message);
        return request(cmd).path("disposition").asText("queued");
    }

    public String followUp(String message) {
        ObjectNode cmd = command("follow_up");
        cmd.put("message", message);
        return request(cmd).path("disposition").asText("queued");
    }

    public void abort() {
        request(command("abort"));
    }

    public JsonNode clearQueue() {
        return request(command("clear_queue"));
    }

    public JsonNode newSession() {
        return request(command("new_session"));
    }

    public JsonNode getState() {
        return request(command("get_state"));
    }

    public JsonNode setModel(String provider, String modelId) {
        ObjectNode cmd = command("set_model");
        cmd.put("provider", provider);
        cmd.put("modelId", modelId);
        return request(cmd);
    }

    public JsonNode cycleModel() {
        return request(command("cycle_model"));
    }

    public JsonNode getAvailableModels() {
        return request(command("get_available_models"));
    }

    public void setThinkingLevel(String level) {
        ObjectNode cmd = command("set_thinking_level");
        cmd.put("level", level);
        request(cmd);
    }

    public JsonNode cycleThinkingLevel() {
        return request(command("cycle_thinking_level"));
    }

    public JsonNode getAvailableThinkingLevels() {
        return request(command("get_available_thinking_levels"));
    }

    public void setSteeringMode(String mode) {
        ObjectNode cmd = command("set_steering_mode");
        cmd.put("mode", mode);
        request(cmd);
    }

    public void setFollowUpMode(String mode) {
        ObjectNode cmd = command("set_follow_up_mode");
        cmd.put("mode", mode);
        request(cmd);
    }

    public JsonNode compact(String customInstructions) {
        ObjectNode cmd = command("compact");
        if (customInstructions != null) cmd.put("customInstructions", customInstructions);
        return request(cmd);
    }

    public void setAutoCompaction(boolean enabled) {
        ObjectNode cmd = command("set_auto_compaction");
        cmd.put("enabled", enabled);
        request(cmd);
    }

    public void setAutoRetry(boolean enabled) {
        ObjectNode cmd = command("set_auto_retry");
        cmd.put("enabled", enabled);
        request(cmd);
    }

    public void abortRetry() {
        request(command("abort_retry"));
    }

    public JsonNode bash(String command) {
        ObjectNode cmd = command("bash");
        cmd.put("command", command);
        return request(cmd);
    }

    public void abortBash() {
        request(command("abort_bash"));
    }

    public JsonNode getSessionStats() {
        return request(command("get_session_stats"));
    }

    public JsonNode exportHtml() {
        return request(command("export_html"));
    }

    public JsonNode switchSession(String sessionPath) {
        ObjectNode cmd = command("switch_session");
        cmd.put("sessionPath", sessionPath);
        return request(cmd);
    }

    public JsonNode fork(String entryId) {
        ObjectNode cmd = command("fork");
        cmd.put("entryId", entryId);
        return request(cmd);
    }

    public JsonNode cloneSession() {
        return request(command("clone"));
    }

    public JsonNode getForkMessages() {
        return request(command("get_fork_messages"));
    }

    public JsonNode getEntries() {
        return request(command("get_entries"));
    }

    public JsonNode getTree() {
        return request(command("get_tree"));
    }

    public JsonNode getLastAssistantText() {
        return request(command("get_last_assistant_text"));
    }

    public void setSessionName(String name) {
        ObjectNode cmd = command("set_session_name");
        cmd.put("name", name);
        request(cmd);
    }

    public JsonNode getMessages() {
        return request(command("get_messages"));
    }

    public JsonNode getCommands() {
        return request(command("get_commands"));
    }

    @Override
    public void close() {
        try {
            out.close();
        } catch (IOException ignored) {
        }
        try {
            in.close();
        } catch (IOException ignored) {
        }
        reader.interrupt();
        for (CompletableFuture<JsonNode> future : pending.values()) {
            future.completeExceptionally(new IOException("RPC client closed"));
        }
        pending.clear();
        eventListeners.clear();
    }
}
