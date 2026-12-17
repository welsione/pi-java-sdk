package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.Content;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Context file loading, ported from pi's {@code core/system-prompt.js} context-file logic:
 * {@code AGENTS.override.md}, {@code AGENTS.md}, {@code AGENTS.MD}, {@code CLAUDE.md},
 * {@code CLAUDE.MD}, walked up from the working directory and merged deepest-first with
 * {@code <!-- #region path -->} wrappers.
 */
public final class ContextFiles {

    private static final List<String> FILE_NAMES = List.of("AGENTS.override.md", "AGENTS.md", "AGENTS.MD", "CLAUDE.md", "CLAUDE.MD");
    private static final int MAX_DEPTH = 20;

    private ContextFiles() {
    }

    /** Load project context files from the working directory upward. */
    /** Alias matching pi's exported {@code loadProjectContextFiles}. */
    public static List<SystemPromptBuilder.ContextFile> loadProjectContextFiles(Path cwd) {
        return load(cwd);
    }

    public static List<SystemPromptBuilder.ContextFile> load(Path cwd) {
        List<SystemPromptBuilder.ContextFile> files = new ArrayList<>();
        Path current = cwd.toAbsolutePath().normalize();
        for (int depth = 0; depth <= MAX_DEPTH; depth++) {
            for (String name : FILE_NAMES) {
                Path candidate = current.resolve(name);
                try {
                    if (Files.isRegularFile(candidate)) {
                        String content = Files.readString(candidate, StandardCharsets.UTF_8).trim();
                        if (!content.isEmpty()) {
                            files.add(new SystemPromptBuilder.ContextFile(candidate.toString(), content));
                        }
                    }
                } catch (IOException ignored) {
                    // Unreadable file; skip.
                }
            }
            Path parent = current.getParent();
            if (parent == null || parent.equals(current)) {
                break;
            }
            current = parent;
        }
        // Deepest (most specific) first.
        files.sort(Comparator.comparing((SystemPromptBuilder.ContextFile file) -> Path.of(file.path()).getNameCount()).reversed());
        return files;
    }
}