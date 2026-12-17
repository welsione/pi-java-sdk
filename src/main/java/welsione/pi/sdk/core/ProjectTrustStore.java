package welsione.pi.sdk.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import welsione.pi.sdk.util.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** Persisted project trust decisions (pi's {@code ProjectTrustStore}). */
public final class ProjectTrustStore {

    public record Entry(String path, boolean decision) {
    }

    private final Path trustPath;
    private final Map<String, Boolean> decisions = new LinkedHashMap<>();

    public ProjectTrustStore(Path agentDir) {
        Path dir = agentDir != null ? agentDir : SettingsManager.agentDir();
        this.trustPath = dir.resolve("trust.json");
        load();
    }

    /** Stored decision for a cwd, or {@code null} when not set. */
    public Boolean get(Path cwd) {
        return decisions.get(normalize(cwd));
    }

    public Entry getEntry(Path cwd) {
        String key = normalize(cwd);
        Boolean decision = decisions.get(key);
        return decision == null ? null : new Entry(key, decision);
    }

    public void set(Path cwd, Boolean decision) {
        String key = normalize(cwd);
        if (decision == null) {
            decisions.remove(key);
        } else {
            decisions.put(key, decision);
        }
        save();
    }

    public void setMany(Map<Path, Boolean> updates) {
        for (Map.Entry<Path, Boolean> entry : updates.entrySet()) {
            String key = normalize(entry.getKey());
            if (entry.getValue() == null) {
                decisions.remove(key);
            } else {
                decisions.put(key, entry.getValue());
            }
        }
        save();
    }

    /** Parent directory whose trust decision applies to {@code cwd}, if any. */
    public static Path getProjectTrustParentPath(Path cwd) {
        if (cwd == null) {
            return null;
        }
        Path parent = cwd.toAbsolutePath().normalize().getParent();
        return parent;
    }

    /** Trust options list for a cwd (minimal counterpart of pi's {@code getProjectTrustOptions}). */
    public static java.util.List<java.util.Map<String, Object>> getProjectTrustOptions(Path cwd, boolean includeSessionOnly) {
        java.util.List<java.util.Map<String, Object>> options = new java.util.ArrayList<>();
        Path parent = getProjectTrustParentPath(cwd);
        if (parent != null) {
            options.add(java.util.Map.of("label", "Trust parent: " + parent, "trusted", true,
                    "updates", java.util.List.of(java.util.Map.of("path", parent.toString(), "decision", true))));
        }
        options.add(java.util.Map.of("label", "Trust this project: " + cwd, "trusted", true,
                "updates", java.util.List.of(java.util.Map.of("path", cwd == null ? "" : cwd.toString(), "decision", true))));
        return options;
    }

    /** Whether a cwd has trust-requiring project resources ({@code .pi} entries or {@code .agents/skills}). */
    public static boolean hasTrustRequiringProjectResources(Path cwd) {
        if (cwd == null) {
            return false;
        }
        Path piDir = cwd.resolve(".pi");
        if (Files.isDirectory(piDir)) {
            try (var entries = Files.list(piDir)) {
                if (entries.findAny().isPresent()) {
                    return true;
                }
            } catch (IOException ignored) {
                // Treat unreadable as no resources.
            }
        }
        Path agentsSkills = cwd.resolve(".agents").resolve("skills");
        if (Files.isDirectory(agentsSkills)) {
            try (var entries = Files.list(agentsSkills)) {
                if (entries.findAny().isPresent()) {
                    return true;
                }
            } catch (IOException ignored) {
                // Ignore.
            }
        }
        return false;
    }

    private static String normalize(Path cwd) {
        return cwd == null ? "" : cwd.toAbsolutePath().normalize().toString();
    }

    private void load() {
        if (!Files.isRegularFile(trustPath)) {
            return;
        }
        try {
            JsonNode root = Json.parse(Files.readString(trustPath, StandardCharsets.UTF_8));
            JsonNode projects = root.path("projects");
            if (projects.isObject()) {
                var fields = projects.fields();
                while (fields.hasNext()) {
                    var entry = fields.next();
                    JsonNode decision = entry.getValue().get("decision");
                    if (decision != null && decision.isBoolean()) {
                        decisions.put(entry.getKey(), decision.asBoolean());
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // Malformed trust file: start empty.
        }
    }

    private void save() {
        try {
            ObjectNode root = Json.MAPPER.createObjectNode();
            ObjectNode projects = root.putObject("projects");
            for (Map.Entry<String, Boolean> entry : decisions.entrySet()) {
                projects.putObject(entry.getKey()).put("decision", entry.getValue());
            }
            if (trustPath.getParent() != null) {
                Files.createDirectories(trustPath.getParent());
            }
            Files.writeString(trustPath, Json.WRITER.writeValueAsString(root) + "\n", StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // Best-effort persistence.
        }
    }
}
