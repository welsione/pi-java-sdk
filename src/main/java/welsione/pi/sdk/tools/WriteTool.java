package welsione.pi.sdk.tools;

import com.fasterxml.jackson.databind.JsonNode;
import welsione.pi.sdk.agent.AgentTool;
import welsione.pi.sdk.agent.AgentToolResult;
import welsione.pi.sdk.util.CancellationToken;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;

/**
 * The {@code write} tool, ported from pi's {@code tools/write.js}: creates or overwrites a
 * file, creating parent directories as needed.
 */
public final class WriteTool implements AgentTool {

    private final Path cwd;
    private final WriteToolOptions options;
    private final WriteOperations operations;
    private final boolean customOperations;

    public WriteTool(Path cwd) {
        this(cwd, null);
    }

    public WriteTool(Path cwd, WriteToolOptions options) {
        this.cwd = cwd;
        this.options = options == null ? new WriteToolOptions() : options;
        this.customOperations = this.options.operations != null;
        this.operations = this.options.operations == null ? WriteOperations.local() : this.options.operations;
    }

    public WriteToolOptions getOptions() {
        return options;
    }

    @Override
    public String name() {
        return "write";
    }

    @Override
    public String description() {
        return "Create or overwrite files. Use write only for new files or complete rewrites.";
    }

    @Override
    public JsonNode parameters() {
        var schema = ToolDefinition.objectSchema();
        ToolDefinition.stringProperty(schema, "path", "Path to the file to write (relative or absolute)", true);
        ToolDefinition.stringProperty(schema, "content", "Content to write to the file", true);
        return schema;
    }

    @Override
    public AgentToolResult execute(String toolCallId, JsonNode args, CancellationToken signal,
                                   Consumer<AgentToolResult> onUpdate) {
        String path = args.path("path").asText(null);
        String content = args.path("content").isTextual() ? args.get("content").asText() : null;
        if (path == null || path.isBlank()) {
            return AgentToolResult.error("path is required");
        }
        if (content == null) {
            return AgentToolResult.error("content is required");
        }
        Path absolute = resolve(path);
        try {
            if (!customOperations && Files.exists(absolute) && Files.isDirectory(absolute)) {
                return AgentToolResult.error("Path is a directory: " + path);
            }
            Path parent = absolute.getParent();
            if (parent != null) {
                operations.mkdir(parent.toString());
            }
            operations.writeFile(absolute.toString(), content);
            long lines = content.isEmpty() ? 0 : content.split("\n", -1).length;
            return AgentToolResult.text("Wrote " + content.getBytes(StandardCharsets.UTF_8).length + " bytes ("
                    + lines + " lines) to " + absolute);
        } catch (Exception e) {
            return AgentToolResult.error("Could not write file: " + (e.getMessage() == null ? e.toString() : e.getMessage()));
        }
    }

    Path resolve(String path) {
        java.nio.file.Path candidate = java.nio.file.Path.of(path);
        return candidate.isAbsolute() ? candidate.normalize() : cwd.resolve(candidate).normalize();
    }
}