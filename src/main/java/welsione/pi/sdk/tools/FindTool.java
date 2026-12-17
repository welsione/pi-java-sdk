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
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The {@code find} tool, ported from pi's {@code tools/find.js}: finds files by glob pattern.
 * Uses {@code fd} when installed; falls back to a Java directory walk with glob matching.
 */
public final class FindTool implements AgentTool {

    private static final Set<String> DEFAULT_IGNORED_DIRS = Set.of(".git", "node_modules", ".pi", "target", "build", "dist", ".venv", "__pycache__");
    private static final int DEFAULT_LIMIT = 1000;

    private final Path cwd;
    private final FindToolOptions options;

    public FindTool(Path cwd) {
        this(cwd, null);
    }

    public FindTool(Path cwd, FindToolOptions options) {
        this.cwd = cwd;
        this.options = options == null ? new FindToolOptions() : options;
    }

    public FindToolOptions getOptions() {
        return options;
    }

    @Override
    public String name() {
        return "find";
    }

    @Override
    public String description() {
        return "Find files by glob pattern (respects .gitignore)";
    }

    @Override
    public JsonNode parameters() {
        var schema = ToolDefinition.objectSchema();
        ToolDefinition.stringProperty(schema, "pattern", "Glob pattern to match (e.g. *.java, src/**/*.ts)", true);
        ToolDefinition.stringProperty(schema, "path", "Directory to search in (defaults to the working directory)", false);
        ToolDefinition.numberProperty(schema, "limit", "Maximum number of results");
        return schema;
    }

    @Override
    public AgentToolResult execute(String toolCallId, JsonNode args, CancellationToken signal,
                                   Consumer<AgentToolResult> onUpdate) {
        String pattern = args.path("pattern").asText(null);
        if (pattern == null || pattern.isBlank()) {
            return AgentToolResult.error("pattern is required");
        }
        String pathArg = args.path("path").asText(null);
        int limit = args.has("limit") && args.get("limit").isNumber() ? args.get("limit").asInt() : DEFAULT_LIMIT;
        Path target = pathArg == null || pathArg.isBlank() ? cwd : resolve(pathArg);
        if (options.operations != null) {
            try {
                if (!options.operations.exists(target.toString())) {
                    return AgentToolResult.error("Not a directory: " + (pathArg == null ? "." : pathArg));
                }
                List<String> rawMatches = options.operations.glob(pattern, target.toString(), List.of(), limit);
                if (rawMatches == null || rawMatches.isEmpty()) return AgentToolResult.text("No files found");
                List<String> normalized = new ArrayList<>();
                for (String match : rawMatches) {
                    Path matchPath = Path.of(match);
                    if (matchPath.isAbsolute() && matchPath.normalize().startsWith(target.normalize())) {
                        normalized.add(target.relativize(matchPath).toString().replace('\\', '/'));
                    } else {
                        normalized.add(match.replace('\\', '/'));
                    }
                }
                java.util.Collections.sort(normalized);
                return AgentToolResult.text(String.join("\n", normalized));
            } catch (Exception e) {
                return AgentToolResult.error("Search failed: " + (e.getMessage() == null ? e.toString() : e.getMessage()));
            }
        }
        if (!Files.isDirectory(target)) {
            return AgentToolResult.error("Not a directory: " + (pathArg == null ? "." : pathArg));
        }

        // Prefer fd when available.
        String fdOutput = tryFd(pattern, target, limit);
        if (fdOutput != null) {
            return AgentToolResult.text(fdOutput);
        }

        // Fallback walk uses fd/rg glob semantics: a pattern without '/' matches the
        // basename at any depth; a pattern with '/' matches the full relative path.
        List<String> results = new ArrayList<>();
        boolean limitReached = false;
        try (Stream<Path> stream = Files.walk(target, 30)) {
            var iterator = stream.filter(Files::isRegularFile).iterator();
            while (iterator.hasNext()) {
                Path file = iterator.next();
                if (isIgnored(file, target)) {
                    continue;
                }
                String relative = target.relativize(file).toString().replace('\\', '/');
                if (GlobMatcher.matchesGlob(pattern, relative)) {
                    if (results.size() >= limit) {
                        limitReached = true;
                        break;
                    }
                    results.add(relative);
                }
            }
        } catch (IOException e) {
            return AgentToolResult.error("Search failed: " + e.getMessage());
        }
        if (results.isEmpty()) {
            return AgentToolResult.text("No files found");
        }
        java.util.Collections.sort(results);
        String output = String.join("\n", results);
        if (limitReached) {
            output += "\n\n[Result limit reached (" + limit + "). Narrow the pattern or path.]";
        }
        return AgentToolResult.text(output);
    }

    private String tryFd(String pattern, Path target, int limit) {
        try {
            // Mirror pi's fd invocation: --glob mode, --full-path for path patterns,
            // --no-require-git outside git repos, and relative path patterns anchored
            // at the search root (pi's tools/find.js).
            List<String> args = new ArrayList<>(List.of("fd", "--color=never", "--hidden"));
            if (!insideGitRepo(target)) {
                args.add("--no-require-git");
            }
            String effectivePattern = pattern.replaceAll("^(?:\\./)+", "");
            boolean isPathPattern = effectivePattern.contains("/");
            boolean ignoreCase = effectivePattern.equals(effectivePattern.toLowerCase());
            boolean isRelativePathPattern = isPathPattern && !Path.of(effectivePattern).isAbsolute();
            args.add("--glob");
            args.add("--max-results");
            args.add(String.valueOf(limit + 1));
            if (isPathPattern) {
                args.add("--full-path");
            }
            if (isRelativePathPattern) {
                String escapedRoot = target.toString().replaceAll("/+$", "").replaceAll("[\\\\*?\\[\\]{}]", "\\\\$&");
                effectivePattern = escapedRoot + "/" + effectivePattern;
                if (ignoreCase) {
                    args.add("--ignore-case");
                }
            }
            args.add("--");
            args.add(effectivePattern);
            args.add(target.toString());

            Process process = new ProcessBuilder(args).start();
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
            if (process.exitValue() != 0 && process.exitValue() != 1) {
                return null;
            }
            List<String> lines = new ArrayList<>();
            for (String line : sb.toString().split("\n")) {
                if (!line.isBlank()) {
                    Path result = Path.of(line);
                    String relative = result.isAbsolute() ? target.relativize(result).toString() : line;
                    lines.add(relative.replace('\\', '/'));
                }
            }
            boolean limitReached = lines.size() > limit;
            if (limitReached) {
                lines = lines.subList(0, limit);
            }
            if (lines.isEmpty()) {
                return "No files found";
            }
            java.util.Collections.sort(lines);
            String output = String.join("\n", lines);
            if (limitReached) {
                output += "\n\n[Result limit reached (" + limit + "). Narrow the pattern or path.]";
            }
            return output;
        } catch (IOException e) {
            return null; // fd not installed; fall back.
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    private static boolean insideGitRepo(Path start) {
        for (Path current = start.toAbsolutePath(); current != null; current = current.getParent()) {
            if (Files.exists(current.resolve(".git"))) {
                return true;
            }
        }
        return false;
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
