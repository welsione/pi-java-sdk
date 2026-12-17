package welsione.pi.sdk.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Prompt templates, ported from pi's {@code core/prompt-templates.js}: markdown files with
 * YAML frontmatter loaded from {@code <agentDir>/prompts/} and {@code <cwd>/.pi/prompts/},
 * expanded when a prompt starts with {@code /<template> ...}.
 */
public final class PromptTemplates {

    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());
    private static final Pattern EXPAND_PATTERN = Pattern.compile("^/([^\\s]+)(?:\\s+([\\s\\S]*))?$");
    private static final Pattern SUBSTITUTE_PATTERN = Pattern.compile(
            "\\$\\{(\\d+|ARGUMENTS|@):-([^}]*)\\}|\\$\\{@:(\\d+)(?::(\\d+))?\\}|\\$(ARGUMENTS|@|\\d+)");

    /** One prompt template. */
    public record PromptTemplate(String name, String description, String argumentHint, String content, Path filePath) {
    }

    private PromptTemplates() {
    }

    /** Parse command arguments respecting quoted strings (bash-style). */
    public static List<String> parseCommandArgs(String argsString) {
        List<String> args = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean hasToken = false;
        Character inQuote = null;
        int quoteStart = 0;
        for (int i = 0; i < argsString.length(); i++) {
            char c = argsString.charAt(i);
            if (inQuote != null) {
                if (c == '\\' && i + 1 < argsString.length() && argsString.charAt(i + 1) == inQuote) {
                    current.append(inQuote);
                    i++;
                } else if (c == inQuote) {
                    inQuote = null;
                } else {
                    current.append(c);
                }
            } else if ((c == '"' || c == '\'') && !hasToken) {
                inQuote = c;
                quoteStart = i;
                hasToken = true;
            } else if (Character.isWhitespace(c)) {
                if (hasToken) {
                    args.add(current.toString());
                    current.setLength(0);
                    hasToken = false;
                }
            } else {
                current.append(c);
                hasToken = true;
            }
            if (inQuote != null && i == argsString.length() - 1) {
                // Unclosed quote: keep the quote character as text and re-parse the rest.
                inQuote = null;
                current.setLength(0);
                current.append(argsString.charAt(quoteStart));
                i = quoteStart;
            }
        }
        if (hasToken) {
            args.add(current.toString());
        }
        return args;
    }

    /** Substitute argument placeholders in template content ($1, $@, $ARGUMENTS, defaults, slices). */
    public static String substituteArgs(String content, List<String> args) {
        String allArgs = String.join(" ", args);
        Matcher matcher = SUBSTITUTE_PATTERN.matcher(content);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            String replacement;
            String defaultTarget = matcher.group(1);
            String defaultValue = matcher.group(2);
            String sliceStart = matcher.group(3);
            String sliceLength = matcher.group(4);
            String simple = matcher.group(5);
            if (defaultTarget != null) {
                String value;
                if ("@".equals(defaultTarget) || "ARGUMENTS".equals(defaultTarget)) {
                    value = allArgs;
                } else {
                    int index = Integer.parseInt(defaultTarget) - 1;
                    value = index >= 0 && index < args.size() ? args.get(index) : null;
                }
                replacement = value != null && !value.isEmpty() ? value : defaultValue;
            } else if (sliceStart != null) {
                int start = Integer.parseInt(sliceStart) - 1;
                if (start < 0) {
                    start = 0;
                }
                if (start > args.size()) {
                    start = args.size();
                }
                int end;
                if (sliceLength != null) {
                    int length = Integer.parseInt(sliceLength);
                    end = Math.min(args.size(), start + Math.max(0, length));
                } else {
                    end = args.size();
                }
                replacement = String.join(" ", args.subList(start, end));
            } else if ("ARGUMENTS".equals(simple) || "@".equals(simple)) {
                replacement = allArgs;
            } else {
                int index = Integer.parseInt(simple) - 1;
                replacement = index >= 0 && index < args.size() ? args.get(index) : "";
            }
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    /** Load prompt templates from global prompts dir, project prompts dir, and explicit paths. */
    public static List<PromptTemplate> load(Path cwd, Path agentDir, List<String> promptPaths, boolean includeDefaults) {
        List<PromptTemplate> templates = new ArrayList<>();
        if (includeDefaults) {
            if (agentDir != null) {
                loadFromDir(agentDir.resolve("prompts"), templates);
            }
            if (cwd != null) {
                loadFromDir(cwd.resolve(".pi").resolve("prompts"), templates);
            }
        }
        if (promptPaths != null) {
            for (String raw : promptPaths) {
                Path resolved = Path.of(raw);
                if (!resolved.isAbsolute() && cwd != null) {
                    resolved = cwd.resolve(resolved);
                }
                resolved = resolved.normalize();
                if (!Files.exists(resolved)) {
                    continue;
                }
                if (Files.isDirectory(resolved)) {
                    loadFromDir(resolved, templates);
                } else if (Files.isRegularFile(resolved) && resolved.getFileName().toString().endsWith(".md")) {
                    PromptTemplate template = loadFile(resolved);
                    if (template != null) {
                        templates.add(template);
                    }
                }
            }
        }
        return templates;
    }

    /** Expand a prompt template if {@code text} starts with {@code /}<template>: returns the expanded content or original text. */
    public static String expand(String text, List<PromptTemplate> templates) {
        if (text == null || !text.startsWith("/") || templates == null || templates.isEmpty()) {
            return text;
        }
        Matcher match = EXPAND_PATTERN.matcher(text);
        if (!match.matches()) {
            return text;
        }
        String name = match.group(1);
        String argsString = match.group(2) == null ? "" : match.group(2);
        for (PromptTemplate template : templates) {
            if (template.name().equals(name)) {
                List<String> args = parseCommandArgs(argsString);
                return substituteArgs(template.content(), args);
            }
        }
        return text;
    }

    private static void loadFromDir(Path dir, List<PromptTemplate> templates) {
        if (dir == null || !Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> entries = Files.list(dir)) {
            entries.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".md"))
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .forEach(path -> {
                        PromptTemplate template = loadFile(path);
                        if (template != null) {
                            templates.add(template);
                        }
                    });
        } catch (IOException ignored) {
            // Unreadable prompts dir; skip like pi's loader diagnostics.
        }
    }

    private static PromptTemplate loadFile(Path filePath) {
        String raw;
        try {
            raw = Files.readString(filePath, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
        String body;
        JsonNode frontmatter = null;
        String text = raw.startsWith("\uFEFF") ? raw.substring(1) : raw;
        String trimmed = text.stripLeading();
        if (trimmed.startsWith("---")) {
            int firstLineEnd = trimmed.indexOf('\n');
            if (firstLineEnd > 0) {
                int closing = trimmed.indexOf("\n---", firstLineEnd);
                if (closing > 0) {
                    String yaml = trimmed.substring(firstLineEnd + 1, closing);
                    try {
                        frontmatter = YAML.readTree(yaml);
                    } catch (Exception e) {
                        return null;
                    }
                    body = trimmed.substring(closing + 4);
                    if (body.startsWith("\n")) {
                        body = body.substring(1);
                    }
                } else {
                    body = raw;
                }
            } else {
                body = raw;
            }
        } else {
            body = raw;
        }
        String fileName = filePath.getFileName().toString();
        String name = fileName.endsWith(".md") ? fileName.substring(0, fileName.length() - 3) : fileName;
        String description = frontmatter != null && frontmatter.path("description").isTextual()
                ? frontmatter.get("description").asText() : "";
        if (description.isBlank()) {
            for (String line : body.split("\n")) {
                if (!line.isBlank()) {
                    description = line.strip();
                    if (description.length() > 60) {
                        description = description.substring(0, 60) + "...";
                    }
                    break;
                }
            }
        }
        String argumentHint = frontmatter != null && frontmatter.path("argument-hint").isTextual()
                ? frontmatter.get("argument-hint").asText() : null;
        return new PromptTemplate(name, description, argumentHint, body, filePath);
    }
}
