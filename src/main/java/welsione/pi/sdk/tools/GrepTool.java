package welsione.pi.sdk.tools;

import com.fasterxml.jackson.databind.JsonNode;
import welsione.pi.sdk.agent.AgentTool;
import welsione.pi.sdk.agent.AgentToolResult;
import welsione.pi.sdk.util.CancellationToken;

import java.io.IOException;
import java.nio.file.FileVisitOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Stream;

/**
 * The {@code grep} tool, ported from pi's {@code tools/grep.js}: searches file contents for
 * a pattern. Uses ripgrep when installed (respecting .gitignore); falls back to a Java
 * directory walk with basic ignore rules otherwise.
 */
public final class GrepTool implements AgentTool {

    private static final Set<String> DEFAULT_IGNORED_DIRS = Set.of(".git", "node_modules", ".pi", "target", "build", "dist", ".venv", "__pycache__");
    private static final int MAX_FILE_BYTES = 2 * 1024 * 1024;

    private final Path cwd;
    private final GrepToolOptions options;
    private final GrepOperations operations;

    public GrepTool(Path cwd) {
        this(cwd, null);
    }

    public GrepTool(Path cwd, GrepToolOptions options) {
        this.cwd = cwd;
        this.options = options == null ? new GrepToolOptions() : options;
        this.operations = this.options.operations == null ? GrepOperations.local() : this.options.operations;
    }

    public GrepToolOptions getOptions() {
        return options;
    }

    @Override
    public String name() {
        return "grep";
    }

    @Override
    public String description() {
        return "Search file contents for patterns (respects .gitignore)";
    }

    @Override
    public JsonNode parameters() {
        var schema = ToolDefinition.objectSchema();
        ToolDefinition.stringProperty(schema, "pattern", "Regular expression pattern to search for", true);
        ToolDefinition.stringProperty(schema, "path", "File or directory to search in (defaults to the working directory)", false);
        ToolDefinition.stringProperty(schema, "glob", "Glob pattern to filter files (e.g. *.java)", false);
        ToolDefinition.booleanProperty(schema, "ignoreCase", "Case-insensitive search");
        ToolDefinition.booleanProperty(schema, "literal", "Treat the pattern as a literal string instead of a regex");
        ToolDefinition.numberProperty(schema, "context", "Number of context lines around each match");
        ToolDefinition.numberProperty(schema, "limit", "Maximum number of matches to return");
        return schema;
    }

    @Override
    public AgentToolResult execute(String toolCallId, JsonNode args, CancellationToken signal,
                                   Consumer<AgentToolResult> onUpdate) {
        String pattern = args.path("pattern").asText(null);
        if (pattern == null || pattern.isEmpty()) {
            return AgentToolResult.error("pattern is required");
        }
        String pathArg = args.path("path").asText(null);
        String glob = args.path("glob").asText(null);
        boolean ignoreCase = args.path("ignoreCase").asBoolean(false);
        boolean literal = args.path("literal").asBoolean(false);
        int context = args.has("context") && args.get("context").isNumber() ? args.get("context").asInt() : 0;
        int limit = args.has("limit") && args.get("limit").isNumber() ? args.get("limit").asInt() : 0;
        Path target = pathArg == null || pathArg.isBlank() ? cwd : resolve(pathArg);

        // Prefer ripgrep when available: it honors .gitignore and is far faster.
        String rgOutput = tryRipgrep(pattern, target, glob, ignoreCase, literal, context, limit);
        if (rgOutput != null) {
            return AgentToolResult.text(rgOutput);
        }
        return javaGrep(pattern, target, glob, ignoreCase, literal, context, limit);
    }

    private String tryRipgrep(String pattern, Path target, String glob, boolean ignoreCase, boolean literal,
                              int context, int limit) {
        List<String> command = new ArrayList<>(List.of("rg", "--line-number", "--no-heading", "--color=never",
                "--smart-case"));
        if (!ignoreCase) {
            command.set(2, "--case-sensitive");
        }
        if (literal) {
            command.add("--fixed-strings");
        }
        if (context > 0) {
            command.add("-C");
            command.add(String.valueOf(context));
        }
        if (glob != null && !glob.isBlank()) {
            command.add("-g");
            command.add(glob);
        }
        if (limit > 0) {
            command.add("--max-count");
            command.add(String.valueOf(limit));
        }
        command.add(pattern);
        command.add(target.toString());
        try {
            Process process = new ProcessBuilder(command).redirectErrorStream(false).start();
            StringBuilder sb = new StringBuilder();
            try (var br = new java.io.BufferedReader(new java.io.InputStreamReader(process.getInputStream()))) {
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line).append('\n');
                }
            }
            boolean finished = process.waitFor(60, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return null;
            }
            int exitCode = process.exitValue();
            String output = sb.toString().stripTrailing();
            if (exitCode == 0) {
                return output.isEmpty() ? "No matches found" : output;
            }
            if (exitCode == 1) {
                // No matches.
                return "No matches found";
            }
            return null; // rg failed for another reason; fall back.
        } catch (IOException e) {
            return null; // ripgrep not installed; fall back.
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private AgentToolResult javaGrep(String pattern, Path target, String glob, boolean ignoreCase, boolean literal,
                                     int context, int limit) {
        Pattern compiled;
        try {
            String regex = literal ? Pattern.quote(pattern) : pattern;
            compiled = Pattern.compile(regex, ignoreCase ? Pattern.CASE_INSENSITIVE : 0);
        } catch (PatternSyntaxException e) {
            return AgentToolResult.error("Invalid pattern: " + e.getDescription());
        }
        List<String> results = new ArrayList<>();
        boolean limitReached = false;
        try {
            List<Path> files = new ArrayList<>();
            boolean regularFile = Files.isRegularFile(target);
            boolean directory = false;
            if (!regularFile) {
                try {
                    directory = operations.isDirectory(target.toString());
                } catch (Exception e) {
                    return AgentToolResult.error("Path not found: " + target);
                }
            }
            if (regularFile) {
                files.add(target);
            } else if (directory) {
                if (Files.isDirectory(target)) {
                    try (Stream<Path> stream = Files.walk(target, 20, FileVisitOption.FOLLOW_LINKS)) {
                        stream.filter(Files::isRegularFile)
                                .filter(file -> !isIgnored(file, target))
                                .filter(file -> glob == null || glob.isBlank() || welsione.pi.sdk.tools.GlobMatcher.matchesGlob(glob, target.relativize(file).toString().replace('\\', '/')))
                                .limit(5000)
                                .forEach(files::add);
                    }
                }
            } else {
                return AgentToolResult.error("Path not found: " + target);
            }
            for (Path file : files) {
                if (limit > 0 && results.size() >= limit) {
                    limitReached = true;
                    break;
                }
                if (file.getFileName().toString().startsWith(".")) {
                    continue;
                }
                try {
                    if (Files.size(file) > MAX_FILE_BYTES) {
                        continue;
                    }
                    List<String> lines = Files.readAllLines(file);
                    List<Integer> matchLines = new ArrayList<>();
                    for (int i = 0; i < lines.size(); i++) {
                        if (compiled.matcher(lines.get(i)).find()) {
                            matchLines.add(i);
                        }
                    }
                    if (matchLines.isEmpty()) {
                        continue;
                    }
                    String relative = target.equals(file.getParent()) || Files.isRegularFile(target)
                            ? file.getFileName().toString()
                            : target.relativize(file).toString();
                    java.util.TreeSet<Integer> showLines = new java.util.TreeSet<>();
                    for (int matchLine : matchLines) {
                        if (limit > 0 && results.size() >= limit) {
                            limitReached = true;
                            break;
                        }
                        for (int i = Math.max(0, matchLine - context); i <= Math.min(lines.size() - 1, matchLine + context); i++) {
                            showLines.add(i);
                        }
                    }
                    Integer previous = null;
                    for (Integer line : showLines) {
                        if (previous != null && line > previous + 1) {
                            results.add("--");
                        }
                        results.add(relative + ":" + (line + 1) + ":" + lines.get(line));
                        previous = line;
                    }
                } catch (IOException ignored) {
                    // Unreadable file; skip.
                }
            }
        } catch (IOException e) {
            return AgentToolResult.error("Search failed: " + e.getMessage());
        }
        if (results.isEmpty()) {
            return AgentToolResult.text("No matches found");
        }
        String output = String.join("\n", results);
        if (limitReached) {
            output += "\n\n[Match limit reached" + (limit > 0 ? " (" + limit + ")" : "") + "]";
        }
        return AgentToolResult.text(output);
    }

    private static boolean isIgnored(Path file, Path root) {
        for (Path part : root.relativize(file)) {
            if (DEFAULT_IGNORED_DIRS.contains(part.toString())) {
                return true;
            }
        }
        return false;
    }

    Path resolve(String path) {
        Path candidate = Path.of(path);
        return candidate.isAbsolute() ? candidate.normalize() : cwd.resolve(candidate).normalize();
    }
}