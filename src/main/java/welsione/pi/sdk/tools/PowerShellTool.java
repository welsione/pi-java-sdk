package welsione.pi.sdk.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import welsione.pi.sdk.agent.AgentTool;
import welsione.pi.sdk.agent.AgentToolResult;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.util.CancellationToken;
import welsione.pi.sdk.util.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** The {@code powershell} tool, ported from pi's {@code tools/powershell.js}. */
public final class PowerShellTool implements AgentTool {

    public static final long DEFAULT_TIMEOUT_SECONDS = 600;
    private final Path cwd;
    private final PowerShellToolOptions options;

    public PowerShellTool(Path cwd) {
        this(cwd, null);
    }

    public PowerShellTool(Path cwd, PowerShellToolOptions options) {
        this.cwd = cwd;
        this.options = options == null ? new PowerShellToolOptions() : options;
    }

    public PowerShellToolOptions getOptions() {
        return options;
    }

    @Override
    public String name() {
        return "powershell";
    }

    @Override
    public String description() {
        return "Execute PowerShell commands in the working directory";
    }

    @Override
    public JsonNode parameters() {
        var schema = ToolDefinition.objectSchema();
        ToolDefinition.stringProperty(schema, "command", "The PowerShell command to execute", true);
        ToolDefinition.numberProperty(schema, "timeout", "Timeout in seconds (default " + DEFAULT_TIMEOUT_SECONDS + ")");
        return schema;
    }

    private static String findShell() {
        for (String candidate : List.of("pwsh", "powershell")) {
            try {
                Process p = new ProcessBuilder(candidate, "-NoProfile", "-Command", "$PSVersionTable.PSVersion.Major")
                        .redirectErrorStream(true).start();
                if (p.waitFor(3, TimeUnit.SECONDS) && p.exitValue() == 0) {
                    return candidate;
                }
            } catch (Exception ignored) {
                // Try next candidate.
            }
        }
        return null;
    }

    @Override
    public AgentToolResult execute(String toolCallId, JsonNode args, CancellationToken signal,
                                   Consumer<AgentToolResult> onUpdate) {
        String command = args.path("command").asText(null);
        if (command == null || command.isBlank()) {
            return AgentToolResult.error("command is required");
        }
        long timeoutSeconds = args.has("timeout") && args.get("timeout").isNumber()
                ? args.get("timeout").asLong() : DEFAULT_TIMEOUT_SECONDS;
        if (options.operations != null) {
            return new BashTool(cwd, options).execute(toolCallId, args, signal, onUpdate);
        }
        String effectiveCommand = options.commandPrefix != null && !options.commandPrefix.isBlank()
                ? options.commandPrefix + "\n" + command : command;
        BashSpawnContext spawn = new BashSpawnContext(effectiveCommand, cwd.toString(), null);
        if (options.spawnHook != null) {
            spawn = options.spawnHook.apply(spawn);
            if (spawn == null) return AgentToolResult.error("Spawn hook returned null");
        }
        String shell = findShell();
        if (shell == null) {
            return AgentToolResult.error("PowerShell is not available on this system (pwsh/powershell not found)");
        }
        List<String> commandLine = List.of(shell, "-NoProfile", "-Command", spawn.command);
        ProcessBuilder builder = new ProcessBuilder(commandLine);
        builder.directory(spawn.cwd == null ? cwd.toFile() : new java.io.File(spawn.cwd));
        if (options.spawnHook != null && spawn.env != null) builder.environment().putAll(spawn.env);
        builder.redirectErrorStream(true);
        long startedAt = System.nanoTime();
        StringBuilder output = new StringBuilder();
        try {
            Process process = builder.start();
            Thread reader = new Thread(() -> {
                try (var br = new java.io.BufferedReader(new java.io.InputStreamReader(
                        process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        synchronized (output) {
                            output.append(line).append('\n');
                        }
                        if (onUpdate != null) {
                            AgentToolResult partial = new AgentToolResult();
                            partial.content = List.of(new Content.TextContent(output.toString()));
                            onUpdate.accept(partial);
                        }
                    }
                } catch (IOException ignored) {
                    // Process ended.
                }
            }, "pi-powershell-reader");
            reader.setDaemon(true);
            reader.start();
            boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                process.waitFor(5, TimeUnit.SECONDS);
                return AgentToolResult.error("Command timed out after " + timeoutSeconds + "s: " + command);
            }
            reader.join(2000);
            int exitCode = process.exitValue();
            String fullOutput;
            synchronized (output) {
                fullOutput = output.toString();
            }
            Truncate.TruncationResult truncation = Truncate.truncateTail(fullOutput,
                    Truncate.DEFAULT_MAX_LINES, Truncate.DEFAULT_MAX_BYTES);
            String fullPath = null;
            if (truncation.truncated) {
                try {
                    Path dir = Files.createTempDirectory("pi-powershell-");
                    Path file = dir.resolve("output.log");
                    Files.writeString(file, fullOutput, StandardCharsets.UTF_8);
                    file.toFile().deleteOnExit();
                    fullPath = file.toString();
                } catch (IOException ignored) {
                    // Keep truncated output without a file path.
                }
            }
            StringBuilder text = new StringBuilder("$ ").append(command).append('\n').append(truncation.content);
            if (truncation.truncated) {
                text.append(fullPath != null ? "\n\n[Output truncated. Full output: " + fullPath + "]"
                        : "\n\n[Output truncated]");
            }
            if (exitCode != 0) {
                text.append("\n\nCommand exited with code ").append(exitCode);
            }
            ObjectNode details = Json.MAPPER.createObjectNode();
            details.put("output", fullOutput);
            details.put("truncated", truncation.truncated);
            details.put("exit_code", exitCode);
            AgentToolResult result = new AgentToolResult(
                    new ArrayList<>(List.of(new Content.TextContent(text.toString()))), details);
            result.isError = exitCode != 0;
            return result;
        } catch (IOException e) {
            return AgentToolResult.error("Could not execute command: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return AgentToolResult.error("Command interrupted");
        }
    }
}
