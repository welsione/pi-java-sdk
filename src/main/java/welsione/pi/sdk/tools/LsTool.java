package welsione.pi.sdk.tools;

import com.fasterxml.jackson.databind.JsonNode;
import welsione.pi.sdk.agent.AgentTool;
import welsione.pi.sdk.agent.AgentToolResult;
import welsione.pi.sdk.util.CancellationToken;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * The {@code ls} tool, ported from pi's {@code tools/ls.js}: lists directory contents with
 * entry types and a limit.
 */
public final class LsTool implements AgentTool {

    /** Default entry limit (pi uses a limit option; SDK default keeps output bounded). */
    public static final int DEFAULT_LIMIT = 500;

    private final Path cwd;
    private final LsToolOptions options;
    private final LsOperations operations;

    public LsTool(Path cwd) {
        this(cwd, null);
    }

    public LsTool(Path cwd, LsToolOptions options) {
        this.cwd = cwd;
        this.options = options == null ? new LsToolOptions() : options;
        this.operations = this.options.operations == null ? LsOperations.local() : this.options.operations;
    }

    public LsToolOptions getOptions() {
        return options;
    }

    @Override
    public String name() {
        return "ls";
    }

    @Override
    public String description() {
        return "List directory contents";
    }

    @Override
    public JsonNode parameters() {
        var schema = ToolDefinition.objectSchema();
        ToolDefinition.stringProperty(schema, "path", "Directory to list (defaults to the working directory)", false);
        ToolDefinition.numberProperty(schema, "limit", "Maximum number of entries to return");
        return schema;
    }

    @Override
    public AgentToolResult execute(String toolCallId, JsonNode args, CancellationToken signal,
                                   Consumer<AgentToolResult> onUpdate) {
        String pathArg = args.path("path").asText(null);
        int limit = args.has("limit") && args.get("limit").isNumber() ? args.get("limit").asInt() : DEFAULT_LIMIT;
        Path target = pathArg == null || pathArg.isBlank() ? cwd : resolve(pathArg);
        try {
            if (!operations.exists(target.toString())) {
                return AgentToolResult.error("Path not found: " + (pathArg == null ? "." : pathArg));
            }
            if (!operations.stat(target.toString()).isDirectory()) {
                return AgentToolResult.text(target.getFileName() + " (file)");
            }
            List<String> rawEntries = new ArrayList<>(operations.readdir(target.toString()));
            java.util.Collections.sort(rawEntries);
            List<String> entries = new ArrayList<>();
            for (String rawName : rawEntries) {
                String name = rawName;
                if (operations.stat(target.resolve(rawName).toString()).isDirectory()) {
                    name += "/";
                }
                entries.add(name);
            }
            if (entries.isEmpty()) {
                return AgentToolResult.text("(empty directory)");
            }
            boolean truncated = entries.size() > limit;
            List<String> shown = truncated ? entries.subList(0, limit) : entries;
            StringBuilder sb = new StringBuilder(target + ":\n");
            for (String entry : shown) {
                sb.append(entry).append('\n');
            }
            if (truncated) {
                sb.append("\n[Showing ").append(limit).append(" of ").append(entries.size())
                        .append(" entries. Use a more specific path or the glob parameter of grep.]");
            }
            return AgentToolResult.text(sb.toString().stripTrailing());
        } catch (Exception e) {
            return AgentToolResult.error("Could not list directory: " + (e.getMessage() == null ? e.toString() : e.getMessage()));
        }
    }

    Path resolve(String path) {
        Path candidate = Path.of(path);
        return candidate.isAbsolute() ? candidate.normalize() : cwd.resolve(candidate).normalize();
    }
}