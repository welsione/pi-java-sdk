package welsione.pi.sdk.tools;

import com.fasterxml.jackson.databind.JsonNode;
import welsione.pi.sdk.agent.AgentTool;
import welsione.pi.sdk.agent.AgentToolResult;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.util.CancellationToken;
import welsione.pi.sdk.util.Json;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * The {@code read} tool, ported from pi's {@code tools/read.js}: reads text files with
 * offset/limit and truncation notices, and returns image files as image content blocks.
 */
public final class ReadTool implements AgentTool {

    private static final Set<String> IMAGE_EXTENSIONS = Set.of("png", "jpg", "jpeg", "gif", "webp", "bmp");
    private static final Map<String, String> IMAGE_MIME_TYPES = Map.of(
            "png", "image/png", "jpg", "image/jpeg", "jpeg", "image/jpeg",
            "gif", "image/gif", "webp", "image/webp", "bmp", "image/bmp");

    private final Path cwd;
    private final ReadToolOptions options;
    private final ReadOperations operations;

    public ReadTool(Path cwd) {
        this(cwd, null);
    }

    public ReadTool(Path cwd, ReadToolOptions options) {
        this.cwd = cwd;
        this.options = options == null ? new ReadToolOptions() : options;
        this.operations = this.options.operations == null ? ReadOperations.local() : this.options.operations;
    }

    public ReadToolOptions getOptions() {
        return options;
    }

    @Override
    public String name() {
        return "read";
    }

    @Override
    public String description() {
        return "Read the contents of a file. Returns text content with line-range truncation notices, "
                + "or image content for image files.";
    }

    @Override
    public JsonNode parameters() {
        var schema = ToolDefinition.objectSchema();
        ToolDefinition.stringProperty(schema, "path", "Path to the file to read (relative or absolute)", true);
        ToolDefinition.numberProperty(schema, "offset", "Line number to start reading from (1-indexed)");
        ToolDefinition.numberProperty(schema, "limit", "Maximum number of lines to read");
        return schema;
    }

    @Override
    public AgentToolResult execute(String toolCallId, JsonNode args, CancellationToken signal,
                                   Consumer<AgentToolResult> onUpdate) {
        String path = args.path("path").asText(null);
        if (path == null || path.isBlank()) {
            return AgentToolResult.error("path is required");
        }
        Integer offset = args.has("offset") && args.get("offset").isNumber() ? args.get("offset").asInt() : null;
        Integer limit = args.has("limit") && args.get("limit").isNumber() ? args.get("limit").asInt() : null;
        Path absolute = resolve(path);
        try {
            try {
                operations.access(absolute.toString());
            } catch (java.nio.file.NoSuchFileException missing) {
                return AgentToolResult.error("File not found: " + path);
            } catch (java.io.FileNotFoundException missing) {
                return AgentToolResult.error("File not found: " + path);
            } catch (Exception accessError) {
                String message = accessError.getMessage() == null ? accessError.toString() : accessError.getMessage();
                if (message.startsWith("Not a file")) return AgentToolResult.error("Not a file: " + path);
                return AgentToolResult.error("Could not read file: " + message);
            }
            String mimeType;
            try {
                mimeType = operations.detectImageMimeType(absolute.toString());
            } catch (Exception detectError) {
                return AgentToolResult.error("Could not read file: " + detectError.getMessage());
            }
            if (mimeType != null) {
                byte[] bytes = operations.readFile(absolute.toString());
                return readImage(absolute, path, bytes, mimeType);
            }
            List<String> lines;
            int totalFileLines;
            Iterable<byte[]> stream = operations.createReadStream(absolute.toString(), signal);
            if (stream != null) {
                StreamedText streamed = readStreamedLines(stream, offset, limit, signal);
                if (streamed == null) return AgentToolResult.error("Could not read file: output stream failed");
                lines = streamed.selected;
                totalFileLines = streamed.totalLines;
                int startLine = offset == null ? 0 : Math.max(0, offset - 1);
                if (startLine >= totalFileLines) {
                    return AgentToolResult.error("Offset " + offset + " is beyond end of file (" + totalFileLines + " lines total)");
                }
                return formatText(path, lines, startLine, totalFileLines, limit);
            }
            byte[] raw = operations.readFile(absolute.toString());
            String text = new String(raw, StandardCharsets.UTF_8);
            String[] split = text.split("\n", -1);
            totalFileLines = split.length;
            if (totalFileLines > 0 && text.endsWith("\n")) totalFileLines--;
            lines = new ArrayList<>();
            for (int i = 0; i < totalFileLines; i++) lines.add(split[i]);
            int startLine = offset == null ? 0 : Math.max(0, offset - 1);
            if (startLine >= totalFileLines) {
                return AgentToolResult.error("Offset " + offset + " is beyond end of file (" + totalFileLines + " lines total)");
            }
            int endLine = limit == null ? totalFileLines : Math.min(startLine + limit, totalFileLines);
            List<String> selected = new ArrayList<>(lines.subList(startLine, endLine));
            return formatText(path, selected, startLine, totalFileLines, limit);
        } catch (Exception e) {
            return AgentToolResult.error("Could not read file: " + (e.getMessage() == null ? e.toString() : e.getMessage()));
        }
    }

    private AgentToolResult readImage(Path absolute, String path, byte[] bytes, String mimeType) {
        if (options.autoResizeImages) {
            welsione.pi.sdk.core.ImageProcessor.Result processed = welsione.pi.sdk.core.ImageProcessor.process(
                    java.util.Base64.getEncoder().encodeToString(bytes), mimeType, options.resizeOptions);
            if (processed.ok) {
                List<Content> content = new ArrayList<>();
                content.add(new Content.TextContent("Read image file [" + mimeType + "]"));
                for (String hint : processed.hints) content.add(new Content.TextContent(hint));
                content.add(new Content.ImageContent(processed.data, processed.mimeType));
                return new AgentToolResult(content, null);
            }
            return new AgentToolResult(List.of(new Content.TextContent(processed.message)), null);
        }
        List<Content> content = new ArrayList<>();
        content.add(new Content.TextContent("Read image file [" + mimeType + "]"));
        content.add(new Content.ImageContent(
                java.util.Base64.getEncoder().encodeToString(bytes), mimeType));
        return new AgentToolResult(content, null);
    }

    private record StreamedText(List<String> selected, int totalLines) {
    }

    private StreamedText readStreamedLines(Iterable<byte[]> stream, Integer offset, Integer limit,
                                           CancellationToken signal) {
        int startLine = offset == null ? 0 : Math.max(0, offset - 1);
        int maxLines = limit == null ? Integer.MAX_VALUE : limit;
        List<String> selected = new ArrayList<>();
        int lineIndex = 0;
        try (InputStream in = new ChunkedInputStream(stream.iterator(), signal);
             BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (lineIndex >= startLine && selected.size() < maxLines) {
                    selected.add(line);
                }
                lineIndex++;
            }
            return new StreamedText(selected, lineIndex);
        } catch (Exception e) {
            return null;
        }
    }

    private static final class ChunkedInputStream extends InputStream {
        private final java.util.Iterator<byte[]> iterator;
        private final CancellationToken signal;
        private byte[] current = new byte[0];
        private int index;

        ChunkedInputStream(java.util.Iterator<byte[]> iterator, CancellationToken signal) {
            this.iterator = iterator;
            this.signal = signal;
        }

        @Override
        public int read() throws java.io.IOException {
            byte[] one = new byte[1];
            int read = read(one, 0, 1);
            return read == -1 ? -1 : one[0] & 0xff;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws java.io.IOException {
            if (length == 0) return 0;
            while (index >= current.length) {
                if (signal != null && signal.isCancelled()) throw new java.io.IOException("Read cancelled");
                if (!iterator.hasNext()) return -1;
                try {
                    current = iterator.next();
                } catch (RuntimeException e) {
                    throw new java.io.IOException(e);
                }
                index = 0;
                if (current == null) current = new byte[0];
            }
            int take = Math.min(length, current.length - index);
            System.arraycopy(current, index, buffer, offset, take);
            index += take;
            return take;
        }
    }

    private AgentToolResult formatText(String path, List<String> lines, int startLine,
                                       int totalFileLines, Integer limit) {
        int startLineDisplay = startLine + 1;
        int endLine = limit == null ? totalFileLines : Math.min(startLine + limit, totalFileLines);
        String selectedText = String.join("\n", lines);
        Truncate.TruncationResult truncation = Truncate.truncateHead(selectedText,
                Truncate.DEFAULT_MAX_LINES, Truncate.DEFAULT_MAX_BYTES);
        String outputText;
        if (truncation.firstLineExceedsLimit) {
            String firstLineSize = Truncate.formatSize(lines.get(0).getBytes(StandardCharsets.UTF_8).length);
            outputText = "[Line " + startLineDisplay + " is " + firstLineSize + ", exceeds "
                    + Truncate.formatSize(Truncate.DEFAULT_MAX_BYTES) + " limit. Use bash: sed -n '"
                    + startLineDisplay + "p' " + path + " | head -c " + Truncate.DEFAULT_MAX_BYTES + "]";
        } else if (truncation.truncated) {
            int endLineDisplay = startLineDisplay + truncation.outputLines - 1;
            int nextOffset = endLineDisplay + 1;
            outputText = truncation.content;
            if ("lines".equals(truncation.truncatedBy)) {
                outputText += "\n\n[Showing lines " + startLineDisplay + "-" + endLineDisplay + " of "
                        + totalFileLines + ". Use offset=" + nextOffset + " to continue.]";
            } else {
                outputText += "\n\n[Showing lines " + startLineDisplay + "-" + endLineDisplay + " of "
                        + totalFileLines + " (" + Truncate.formatSize(Truncate.DEFAULT_MAX_BYTES)
                        + " limit). Use offset=" + nextOffset + " to continue.]";
            }
        } else if (limit != null && startLine + limit < totalFileLines) {
            int remaining = totalFileLines - (startLine + limit);
            int nextOffset = startLine + limit + 1;
            outputText = truncation.content + "\n\n[" + remaining + " more lines in file. Use offset=" + nextOffset + " to continue.]";
        } else {
            outputText = truncation.content;
        }
        return AgentToolResult.text(outputText);
    }

    Path resolve(String path) {
        Path candidate = Path.of(path);
        return candidate.isAbsolute() ? candidate.normalize() : cwd.resolve(candidate).normalize();
    }

    static String detectImageMimeType(Path file) {
        String fileName = file.getFileName().toString().toLowerCase();
        int dot = fileName.lastIndexOf('.');
        if (dot < 0) {
            return null;
        }
        String extension = fileName.substring(dot + 1);
        return IMAGE_EXTENSIONS.contains(extension) ? IMAGE_MIME_TYPES.get(extension) : null;
    }
}
