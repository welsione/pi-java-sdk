package welsione.pi.sdk.tools;

import java.util.ArrayList;
import java.util.List;

/**
 * Output truncation helpers, ported from pi's {@code tools/truncate.js}. Built-in tools
 * cap model-facing output at 2000 lines / 50KB (pi's {@code DEFAULT_MAX_LINES} /
 * {@code DEFAULT_MAX_BYTES}).
 */
public final class Truncate {

    public static final int DEFAULT_MAX_LINES = 2000;
    public static final int DEFAULT_MAX_BYTES = 50 * 1024;
    public static final int GREP_MAX_LINE_LENGTH = 500;

    private Truncate() {
    }

    /** Outcome of truncating text to line and byte limits. */
    public static final class TruncationResult {
        public String content;
        public boolean truncated;
        /** {@code "lines"}, {@code "bytes"}, or {@code null} when not truncated. */
        public String truncatedBy;
        /** Lines present in {@link #content}. */
        public int outputLines;
        /** True when the very first line alone exceeds the byte limit. */
        public boolean firstLineExceedsLimit;
        public int totalLines;
        public int totalBytes;
        public int outputBytes;
        public boolean lastLinePartial;
        public int maxLines;
        public int maxBytes;

        @Override
        public String toString() {
            return "TruncationResult{lines=" + outputLines + ", truncated=" + truncated + ", by=" + truncatedBy + "}";
        }
    }

    public record LineTruncation(String text, boolean wasTruncated) {
    }

    /** Truncate one line for grep display (pi's {@code truncateLine}). */
    public static LineTruncation truncateLine(String line) {
        return truncateLine(line, GREP_MAX_LINE_LENGTH);
    }

    public static LineTruncation truncateLine(String line, int maxChars) {
        String value = line == null ? "" : line;
        if (value.codePointCount(0, value.length()) <= maxChars && value.length() <= maxChars) {
            return new LineTruncation(value, false);
        }
        return new LineTruncation(sliceHead(value, maxChars) + "... [truncated]", true);
    }

    public static String sliceHead(String text, int maxUnits) {
        if (text == null) return "";
        int end = Math.max(0, Math.min(maxUnits, text.length()));
        if (end > 0 && end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))
                && Character.isLowSurrogate(text.charAt(end))) {
            end--;
        }
        return text.substring(0, end);
    }

    public static String sliceTail(String text, int maxUnits) {
        if (text == null || maxUnits <= 0) return "";
        int start = Math.max(0, text.length() - maxUnits);
        if (start > 0 && start < text.length() && Character.isLowSurrogate(text.charAt(start))
                && Character.isHighSurrogate(text.charAt(start - 1))) {
            start++;
        }
        return text.substring(start);
    }

    public static TruncationResult truncateHead(String text) {
        return truncateHead(text, DEFAULT_MAX_LINES, DEFAULT_MAX_BYTES);
    }

    public static TruncationResult truncateHead(String text, TruncationOptions options) {
        TruncationOptions opts = options == null ? new TruncationOptions() : options;
        return truncateHead(text, opts.maxLines == null ? DEFAULT_MAX_LINES : opts.maxLines,
                opts.maxBytes == null ? DEFAULT_MAX_BYTES : opts.maxBytes);
    }

    public static TruncationResult truncateTail(String text) {
        return truncateTail(text, DEFAULT_MAX_LINES, DEFAULT_MAX_BYTES);
    }

    public static TruncationResult truncateTail(String text, TruncationOptions options) {
        TruncationOptions opts = options == null ? new TruncationOptions() : options;
        return truncateTail(text, opts.maxLines == null ? DEFAULT_MAX_LINES : opts.maxLines,
                opts.maxBytes == null ? DEFAULT_MAX_BYTES : opts.maxBytes);
    }

    /** Keep the head of the text within line and byte limits. */
    public static TruncationResult truncateHead(String text, int maxLines, int maxBytes) {
        TruncationResult result = new TruncationResult();
        if (text == null) {
            text = "";
        }
        String[] lines = text.split("\n", -1);
        // A trailing newline produces an empty final element; do not count it as a line.
        int lineCount = lines.length;
        if (lineCount > 0 && lines[lineCount - 1].isEmpty() && text.endsWith("\n")) {
            lineCount--;
        }
        result.totalLines = lineCount;
        result.totalBytes = text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        result.maxLines = maxLines;
        result.maxBytes = maxBytes;
        if (lineCount == 0) {
            result.content = "";
            result.outputLines = 0;
            return result;
        }
        if (maxBytes > 0 && text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > maxBytes) {
            // Check the first line alone first.
            if (lines[0].getBytes(java.nio.charset.StandardCharsets.UTF_8).length > maxBytes) {
                result.firstLineExceedsLimit = true;
                result.content = "";
                result.outputLines = 0;
                result.truncated = true;
                result.truncatedBy = "bytes";
                return result;
            }
            int keptLines = 0;
            int keptBytes = 0;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < lineCount; i++) {
                int lineBytes = lines[i].getBytes(java.nio.charset.StandardCharsets.UTF_8).length + 1;
                if (keptBytes + lineBytes > maxBytes) {
                    break;
                }
                if (keptLines >= maxLines) {
                    break;
                }
                if (keptLines > 0) {
                    sb.append('\n');
                }
                sb.append(lines[i]);
                keptBytes += lineBytes;
                keptLines++;
            }
            result.content = sb.toString();
            result.outputLines = keptLines;
            result.truncated = keptLines < lineCount;
            result.truncatedBy = result.truncated ? (keptLines >= maxLines ? "lines" : "bytes") : null;
            return result;
        }
        if (lineCount > maxLines) {
            result.content = String.join("\n", java.util.Arrays.copyOf(lines, maxLines));
            result.outputLines = maxLines;
            result.truncated = true;
            result.truncatedBy = "lines";
            return result;
        }
        result.content = text;
        result.outputLines = lineCount;
        return result;
    }

    /** Keep the tail of the text within line and byte limits (bash output style). */
    public static TruncationResult truncateTail(String text, int maxLines, int maxBytes) {
        TruncationResult result = new TruncationResult();
        if (text == null) {
            text = "";
        }
        String[] lines = text.split("\n", -1);
        int lineCount = lines.length;
        if (lineCount > 0 && lines[lineCount - 1].isEmpty() && text.endsWith("\n")) {
            // A trailing newline is a terminator, not an extra line.
            lineCount--;
        }
        result.totalLines = lineCount;
        result.totalBytes = text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        result.maxLines = maxLines;
        result.maxBytes = maxBytes;
        if (lineCount == 0) {
            result.content = "";
            result.outputLines = 0;
            return result;
        }
        int startLine = maxLines > 0 && lineCount > maxLines ? lineCount - maxLines : 0;
        int firstKept = lineCount;
        int keptBytes = 0;
        if (maxBytes > 0) {
            while (firstKept > startLine) {
                int idx = firstKept - 1;
                int separator = firstKept < lineCount ? 1 : 0;
                int lineBytes = lines[idx].getBytes(java.nio.charset.StandardCharsets.UTF_8).length + separator;
                if (keptBytes + lineBytes > maxBytes) {
                    if (firstKept == lineCount) {
                        // The last line alone exceeds the byte cap: keep a partial tail of it.
                        byte[] raw = lines[idx].getBytes(java.nio.charset.StandardCharsets.UTF_8);
                        byte[] tail = java.util.Arrays.copyOfRange(raw, raw.length - maxBytes, raw.length);
                        result.content = new String(tail, java.nio.charset.StandardCharsets.UTF_8)
                                .replace("\uFFFD", "");
                        result.outputLines = maxLines > 0 ? 1 : 0;
                        result.truncated = true;
                        result.truncatedBy = "bytes";
                        result.lastLinePartial = true;
                        return result;
                    }
                    break;
                }
                keptBytes += lineBytes;
                firstKept--;
            }
        }
        List<String> kept = new ArrayList<>();
        for (int i = firstKept; i < lineCount; i++) {
            kept.add(lines[i]);
        }
        result.content = String.join("\n", kept);
        result.outputLines = kept.size();
        result.truncated = firstKept > 0 || lineCount > maxLines;
        result.truncatedBy = result.truncated ? (lineCount > maxLines && firstKept <= startLine ? "lines" : (keptBytes < result.totalBytes ? "bytes" : "lines")) : null;
        if (result.truncated && firstKept == startLine && lineCount <= maxLines) result.truncatedBy = "bytes";
        if (result.truncated && lineCount > maxLines) result.truncatedBy = "lines";
        return result;
    }

    /** Human-readable byte size, like pi's {@code formatSize}. */
    public static String formatSize(long bytes) {
        if (bytes < 1024) {
            return bytes + "B";
        }
        if (bytes < 1024 * 1024) {
            return String.format("%.1fKB", bytes / 1024.0);
        }
        if (bytes < 1024L * 1024 * 1024) {
            return String.format("%.1fMB", bytes / (1024.0 * 1024.0));
        }
        return String.format("%.1fGB", bytes / (1024.0 * 1024.0 * 1024.0));
    }
}