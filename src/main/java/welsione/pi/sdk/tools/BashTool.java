package welsione.pi.sdk.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import welsione.pi.sdk.agent.AgentTool;
import welsione.pi.sdk.agent.AgentToolResult;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.util.CancellationToken;
import welsione.pi.sdk.util.Json;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * The {@code bash} tool, ported from pi's {@code tools/bash.js}: executes a command through
 * the shell, streams output as partial updates, truncates model-facing output at pi's limits,
 * and saves the full output to a temp file when truncated. A non-zero exit code is an error
 * result for the model.
 */
public final class BashTool implements AgentTool {

    /** Default command timeout when the call does not specify one (pi default: none; SDK caps at 10 minutes). */
    public static final long DEFAULT_TIMEOUT_SECONDS = 600;

    private final Path cwd;
    private final BashToolOptions options;
    private final BashOperations operations;

    public BashTool(Path cwd) {
        this(cwd, null);
    }

    public BashTool(Path cwd, BashToolOptions options) {
        this.cwd = cwd;
        this.options = options == null ? new BashToolOptions() : options;
        this.operations = this.options.operations == null
                ? BashOperations.local(this.options.shellPath) : this.options.operations;
    }

    public BashToolOptions getOptions() {
        return options;
    }

    @Override
    public String name() {
        return "bash";
    }

    @Override
    public String description() {
        return "Execute bash commands (ls, grep, find, git, build tools, etc.) in the working directory";
    }

    @Override
    public JsonNode parameters() {
        var schema = ToolDefinition.objectSchema();
        ToolDefinition.stringProperty(schema, "command", "The bash command to execute", true);
        ToolDefinition.numberProperty(schema, "timeout", "Timeout in seconds (default " + DEFAULT_TIMEOUT_SECONDS + ")");
        return schema;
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

        String effectiveCommand = options.commandPrefix != null && !options.commandPrefix.isBlank()
                ? options.commandPrefix + "\n" + command : command;
        BashSpawnContext spawn = new BashSpawnContext(effectiveCommand, cwd.toString(), null);
        if (options.spawnHook != null) {
            spawn = options.spawnHook.apply(spawn);
            if (spawn == null) return AgentToolResult.error("Spawn hook returned null");
        }
        BashOperations.ExecOptions execOptions = new BashOperations.ExecOptions();
        execOptions.signal = signal;
        execOptions.timeout = timeoutSeconds * 1000L;
        execOptions.env = spawn.env;
        java.io.ByteArrayOutputStream collected = new java.io.ByteArrayOutputStream();
        long startedAt = System.nanoTime();
        execOptions.onData = data -> {
            synchronized (collected) {
                collected.write(data, 0, data.length);
            }
            if (onUpdate != null) {
                String partialText;
                synchronized (collected) {
                    partialText = collected.toString(StandardCharsets.UTF_8);
                }
                AgentToolResult partial = new AgentToolResult();
                partial.content = List.of(new Content.TextContent(partialText));
                onUpdate.accept(partial);
            }
        };
        try {
            BashOperations.ExecOutcome outcome = operations.exec(spawn.command, spawn.cwd, execOptions);
            String fullOutput;
            synchronized (collected) {
                fullOutput = collected.toString(StandardCharsets.UTF_8);
            }
            if (outcome.timedOut) {
                return errorWithDetails("Command timed out after " + timeoutSeconds + "s: " + command, fullOutput, null);
            }
            int exitCode = outcome.exitCode == null ? -1 : outcome.exitCode;
            double wallTimeSeconds = Math.round((System.nanoTime() - startedAt) / 1_000_000.0) / 1000.0;
            Truncate.TruncationResult truncation = Truncate.truncateTail(fullOutput,
                    Truncate.DEFAULT_MAX_LINES, Truncate.DEFAULT_MAX_BYTES);
            String modelOutput = truncation.content;
            String fullOutputPath = null;
            if (truncation.truncated) {
                fullOutputPath = saveFullOutput(command, fullOutput);
            }
            String header = "$ " + command + "\n";
            String text = header + modelOutput;
            if (truncation.truncated) {
                text += fullOutputPath != null
                        ? "\n\n[Output truncated. Full output: " + fullOutputPath + "]"
                        : "\n\n[Output truncated]";
            }
            if (exitCode != 0) {
                text += "\n\nCommand exited with code " + exitCode;
            }
            text += "\n\nWall time: " + wallTimeSeconds + "s";

            ObjectNode details = Json.MAPPER.createObjectNode();
            details.put("output", fullOutput);
            details.put("truncated", truncation.truncated);
            details.put("exit_code", exitCode);
            details.put("wall_time_seconds", wallTimeSeconds);
            if (fullOutputPath != null) {
                details.put("full_output_path", fullOutputPath);
            }
            AgentToolResult result = new AgentToolResult(List.of(new Content.TextContent(text)), details);
            result.isError = exitCode != 0;
            return result;
        } catch (Exception e) {
            return AgentToolResult.error("Could not execute command: "
                    + (e.getMessage() == null ? e.toString() : e.getMessage()));
        }
    }

    private AgentToolResult errorWithDetails(String message, String output, String fullPath) {
        ObjectNode details = Json.MAPPER.createObjectNode();
        details.put("output", output);
        details.put("truncated", false);
        details.put("exit_code", -1);
        details.put("wall_time_seconds", 0);
        AgentToolResult result = new AgentToolResult(List.of(new Content.TextContent(message)), details);
        result.isError = true;
        return result;
    }

    private String saveFullOutput(String command, String output) {
        try {
            Path dir = Files.createTempDirectory("pi-bash-");
            Path file = dir.resolve("output.log");
            Files.writeString(file, output, StandardCharsets.UTF_8);
            file.toFile().deleteOnExit();
            return file.toString();
        } catch (IOException e) {
            return null;
        }
    }
}