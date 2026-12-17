package welsione.pi.sdk.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import welsione.pi.sdk.util.Json;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Node bridge that loads pi's JS/TS extension files using the installed pi package's own
 * jiti loader and exposes their handlers, tools, and commands to the Java SDK.
 */
public final class JsExtensionHost implements AutoCloseable {

    public record ToolMeta(String name, String label, String description, JsonNode parameters) {
    }

    public record CommandMeta(String name, String description) {
    }

    public record ExtensionMeta(String path, List<String> handlers, List<ToolMeta> tools,
                                List<CommandMeta> commands) {
    }

    public record LoadResult(List<ExtensionMeta> extensions, List<String> errors) {
    }

    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "pi-js-extension-host");
        thread.setDaemon(true);
        return thread;
    });

    private final Process process;
    private final BufferedWriter stdin;
    private final Path scriptFile;
    private final AtomicInteger nextId = new AtomicInteger(1);
    private final Map<Integer, CompletableFuture<JsonNode>> pending = new ConcurrentHashMap<>();
    private final StringBuilder stderr = new StringBuilder();

    private JsExtensionHost(Process process, Path scriptFile) {
        this.process = process;
        this.scriptFile = scriptFile;
        this.stdin = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
    }

    /** Whether Node and the pi package are available for JS extension loading. */
    public static boolean isAvailable() {
        try {
            return findNode() != null && findPiPackage() != null;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String findNode() {
        for (String candidate : List.of("node")) {
            try {
                Process p = new ProcessBuilder(candidate, "--version").redirectErrorStream(true).start();
                if (p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0) {
                    return candidate;
                }
            } catch (Exception ignored) {
                // Try next candidate.
            }
        }
        return null;
    }

    public static Path findPiPackage() {
        String env = System.getenv("PI_NODE_PACKAGE_PATH");
        if (env != null && !env.isBlank()) {
            Path candidate = Path.of(env);
            if (isPiPackage(candidate)) {
                return candidate;
            }
        }
        List<String> candidates = new ArrayList<>();
        try {
            Process p = new ProcessBuilder("npm", "root", "-g").redirectErrorStream(true).start();
            String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            if (p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() == 0 && !output.isEmpty()) {
                candidates.add(output);
            }
        } catch (Exception ignored) {
            // Ignore npm lookup failure.
        }
        candidates.add("/usr/local/lib/node_modules");
        candidates.add("/opt/homebrew/lib/node_modules");
        for (String root : candidates) {
            Path candidate = Path.of(root).resolve("@earendil-works").resolve("pi-coding-agent");
            if (isPiPackage(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private static boolean isPiPackage(Path path) {
        return Files.isRegularFile(path.resolve("dist/core/extensions/loader.js"));
    }

    /** Start the Node bridge and load the configured/default extensions. */
    public static JsExtensionHost start(List<String> configuredPaths, Path cwd, Path agentDir) throws IOException {
        String node = findNode();
        Path piPackage = findPiPackage();
        if (node == null || piPackage == null) {
            throw new IOException("Node or pi package is not available for JS extension loading");
        }
        Path script = Files.createTempFile("pi-extension-bridge-", ".mjs");
        try (InputStream in = JsExtensionHost.class.getResourceAsStream("/welsione/pi/sdk/extensions/bridge.mjs")) {
            if (in == null) {
                throw new IOException("bridge.mjs resource missing");
            }
            Files.copy(in, script, StandardCopyOption.REPLACE_EXISTING);
        }
        Process process = new ProcessBuilder(node, script.toString(), piPackage.toString())
                .directory((cwd == null ? Path.of(".") : cwd).toFile())
                .start();
        JsExtensionHost host = new JsExtensionHost(process, script);
        host.startReaders();
        ObjectNode params = Json.MAPPER.createObjectNode();
        ArrayNode paths = params.putArray("paths");
        if (configuredPaths != null) {
            for (String p : configuredPaths) {
                paths.add(p);
            }
        }
        params.put("cwd", (cwd == null ? Path.of(".") : cwd).toAbsolutePath().normalize().toString());
        params.put("agentDir", (agentDir == null ? SettingsManager.agentDir() : agentDir).toAbsolutePath().normalize().toString());
        JsonNode result = host.request("load", params, 60_000);
        List<ExtensionMeta> metas = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        if (result != null && result.path("extensions").isArray()) {
            for (JsonNode ext : result.get("extensions")) {
                List<String> handlers = new ArrayList<>();
                for (JsonNode h : ext.path("handlers")) handlers.add(h.asText());
                List<ToolMeta> tools = new ArrayList<>();
                for (JsonNode t : ext.path("tools")) {
                    tools.add(new ToolMeta(t.path("name").asText(""), t.path("label").asText(""),
                            t.path("description").asText(""),
                            t.has("parameters") ? t.get("parameters") : Json.MAPPER.createObjectNode()));
                }
                List<CommandMeta> commands = new ArrayList<>();
                for (JsonNode c : ext.path("commands")) {
                    commands.add(new CommandMeta(c.path("name").asText(""), c.path("description").asText("")));
                }
                metas.add(new ExtensionMeta(ext.path("path").asText(""), handlers, tools, commands));
            }
        }
        if (result != null && result.path("errors").isArray()) {
            for (JsonNode e : result.get("errors")) {
                errors.add(e.path("path").asText("") + ": " + e.path("error").asText(""));
            }
        }
        host.metadata = new LoadResult(metas, errors);
        return host;
    }

    private volatile LoadResult metadata;

    public LoadResult metadata() {
        return metadata;
    }

    private void startReaders() {
        Thread stdoutReader = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isBlank()) continue;
                    try {
                        JsonNode message = Json.parse(line);
                        int id = message.path("id").asInt(-1);
                        CompletableFuture<JsonNode> future = pending.remove(id);
                        if (future == null) continue;
                        if (message.has("error")) {
                            future.completeExceptionally(new IOException(message.get("error").asText()));
                        } else {
                            future.complete(message.get("result"));
                        }
                    } catch (RuntimeException ignored) {
                        // Ignore non-protocol lines.
                    }
                }
            } catch (IOException ignored) {
                // Process ended.
            } finally {
                for (CompletableFuture<JsonNode> future : pending.values()) {
                    future.completeExceptionally(new IOException("JS extension host exited"));
                }
                pending.clear();
            }
        }, "pi-js-ext-stdout");
        stdoutReader.setDaemon(true);
        stdoutReader.start();
        Thread stderrReader = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    synchronized (stderr) {
                        if (stderr.length() > 4000) {
                            stderr.delete(0, stderr.length() - 2000);
                        }
                        stderr.append(line).append('\n');
                    }
                }
            } catch (IOException ignored) {
                // Process ended.
            }
        }, "pi-js-ext-stderr");
        stderrReader.setDaemon(true);
        stderrReader.start();
    }

    private synchronized JsonNode request(String method, ObjectNode params, long timeoutMs) throws IOException {
        int id = nextId.getAndIncrement();
        ObjectNode message = Json.MAPPER.createObjectNode();
        message.put("id", id);
        message.put("method", method);
        message.set("params", params == null ? Json.MAPPER.createObjectNode() : params);
        CompletableFuture<JsonNode> future = new CompletableFuture<>();
        pending.put(id, future);
        try {
            stdin.write(message.toString());
            stdin.write('\n');
            stdin.flush();
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            pending.remove(id);
            throw new IOException("JS extension host timed out on " + method + ". stderr: " + stderr, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted waiting for JS extension host", e);
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            if (cause instanceof IOException io) throw io;
            throw new IOException("JS extension host error: " + cause.getMessage(), cause);
        }
    }

    /** Dispatch an extension event to JS handlers and return merged result fields. */
    public JsonNode emitEvent(String type, ObjectNode eventData) throws IOException {
        ObjectNode params = Json.MAPPER.createObjectNode();
        ObjectNode event = eventData == null ? Json.MAPPER.createObjectNode() : eventData;
        event.put("type", type);
        params.set("event", event);
        return request("event", params, 30_000);
    }

    public JsonNode executeTool(String name, String toolCallId, JsonNode args) throws IOException {
        ObjectNode params = Json.MAPPER.createObjectNode();
        params.put("name", name);
        params.put("toolCallId", toolCallId);
        params.set("args", args == null ? Json.MAPPER.createObjectNode() : args);
        return request("tool", params, 120_000);
    }

    public void executeCommand(String name, String args, List<String> argv) throws IOException {
        ObjectNode params = Json.MAPPER.createObjectNode();
        params.put("name", name);
        params.put("args", args == null ? "" : args);
        ArrayNode list = params.putArray("argv");
        if (argv != null) for (String a : argv) list.add(a);
        request("command", params, 120_000);
    }

    @Override
    public void close() {
        try {
            request("shutdown", Json.MAPPER.createObjectNode(), 1000);
        } catch (Exception ignored) {
            // Best-effort shutdown.
        }
        try {
            stdin.close();
        } catch (IOException ignored) {
        }
        process.destroy();
        try {
            if (!process.waitFor(2, TimeUnit.SECONDS)) {
                process.destroyForcibly();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
        try {
            Files.deleteIfExists(scriptFile);
        } catch (IOException ignored) {
        }
    }
}
