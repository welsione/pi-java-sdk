package welsione.pi.sdk.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Skill loading and prompt rendering, ported from pi's {@code core/skills.js}.
 *
 * <p>A skill is a directory containing {@code SKILL.md} with YAML frontmatter
 * ({@code name} optional, {@code description} required, {@code disable-model-invocation}),
 * parsed with a standard YAML parser ({@code jackson-dataformat-yaml} / SnakeYAML).
 * Default skill locations: {@code ~/.pi/agent/skills} and {@code .pi/skills} under the cwd
 * plus ancestor directories.</p>
 */
public final class Skills {

    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());

    /** A loaded skill. */
    public static final class Skill {
        public final String name;
        public final String description;
        public final Path filePath;
        public final Path baseDir;
        public final boolean disableModelInvocation;
        public final SourceInfo sourceInfo;

        public Skill(String name, String description, Path filePath, Path baseDir, boolean disableModelInvocation) {
            this(name, description, filePath, baseDir, disableModelInvocation, SourceInfo.forFile(filePath));
        }

        public Skill(String name, String description, Path filePath, Path baseDir,
                     boolean disableModelInvocation, SourceInfo sourceInfo) {
            this.name = name;
            this.description = description;
            this.filePath = filePath;
            this.baseDir = baseDir;
            this.disableModelInvocation = disableModelInvocation;
            this.sourceInfo = sourceInfo;
        }
    }

    private Skills() {
    }

    /** Create synthetic source info (pi's {@code createSyntheticSourceInfo} helper). */
    public static SourceInfo createSyntheticSourceInfo(String path) {
        return SourceInfo.synthetic(path);
    }

    /** Alias for {@link #formatForPrompt} matching pi's SDK export name. */
    public static String formatSkillsForPrompt(List<Skill> skills, String fileReadTool) {
        return formatForPrompt(skills, fileReadTool);
    }

    /** Load skills from a single directory of skill directories (or one skill directory). */
    public static List<Skill> loadSkillsFromDir(Path dir) {
        List<Skill> skills = new ArrayList<>();
        if (dir != null && Files.isDirectory(dir)) {
            if (Files.isRegularFile(dir.resolve("SKILL.md"))) {
                loadSkill(dir, skills);
            } else {
                loadFromSkillsDir(dir, skills);
            }
        }
        return skills;
    }

    /** Alias for {@link #loadFromPaths} matching pi's SDK export name. */
    public static List<Skill> loadSkills(Path agentDir, Path cwd, List<String> extraPaths, boolean includeDefaults) {
        return loadFromPaths(agentDir, cwd, extraPaths, includeDefaults);
    }

    /** Render the available-skills section for the system prompt (pi's formatSkillsForPrompt). */
    public static String formatForPrompt(List<Skill> skills, String fileReadTool) {
        List<Skill> visibleSkills = skills.stream().filter(skill -> !skill.disableModelInvocation).toList();
        if (visibleSkills.isEmpty()) {
            return "";
        }
        List<String> lines = new ArrayList<>();
        lines.add("The following skills provide specialized instructions for specific tasks.");
        if ("read".equals(fileReadTool)) {
            lines.add("Use the read tool to load a skill's file when the task matches its description.");
        } else if ("bash".equals(fileReadTool)) {
            lines.add("Use bash to load a skill's file when the task matches its description.");
        } else {
            lines.add("Load a skill's file when the task matches its description.");
        }
        lines.add("Resolve relative paths against the skill's directory (parent of SKILL.md). Use absolute paths in tool calls.");
        lines.add("");
        lines.add("<available_skills>");
        for (Skill skill : visibleSkills) {
            lines.add("  <skill>");
            lines.add("    <name>" + escapeXml(skill.name) + "</name>");
            lines.add("    <description>" + escapeXml(skill.description) + "</description>");
            lines.add("    <location>" + escapeXml(skill.filePath.toString()) + "</location>");
            lines.add("  </skill>");
        }
        lines.add("</available_skills>");
        return String.join("\n", lines);
    }

    /** Load skills from the default locations: agent dir and cwd plus ancestors. */
    public static List<Skill> loadDefault(Path agentDir, Path cwd) {
        return loadFromPaths(agentDir, cwd, List.of(), true);
    }

    /** Load skills from default locations plus explicit skill files/directories (pi's additionalSkillPaths). */
    public static List<Skill> loadFromPaths(Path agentDir, Path cwd, List<String> additionalPaths, boolean includeDefaults) {
        List<Skill> skills = new ArrayList<>();
        if (includeDefaults) {
            if (agentDir != null) {
                loadFromSkillsDir(agentDir.resolve("skills"), skills);
            }
            if (cwd != null) {
                Path current = cwd.toAbsolutePath().normalize();
                for (int depth = 0; depth <= 20; depth++) {
                    loadFromSkillsDir(current.resolve(".pi").resolve("skills"), skills);
                    Path parent = current.getParent();
                    if (parent == null || parent.equals(current)) {
                        break;
                    }
                    current = parent;
                }
            }
        }
        if (additionalPaths != null) {
            for (String raw : additionalPaths) {
                Path path = Path.of(raw);
                if (!path.isAbsolute() && cwd != null) {
                    path = cwd.resolve(path);
                }
                path = path.normalize();
                if (Files.isDirectory(path)) {
                    if (Files.isRegularFile(path.resolve("SKILL.md"))) {
                        loadSkill(path, skills);
                    } else {
                        loadFromSkillsDir(path, skills);
                    }
                } else if (Files.isRegularFile(path) && path.getFileName().toString().equals("SKILL.md")) {
                    loadSkill(path.getParent(), skills);
                }
            }
        }
        return skills;
    }

    private static void loadFromSkillsDir(Path skillsDir, List<Skill> skills) {
        try {
            if (!Files.isDirectory(skillsDir)) {
                return;
            }
            try (Stream<Path> dirs = Files.list(skillsDir)) {
                dirs.sorted().forEach(dir -> {
                    if (Files.isDirectory(dir)) {
                        loadSkill(dir, skills);
                    }
                });
            }
        } catch (IOException ignored) {
            // Unreadable skills dir; skip.
        }
    }

    private static void loadSkill(Path skillDir, List<Skill> skills) {
        Path skillFile = skillDir.resolve("SKILL.md");
        try {
            if (!Files.isRegularFile(skillFile)) {
                return;
            }
            String content = Files.readString(skillFile, StandardCharsets.UTF_8);
            if (content.startsWith("\uFEFF")) {
                content = content.substring(1);
            }
            String trimmed = content.stripLeading();
            if (!trimmed.startsWith("---")) {
                return;
            }
            int firstLineEnd = trimmed.indexOf('\n');
            if (firstLineEnd < 0) {
                return;
            }
            int closing = trimmed.indexOf("\n---", firstLineEnd);
            if (closing < 0) {
                return;
            }
            String frontmatter = trimmed.substring(firstLineEnd + 1, closing);
            JsonNode yaml;
            try {
                yaml = YAML.readTree(frontmatter);
            } catch (Exception e) {
                return; // Malformed frontmatter: skip the skill.
            }
            if (yaml == null || !yaml.isObject()) {
                return;
            }
            String name = yaml.path("name").isTextual() ? yaml.get("name").asText().strip() : null;
            String description = yaml.path("description").isTextual()
                    ? yaml.get("description").asText().strip() : null;
            JsonNode disableNode = yaml.path("disable-model-invocation");
            boolean disableModelInvocation = disableNode.isBoolean()
                    ? disableNode.asBoolean()
                    : "true".equalsIgnoreCase(disableNode.asText(""));
            if (name == null || name.isBlank()) {
                name = skillDir.getFileName().toString();
            }
            if (description == null || description.isBlank()) {
                return; // description required
            }
            skills.add(new Skill(name, description, skillFile, skillDir, disableModelInvocation));
        } catch (IOException ignored) {
            // Unreadable skill; skip.
        }
    }

    private static String escapeXml(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }
}