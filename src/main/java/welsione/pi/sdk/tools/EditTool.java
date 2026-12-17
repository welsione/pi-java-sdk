package welsione.pi.sdk.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.difflib.DiffUtils;
import com.github.difflib.UnifiedDiffUtils;
import com.github.difflib.patch.AbstractDelta;
import com.github.difflib.patch.Patch;
import welsione.pi.sdk.agent.AgentTool;
import welsione.pi.sdk.agent.AgentToolResult;
import welsione.pi.sdk.util.CancellationToken;
import welsione.pi.sdk.util.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * The {@code edit} tool, ported from pi's {@code tools/edit.js}: exact, unique text
 * replacement with batched disjoint edits, plus diff/patch details for UI rendering.
 */
public final class EditTool implements AgentTool {

    private final Path cwd;
    private final EditToolOptions options;
    private final EditOperations operations;

    public EditTool(Path cwd) {
        this(cwd, null);
    }

    public EditTool(Path cwd, EditToolOptions options) {
        this.cwd = cwd;
        this.options = options == null ? new EditToolOptions() : options;
        this.operations = this.options.operations == null ? EditOperations.local() : this.options.operations;
    }

    public EditToolOptions getOptions() {
        return options;
    }

    @Override
    public String name() {
        return "edit";
    }

    @Override
    public String description() {
        return "Make precise file edits with exact text replacement, including multiple disjoint edits in one call";
    }

    @Override
    public JsonNode parameters() {
        var schema = ToolDefinition.objectSchema();
        ToolDefinition.stringProperty(schema, "path", "Path to the file to edit (relative or absolute)", true);
        ObjectNode editsSchema = Json.MAPPER.createObjectNode();
        editsSchema.put("type", "array");
        ObjectNode itemSchema = Json.MAPPER.createObjectNode();
        itemSchema.put("type", "object");
        ObjectNode itemProps = itemSchema.putObject("properties");
        itemProps.putObject("oldText").put("type", "string").put("description", "Exact text to replace (must match uniquely)");
        itemProps.putObject("newText").put("type", "string").put("description", "Replacement text");
        ((ArrayNode) itemSchema.putArray("required")).add("oldText").add("newText");
        editsSchema.set("items", itemSchema);
        ((ArrayNode) schema.withArray("required")).add("edits");
        ((ObjectNode) schema.with("properties")).set("edits", editsSchema);
        editsSchema.put("description", "Edits to apply. Each edits[].oldText must exactly and uniquely match the original file.");
        return schema;
    }

    @Override
    public AgentToolResult execute(String toolCallId, JsonNode args, CancellationToken signal,
                                   Consumer<AgentToolResult> onUpdate) {
        String path = args.path("path").asText(null);
        JsonNode editsNode = args.get("edits");
        if (path == null || path.isBlank()) {
            return AgentToolResult.error("path is required");
        }
        if (editsNode == null || !editsNode.isArray() || editsNode.isEmpty()) {
            return AgentToolResult.error("edits is required and must be a non-empty array");
        }
        Path absolute = resolve(path);
        try {
            try {
                operations.access(absolute.toString());
            } catch (java.nio.file.NoSuchFileException missing) {
                return AgentToolResult.error("File not found: " + path);
            } catch (java.io.FileNotFoundException missing) {
                return AgentToolResult.error("File not found: " + path);
            }
            byte[] originalBytes;
            try {
                originalBytes = operations.readFile(absolute.toString());
            } catch (java.nio.file.NoSuchFileException missing) {
                return AgentToolResult.error("File not found: " + path);
            }
            String original = new String(originalBytes, StandardCharsets.UTF_8);
            String current = original;
            List<Edit> edits = new ArrayList<>();
            for (JsonNode editNode : editsNode) {
                String oldText = editNode.path("oldText").asText(null);
                String newText = editNode.path("newText").asText("");
                if (oldText == null || oldText.isEmpty()) {
                    return AgentToolResult.error("edits[].oldText is required");
                }
                int firstIndex = current.indexOf(oldText);
                if (firstIndex < 0) {
                    return AgentToolResult.error("Could not find oldText in " + path
                            + ". The text must match exactly, including whitespace and indentation.");
                }
                int secondIndex = current.indexOf(oldText, firstIndex + 1);
                if (secondIndex >= 0) {
                    return AgentToolResult.error("Found multiple matches for oldText in "
                            + path + ". Provide more context to make the match unique.");
                }
                current = current.substring(0, firstIndex) + newText + current.substring(firstIndex + oldText.length());
                edits.add(new Edit(oldText, newText));
            }
            if (current.equals(original)) {
                return AgentToolResult.error("No changes to apply");
            }
            operations.writeFile(absolute.toString(), current);

            String diff = generateDiffString(original, current);
            String patch = generateUnifiedPatch(path, original, current);
            int firstChangedLine = firstChangedLine(original, current);
            ObjectNode details = Json.MAPPER.createObjectNode();
            details.put("diff", diff);
            details.put("patch", patch);
            details.put("firstChangedLine", firstChangedLine);
            AgentToolResult result = new AgentToolResult(
                    List.of(new welsione.pi.sdk.ai.Content.TextContent("Edited " + path + " (" + edits.size()
                            + (edits.size() == 1 ? " edit" : " edits") + ")")),
                    details);
            result.structuredContent = details;
            return result;
        } catch (Exception e) {
            return AgentToolResult.error("Could not edit file: " + (e.getMessage() == null ? e.toString() : e.getMessage()));
        }
    }

    Path resolve(String path) {
        Path candidate = Path.of(path);
        return candidate.isAbsolute() ? candidate.normalize() : cwd.resolve(candidate).normalize();
    }

    private record Edit(String oldText, String newText) {
    }

    /** Display-oriented diff of the changes: removed (-) and added (+) lines per delta. */
    static String generateDiffString(String before, String after) {
        Patch<String> patch = DiffUtils.diff(splitLines(before), splitLines(after));
        StringBuilder sb = new StringBuilder();
        for (AbstractDelta<String> delta : patch.getDeltas()) {
            for (String line : delta.getSource().getLines()) {
                sb.append("- ").append(line).append('\n');
            }
            for (String line : delta.getTarget().getLines()) {
                sb.append("+ ").append(line).append('\n');
            }
        }
        return sb.toString();
    }

    /** Standard unified diff (java-diff-utils), with three lines of context. */
    static String generateUnifiedPatch(String path, String before, String after) {
        List<String> beforeLines = splitLines(before);
        List<String> afterLines = splitLines(after);
        Patch<String> patch = DiffUtils.diff(beforeLines, afterLines);
        if (patch.getDeltas().isEmpty()) {
            return "";
        }
        List<String> unified = UnifiedDiffUtils.generateUnifiedDiff(
                "a/" + path, "b/" + path, beforeLines, patch, 3);
        return String.join("\n", unified) + "\n";
    }

    private static List<String> splitLines(String text) {
        List<String> lines = new ArrayList<>(List.of(text.split("\n", -1)));
        if (text.endsWith("\n") && !lines.isEmpty()) {
            lines.remove(lines.size() - 1);
        }
        return lines;
    }

    private static int firstChangedLine(String before, String after) {
        List<String> beforeLines = splitLines(before);
        List<String> afterLines = splitLines(after);
        for (int i = 0; i < Math.min(beforeLines.size(), afterLines.size()); i++) {
            if (!beforeLines.get(i).equals(afterLines.get(i))) {
                return i + 1;
            }
        }
        return Math.min(beforeLines.size(), afterLines.size()) + 1;
    }
}
