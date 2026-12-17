package welsione.pi.sdk.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import welsione.pi.sdk.ai.Credentials;
import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.ai.Models;
import welsione.pi.sdk.util.Json;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Configuration layer aligned with pi's {@code SettingsManager}: global settings from
 * {@code <agentDir>/settings.json}, typed accessors, and an in-memory variant.
 */
public class SettingsManager {
    /** Tools enabled at startup when {@code defaultTools} does not change them. */
    public static final List<String> DEFAULT_TOOL_NAMES = List.of("read", "bash", "edit", "write");
    public static final long DEFAULT_HTTP_IDLE_TIMEOUT_MS = 300_000;

    private final Path settingsFile;
    private final Path projectSettingsFile;
    private ObjectNode data = Json.MAPPER.createObjectNode();
    private ObjectNode projectData = Json.MAPPER.createObjectNode();
    private ObjectNode overridesData = Json.MAPPER.createObjectNode();
    private final List<Map<String, Object>> errors = new java.util.ArrayList<>();

    /** Default file-backed settings at {@code ~/.pi/agent/settings.json}. */
    public SettingsManager() {
        this(defaultSettingsFile());
    }

    /** File-backed settings at the given file, or in-memory when {@code settingsFile} is null. */
    public SettingsManager(Path settingsFile) {
        this(settingsFile, null);
    }

    /** Global + optional project settings ({@code <cwd>/.pi/settings.json}). */
    public SettingsManager(Path settingsFile, Path projectSettingsFile) {
        this.settingsFile = settingsFile;
        this.projectSettingsFile = projectSettingsFile;
        load();
    }

    /** File-backed settings at {@code <agentDir>/settings.json} (pi's {@code SettingsManager.create}). */
    public static SettingsManager create() {
        return new SettingsManager(defaultSettingsFile());
    }

    /** File-backed settings at {@code <agentDir>/settings.json} plus project {@code <cwd>/.pi/settings.json}. */
    public static SettingsManager create(Path cwd, Path agentDir) {
        Path dir = agentDir != null ? agentDir : Credentials.defaultAgentDir();
        Path project = cwd == null ? null : cwd.resolve(Config.CONFIG_DIR_NAME).resolve("settings.json");
        return new SettingsManager(dir.resolve("settings.json"), project);
    }

    /** In-memory settings with no backing file (pi's {@code SettingsManager.inMemory}). */
    public static SettingsManager inMemory() {
        return new SettingsManager(null);
    }

    /** Default settings file location. */
    public static Path defaultSettingsFile() {
        return agentDir().resolve("settings.json");
    }

    /** Default agent directory. */
    public static Path agentDir() {
        return Credentials.defaultAgentDir();
    }

    public Path settingsFile() {
        return settingsFile;
    }

    /** Reload from disk (no-op for in-memory). */
    public void reload() {
        load();
    }

    /** Read a JSON value by dotted path; overrides > project > global settings. */
    public Object get(String path) {
        Object overridden = readPath(overridesData, path);
        if (overridden != null) return overridden;
        JsonNode node = projectData;
        for (String part : path.split("\\.")) {
            if (node == null || !node.has(part)) {
                node = data;
                for (String part2 : path.split("\\.")) {
                    if (node == null || !node.has(part2)) {
                        return null;
                    }
                    node = node.get(part2);
                }
                return Json.toPlain(node);
            }
            node = node.get(part);
        }
        return Json.toPlain(node);
    }

    private static Object readPath(JsonNode root, String path) {
        if (root == null || path == null) return null;
        JsonNode node = root;
        for (String part : path.split("\\.")) {
            if (node == null || !node.has(part)) return null;
            node = node.get(part);
        }
        return Json.toPlain(node);
    }

    public Map<String, Object> getSettings() {
        Map<String, Object> merged = new java.util.LinkedHashMap<>();
        Object global = Json.toPlain(data);
        Object project = Json.toPlain(projectData);
        if (global instanceof Map<?, ?> g) g.forEach((k, v) -> merged.put(String.valueOf(k), v));
        if (project instanceof Map<?, ?> p) p.forEach((k, v) -> merged.put(String.valueOf(k), v));
        Object overrides = Json.toPlain(overridesData);
        if (overrides instanceof Map<?, ?> o) o.forEach((k, v) -> merged.put(String.valueOf(k), v));
        return merged;
    }

    public Map<String, Object> getGlobalSettings() {
        Object plain = Json.toPlain(data);
        return plain instanceof Map<?, ?> map ? (Map<String, Object>) map : new java.util.LinkedHashMap<>();
    }

    public Map<String, Object> getProjectSettings() {
        Object plain = Json.toPlain(projectData);
        return plain instanceof Map<?, ?> map ? (Map<String, Object>) map : new java.util.LinkedHashMap<>();
    }

    public boolean isProjectTrusted() {
        Object value = get("projectTrusted");
        return value instanceof Boolean b && b;
    }

    public void setProjectTrusted(boolean trusted) {
        set("projectTrusted", trusted);
    }

    public String getSteeringMode() {
        Object value = get("steeringMode");
        return value instanceof String s ? s : "one-at-a-time";
    }

    public void setSteeringMode(String mode) {
        set("steeringMode", mode);
    }

    public String getFollowUpMode() {
        Object value = get("followUpMode");
        return value instanceof String s ? s : "one-at-a-time";
    }

    public void setFollowUpMode(String mode) {
        set("followUpMode", mode);
    }

    public String getShellPath() {
        return get("shellPath") instanceof String s ? s : null;
    }

    public void setShellPath(String path) {
        set("shellPath", path);
    }

    public String getShellCommandPrefix() {
        return get("shellCommandPrefix") instanceof String s ? s : null;
    }

    public void setShellCommandPrefix(String prefix) {
        set("shellCommandPrefix", prefix);
    }

    public boolean getRetryEnabled() {
        Object value = get("retry.enabled");
        return !(value instanceof Boolean b) || b;
    }

    public void setRetryEnabled(boolean enabled) {
        set("retry.enabled", enabled);
    }

    public boolean getCompactionEnabled() {
        return compactionSettings().enabled();
    }

    public void setCompactionEnabled(boolean enabled) {
        set("compaction.enabled", enabled);
    }

    public void setImageAutoResize(boolean enabled) {
        set("images.autoResize", enabled);
    }

    public List<Object> getPackages() {
        Object value = get("packages");
        return value instanceof List<?> list ? new java.util.ArrayList<>(list) : new java.util.ArrayList<>();
    }

    public void setPackages(List<?> packages) {
        set("packages", packages);
    }

    public void setProjectPackages(List<?> packages) {
        setProject("packages", packages);
    }

    public List<String> getExtensionPaths() {
        return stringList("extensions");
    }

    public void setExtensionPaths(List<String> paths) {
        set("extensions", paths);
    }

    public void setProjectExtensionPaths(List<String> paths) {
        setProject("extensions", paths);
    }

    public List<String> getSkillPaths() {
        return stringList("skills");
    }

    public void setSkillPaths(List<String> paths) {
        set("skills", paths);
    }

    public void setProjectSkillPaths(List<String> paths) {
        setProject("skills", paths);
    }

    public List<String> getPromptTemplatePaths() {
        return stringList("prompts");
    }

    public void setPromptTemplatePaths(List<String> paths) {
        set("prompts", paths);
    }

    public void setProjectPromptTemplatePaths(List<String> paths) {
        setProject("prompts", paths);
    }

    public List<String> getThemePaths() {
        return stringList("themes");
    }

    public void setThemePaths(List<String> paths) {
        set("themes", paths);
    }

    public void setProjectThemePaths(List<String> paths) {
        setProject("themes", paths);
    }

    private List<String> stringList(String key) {
        Object value = get(key);
        if (value instanceof List<?> list) {
            List<String> result = new java.util.ArrayList<>();
            for (Object item : list) if (item instanceof String s) result.add(s);
            return result;
        }
        return new java.util.ArrayList<>();
    }

    private void setProject(String path, Object value) {
        if (projectSettingsFile == null) {
            set(path, value);
            return;
        }
        String[] parts = path.split("\\.");
        ObjectNode current = projectData;
        for (int i = 0; i < parts.length - 1; i++) {
            JsonNode child = current.get(parts[i]);
            if (child == null || !child.isObject()) {
                child = Json.MAPPER.createObjectNode();
                current.set(parts[i], child);
            }
            current = (ObjectNode) child;
        }
        if (value == null) current.remove(parts[parts.length - 1]);
        else current.set(parts[parts.length - 1], Json.valueToNode(value));
        persistProject();
    }

    /** Set a value and persist it when file-backed. */
    public void set(String path, Object value) {
        String[] parts = path.split("\\.");
        ObjectNode current = data;
        for (int i = 0; i < parts.length - 1; i++) {
            JsonNode child = current.get(parts[i]);
            if (child == null || !child.isObject()) {
                child = Json.MAPPER.createObjectNode();
                current.set(parts[i], child);
            }
            current = (ObjectNode) child;
        }
        if (value == null) {
            current.remove(parts[parts.length - 1]);
        } else {
            current.set(parts[parts.length - 1], Json.valueToNode(value));
        }
        persist();
    }

    public String getDefaultProvider() {
        return get("defaultProvider") instanceof String s ? s : null;
    }

    public String getDefaultModel() {
        return get("defaultModel") instanceof String s ? s : null;
    }

    public String getDefaultThinkingLevel() {
        return defaultThinkingLevel();
    }

    public void setDefaultProvider(String provider) {
        set("defaultProvider", provider);
    }

    public void setDefaultModel(String modelId) {
        set("defaultModel", modelId);
    }

    public void setDefaultModelAndProvider(String provider, String modelId) {
        set("defaultProvider", provider);
        set("defaultModel", modelId);
    }

    public void setDefaultThinkingLevel(String level) {
        set("defaultThinkingLevel", level);
    }

    @SuppressWarnings("unchecked")
    public List<String> getDefaultTools() {
        Object value = get("defaultTools");
        if (value == null) return null;
        List<String> entries = new java.util.ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) if (item instanceof String s) entries.add(s);
        }
        boolean hasPlain = entries.stream().anyMatch(e -> !e.startsWith("+") && !e.startsWith("-"));
        List<String> base = hasPlain || entries.isEmpty() ? entries.stream()
                .filter(e -> !e.startsWith("+") && !e.startsWith("-")).toList() : DEFAULT_TOOL_NAMES;
        return welsione.pi.sdk.cli.Args.applyToolModifiers(base, entries);
    }

    public void setDefaultTools(List<String> tools) {
        set("defaultTools", tools);
    }

    /** Cache-warming profile values (pi's {@code CACHE_WARMING_MODES}). */
    public static final java.util.List<String> CACHE_WARMING_MODES = java.util.List.of("off", "streaming", "idle");

    /** Cache-warming profile from global settings only; defaults to {@code "idle"}. */
    public String getCacheWarmingMode() {
        Object value = Json.toPlain(data.get("cacheWarming"));
        if (value instanceof String s && CACHE_WARMING_MODES.contains(s)) return s;
        return "idle";
    }

    public void setCacheWarmingMode(String mode) {
        set("cacheWarming", mode != null && CACHE_WARMING_MODES.contains(mode) ? mode : "idle");
    }

    public RetrySettings getRetrySettings() {
        return retry();
    }

    public void setRetrySettings(RetrySettings settings) {
        java.util.Map<String, Object> map = new java.util.LinkedHashMap<>();
        map.put("enabled", settings.enabled());
        map.put("maxRetries", settings.maxRetries());
        map.put("baseDelayMs", settings.baseDelayMs());
        map.put("maxAgentDelayMs", settings.maxAgentDelayMs());
        set("retry", map);
    }

    /** String appended to the system prompt before project context. */
    public String appendSystemPrompt() {
        Object prompt = get("appendSystemPrompt");
        return prompt instanceof String s ? s : "";
    }

    /** Default thinking level setting, if any. */
    public String defaultThinkingLevel() {
        Object level = get("defaultThinkingLevel");
        return level instanceof String s ? s : null;
    }

    /** Retry settings (enabled, max retries, base delay, max agent delay). */
    public RetrySettings retry() {
        Object retryValue = get("retry");
        if (retryValue instanceof Map<?, ?> map) {
            boolean enabled = map.get("enabled") instanceof Boolean b ? b : true;
            Object maxRetries = map.get("maxRetries");
            Object baseDelay = map.get("baseDelayMs");
            Object maxAgent = map.get("maxAgentDelayMs");
            int max = maxRetries instanceof Number n ? n.intValue() : DEFAULT_MAX_RETRIES;
            long delay = baseDelay instanceof Number n ? n.longValue() : DEFAULT_RETRY_BASE_DELAY_MS;
            long maxAgentDelay = maxAgent instanceof Number n ? n.longValue() : DEFAULT_MAX_AGENT_RETRY_DELAY_MS;
            return new RetrySettings(enabled, max, delay, maxAgentDelay);
        }
        return new RetrySettings(true, DEFAULT_MAX_RETRIES, DEFAULT_RETRY_BASE_DELAY_MS,
                DEFAULT_MAX_AGENT_RETRY_DELAY_MS);
    }

    private static final int DEFAULT_MAX_RETRIES = 3;
    private static final long DEFAULT_RETRY_BASE_DELAY_MS = 2000;
    private static final long DEFAULT_MAX_AGENT_RETRY_DELAY_MS = 60_000;

    public record RetrySettings(boolean enabled, int maxRetries, long baseDelayMs, long maxAgentDelayMs) {
        public RetrySettings(int maxRetries, long baseDelayMs) {
            this(true, maxRetries, baseDelayMs, DEFAULT_MAX_AGENT_RETRY_DELAY_MS);
        }

        public RetrySettings(boolean enabled, int maxRetries, long baseDelayMs) {
            this(enabled, maxRetries, baseDelayMs, DEFAULT_MAX_AGENT_RETRY_DELAY_MS);
        }
    }

    /** Compaction settings ({@code compaction.enabled/reserveTokens/keepRecentTokens}). */
    public Compaction.Settings compactionSettings() {
        Object value = get("compaction");
        if (value instanceof Map<?, ?> map) {
            boolean enabled = map.get("enabled") instanceof Boolean b ? b : Compaction.DEFAULT_SETTINGS.enabled();
            long reserve = map.get("reserveTokens") instanceof Number n ? n.longValue()
                    : Compaction.DEFAULT_SETTINGS.reserveTokens();
            long keep = map.get("keepRecentTokens") instanceof Number n ? n.longValue()
                    : Compaction.DEFAULT_SETTINGS.keepRecentTokens();
            return new Compaction.Settings(enabled, reserve, keep);
        }
        return Compaction.DEFAULT_SETTINGS;
    }

    /** Alias matching pi's method name. */
    public Compaction.Settings getCompactionSettings() {
        return compactionSettings();
    }

    /** Resolve the model to use from settings or the default. */
    public Model resolveDefaultModel() {
        String provider = get("defaultProvider") instanceof String s ? s : null;
        String modelId = get("defaultModel") instanceof String s ? s : null;
        if (provider != null && !provider.isBlank() && modelId != null && !modelId.isBlank()) {
            Model found = Models.getModel(provider, modelId);
            if (found != null) {
                return found;
            }
        }
        if (modelId != null && !modelId.isBlank()) {
            var byProviderPrefix = Models.find(modelId);
            if (byProviderPrefix.isPresent()) {
                return byProviderPrefix.get();
            }
            for (Model candidate : Models.getAllModels()) {
                if (candidate.id.equals(modelId)) {
                    return candidate;
                }
            }
        }
        return Models.getDefaultModel();
    }

    /** Whether image auto-resizing is enabled (default true). */
    public boolean getImageAutoResize() {
        Object value = get("images.autoResize");
        if (value instanceof Boolean b) {
            return b;
        }
        Object top = get("autoResizeImages");
        return !(top instanceof Boolean b) || b;
    }

    private void load() {
        data = readFile(settingsFile);
        projectData = readFile(projectSettingsFile);
    }

    private static ObjectNode readFile(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            return Json.MAPPER.createObjectNode();
        }
        try {
            JsonNode parsed = Json.parse(Files.readString(file));
            return parsed.isObject() ? (ObjectNode) parsed : Json.MAPPER.createObjectNode();
        } catch (IOException | RuntimeException e) {
            return Json.MAPPER.createObjectNode();
        }
    }

    private void persistProject() {
        if (projectSettingsFile == null) return;
        try {
            if (projectSettingsFile.getParent() != null) {
                Files.createDirectories(projectSettingsFile.getParent());
            }
            Files.writeString(projectSettingsFile, Json.WRITER.writeValueAsString(projectData) + "\n");
        } catch (IOException ignored) {
            // Best-effort persistence.
        }
    }

    private void persist() {
        if (settingsFile == null) {
            return;
        }
        try {
            if (settingsFile.getParent() != null) {
                Files.createDirectories(settingsFile.getParent());
            }
            Files.writeString(settingsFile, Json.WRITER.writeValueAsString(data) + "\n");
        } catch (IOException ignored) {
            // Could not persist; in-memory only.
        }
    }

    // ---- remaining pi SettingsManager accessors ----

    /** Apply additional overrides on top of current settings (in-memory). */
    @SuppressWarnings("unchecked")
    public void applyOverrides(Map<String, Object> overrides) {
        if (overrides == null) return;
        mergeInto(overridesData, overrides);
    }

    @SuppressWarnings("unchecked")
    private static void mergeInto(ObjectNode target, Map<String, Object> source) {
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            JsonNode existing = target.get(entry.getKey());
            if (existing != null && existing.isObject() && entry.getValue() instanceof Map<?, ?> map) {
                mergeInto((ObjectNode) existing, (Map<String, Object>) map);
            } else if (entry.getValue() == null) {
                target.remove(entry.getKey());
            } else {
                target.set(entry.getKey(), Json.valueToNode(entry.getValue()));
            }
        }
    }

    public void flush() {
        persist();
    }

    public List<Map<String, Object>> drainErrors() {
        List<Map<String, Object>> drained = new java.util.ArrayList<>(errors);
        errors.clear();
        return drained;
    }

    private Object getGlobal(String path) {
        return readPath(data, path);
    }

    private boolean bool(String path, boolean fallback) {
        Object v = get(path);
        return v instanceof Boolean b ? b : fallback;
    }

    private long number(String path, long fallback) {
        Object v = get(path);
        return v instanceof Number n ? n.longValue() : fallback;
    }

    public String getLastChangelogVersion() {
        Object v = get("lastChangelogVersion");
        return v instanceof String s ? s : null;
    }

    public void setLastChangelogVersion(String version) {
        set("lastChangelogVersion", version);
    }

    public boolean getRadiusIntroShown() {
        return Boolean.TRUE.equals(getGlobal("radiusIntroShown"));
    }

    public void setRadiusIntroShown() {
        set("radiusIntroShown", true);
    }

    @SuppressWarnings("unchecked")
    public String getExtensionChangelogVersion(String key) {
        Object value = get("extensionChangelogVersions");
        if (value instanceof Map<?, ?> map && map.get(key) instanceof String s) return s;
        return null;
    }

    @SuppressWarnings("unchecked")
    public void setExtensionChangelogVersion(String key, String version) {
        Object current = getGlobal("extensionChangelogVersions");
        Map<String, Object> map = current instanceof Map<?, ?> m
                ? new java.util.LinkedHashMap<>((Map<String, Object>) m) : new java.util.LinkedHashMap<>();
        map.put(key, version);
        set("extensionChangelogVersions", map);
    }

    public String getSessionDir() {
        Object value = get("sessionDir");
        return value instanceof String s && !s.isBlank()
                ? Path.of(s).toAbsolutePath().normalize().toString() : null;
    }

    public String getThemeSetting() {
        Object value = get("theme");
        return value instanceof String s ? s : null;
    }

    public String getTheme() {
        String theme = getThemeSetting();
        return theme != null && theme.contains("/") ? null : theme;
    }

    public void setTheme(String theme) {
        set("theme", theme);
    }

    @SuppressWarnings("unchecked")
    public String getModelThinkingLevel(String provider, String modelId) {
        Object value = get("modelThinkingLevels");
        if (value instanceof Map<?, ?> map) {
            Object level = map.get(provider + "/" + modelId);
            if (level instanceof String s) return s;
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    public Map<String, String> getAllModelThinkingLevels() {
        Object value = get("modelThinkingLevels");
        Map<String, String> result = new java.util.LinkedHashMap<>();
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (e.getValue() instanceof String s) result.put(String.valueOf(e.getKey()), s);
            }
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    public void setModelThinkingLevel(String provider, String modelId, String level) {
        Object current = getGlobal("modelThinkingLevels");
        Map<String, Object> map = current instanceof Map<?, ?> m
                ? new java.util.LinkedHashMap<>((Map<String, Object>) m) : new java.util.LinkedHashMap<>();
        map.put(provider + "/" + modelId, level);
        set("modelThinkingLevels", map);
    }

    @SuppressWarnings("unchecked")
    public void removeModelThinkingLevel(String provider, String modelId) {
        Object current = getGlobal("modelThinkingLevels");
        if (!(current instanceof Map<?, ?> m)) return;
        Map<String, Object> map = new java.util.LinkedHashMap<>((Map<String, Object>) m);
        map.remove(provider + "/" + modelId);
        if (map.isEmpty()) set("modelThinkingLevels", null);
        else set("modelThinkingLevels", map);
    }

    public String getTransport() {
        Object value = get("transport");
        return value instanceof String s ? s : "auto";
    }

    public void setTransport(String transport) {
        set("transport", transport);
    }

    public String getSessionShareDestination() {
        Object value = get("sessionShareDestination");
        return "gist".equals(value) || "radius".equals(value) ? (String) value : "auto";
    }

    public void setSessionShareDestination(String destination) {
        set("sessionShareDestination", destination);
    }

    public long getCompactionReserveTokens() {
        return getCompactionReserveTokens(null);
    }

    public long getCompactionKeepRecentTokens() {
        return getCompactionKeepRecentTokens(null);
    }

    private long compactionTokenSetting(String field, Model model, long fallback) {
        Object compaction = get("compaction");
        long ordinary = fallback;
        if (compaction instanceof Map<?, ?> map) {
            Object value = map.get(field);
            if (value instanceof Number n) ordinary = n.longValue();
            if (model != null) {
                Object overrides = map.get("modelOverrides");
                if (overrides instanceof Map<?, ?> om) {
                    Object entry = om.get(model.provider + "/" + model.id);
                    if (entry instanceof Map<?, ?> em && em.get(field) instanceof Number n) {
                        return n.longValue();
                    }
                }
            }
        }
        return ordinary;
    }

    public long getCompactionReserveTokens(Model model) {
        return compactionTokenSetting("reserveTokens", model, Compaction.DEFAULT_SETTINGS.reserveTokens());
    }

    public long getCompactionKeepRecentTokens(Model model) {
        return compactionTokenSetting("keepRecentTokens", model, Compaction.DEFAULT_SETTINGS.keepRecentTokens());
    }

    public Compaction.Settings getCompactionSettings(Model model) {
        return new Compaction.Settings(getCompactionEnabled(), getCompactionReserveTokens(model),
                getCompactionKeepRecentTokens(model));
    }

    public record BranchSummarySettings(long reserveTokens, boolean skipPrompt) {
    }

    public BranchSummarySettings getBranchSummarySettings() {
        Object value = get("branchSummary");
        long reserve = 16384;
        boolean skipPrompt = false;
        if (value instanceof Map<?, ?> map) {
            if (map.get("reserveTokens") instanceof Number n) reserve = n.longValue();
            if (map.get("skipPrompt") instanceof Boolean b) skipPrompt = b;
        }
        return new BranchSummarySettings(reserve, skipPrompt);
    }

    public boolean getBranchSummarySkipPrompt() {
        return getBranchSummarySettings().skipPrompt();
    }

    public long getHttpIdleTimeoutMs() {
        Long parsed = parseTimeoutSetting(get("httpIdleTimeoutMs"));
        return parsed == null ? DEFAULT_HTTP_IDLE_TIMEOUT_MS : parsed;
    }

    public void setHttpIdleTimeoutMs(long timeoutMs) {
        if (timeoutMs < 0) throw new IllegalArgumentException("Invalid httpIdleTimeoutMs setting: " + timeoutMs);
        set("httpIdleTimeoutMs", timeoutMs);
    }

    public record ProviderRetrySettings(Long timeoutMs, Integer maxRetries, long maxRetryDelayMs) {
    }

    public ProviderRetrySettings getProviderRetrySettings() {
        Object retry = get("retry");
        Long timeoutMs = null;
        Integer maxRetries = null;
        long maxRetryDelayMs = 60_000;
        if (retry instanceof Map<?, ?> rmap && rmap.get("provider") instanceof Map<?, ?> pm) {
            if (pm.get("timeoutMs") instanceof Number n) timeoutMs = n.longValue();
            if (pm.get("maxRetries") instanceof Number n) maxRetries = n.intValue();
            if (pm.get("maxRetryDelayMs") instanceof Number n) maxRetryDelayMs = n.longValue();
        }
        return new ProviderRetrySettings(timeoutMs, maxRetries, maxRetryDelayMs);
    }

    public Long getWebSocketConnectTimeoutMs() {
        return parseTimeoutSetting(get("websocketConnectTimeoutMs"));
    }

    private static Long parseTimeoutSetting(Object value) {
        if (value instanceof String s) {
            String trimmed = s.trim();
            if (trimmed.equalsIgnoreCase("disabled")) return 0L;
            if (trimmed.isEmpty()) return null;
            try {
                value = Double.parseDouble(trimmed);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        if (value instanceof Number n) {
            double d = n.doubleValue();
            if (Double.isFinite(d) && d >= 0) return (long) Math.floor(d);
        }
        return null;
    }

    public boolean getHideThinkingBlock() {
        return bool("hideThinkingBlock", false);
    }

    public void setHideThinkingBlock(boolean hide) {
        set("hideThinkingBlock", hide);
    }

    public String getExternalEditorCommand() {
        Object configured = get("externalEditor");
        if (configured instanceof String s && !s.trim().isEmpty()) return s;
        String envEditor = System.getenv("VISUAL");
        if (envEditor == null || envEditor.isBlank()) envEditor = System.getenv("EDITOR");
        if (envEditor != null && !envEditor.isBlank()) return envEditor;
        return System.getProperty("os.name", "").toLowerCase().contains("win") ? "notepad" : "nano";
    }

    public Object getQuietStartup() {
        Object value = get("quietStartup");
        return Boolean.TRUE.equals(value) || "header".equals(value) ? value : Boolean.FALSE;
    }

    public void setQuietStartup(Object quiet) {
        set("quietStartup", quiet);
    }

    public String getDefaultProjectTrust() {
        Object value = getGlobal("defaultProjectTrust");
        return "always".equals(value) || "never".equals(value) ? (String) value : "ask";
    }

    public void setDefaultProjectTrust(String trust) {
        set("defaultProjectTrust", trust);
    }

    public List<String> getNpmCommand() {
        Object value = get("npmCommand");
        if (value instanceof List<?> list) {
            List<String> result = new java.util.ArrayList<>();
            for (Object item : list) if (item instanceof String s) result.add(s);
            return result;
        }
        return null;
    }

    public void setNpmCommand(List<String> command) {
        set("npmCommand", command);
    }

    public boolean getCollapseChangelog() {
        return bool("collapseChangelog", false);
    }

    public void setCollapseChangelog(boolean collapse) {
        set("collapseChangelog", collapse);
    }

    public boolean getEnableAnalytics() {
        return bool("enableAnalytics", false);
    }

    public String getTrackingId() {
        Object value = get("trackingId");
        return value instanceof String s ? s : null;
    }

    public void setEnableAnalytics(boolean enabled) {
        set("enableAnalytics", enabled);
        if (enabled && getTrackingId() == null) {
            set("trackingId", java.util.UUID.randomUUID().toString());
        }
    }

    public String getOrCreateDeviceId() {
        Object value = getGlobal("deviceId");
        if (value instanceof String s) return s;
        String id = java.util.UUID.randomUUID().toString();
        set("deviceId", id);
        return id;
    }

    public boolean getEnableSkillCommands() {
        return bool("enableSkillCommands", true);
    }

    public void setEnableSkillCommands(boolean enabled) {
        set("enableSkillCommands", enabled);
    }

    public Map<String, Object> getThinkingBudgets() {
        Object value = get("thinkingBudgets");
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new java.util.LinkedHashMap<>();
            map.forEach((k, v) -> result.put(String.valueOf(k), v));
            return result;
        }
        return null;
    }

    public Map<String, Object> getTerminalCapabilityOverrides() {
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        Object terminal = get("terminal");
        if (terminal instanceof Map<?, ?> map) {
            Object images = map.get("images");
            if (Boolean.FALSE.equals(images)) result.put("images", null);
            else if ("kitty".equals(images) || "iterm2".equals(images)) result.put("images", images);
            if (map.get("trueColor") instanceof Boolean b) result.put("trueColor", b);
            if (map.get("hyperlinks") instanceof Boolean b) result.put("hyperlinks", b);
        }
        return result;
    }

    public boolean getShowImages() {
        return terminalBool("showImages", true);
    }

    public void setShowImages(boolean show) {
        set("terminal.showImages", show);
    }

    public long getImageWidthCells() {
        Object terminal = get("terminal");
        if (terminal instanceof Map<?, ?> map && map.get("imageWidthCells") instanceof Number n) {
            return Math.max(1, n.longValue());
        }
        return 60;
    }

    public void setImageWidthCells(long width) {
        set("terminal.imageWidthCells", Math.max(1, width));
    }

    public boolean getClearOnShrink() {
        Object terminal = get("terminal");
        if (terminal instanceof Map<?, ?> map && map.get("clearOnShrink") instanceof Boolean b) return b;
        return "1".equals(System.getenv("PI_CLEAR_ON_SHRINK"));
    }

    public void setClearOnShrink(boolean enabled) {
        set("terminal.clearOnShrink", enabled);
    }

    public boolean getShowTerminalProgress() {
        return terminalBool("showTerminalProgress", false);
    }

    public void setShowTerminalProgress(boolean enabled) {
        set("terminal.showTerminalProgress", enabled);
    }

    private boolean terminalBool(String key, boolean fallback) {
        Object terminal = get("terminal");
        if (terminal instanceof Map<?, ?> map && map.get(key) instanceof Boolean b) return b;
        return fallback;
    }

    public String getTuiMode() {
        return "regular".equals(get("tuiMode")) ? "regular" : "fullscreen";
    }

    public void setTuiMode(String mode) {
        set("tuiMode", mode);
    }

    public String getFullscreenExitOutput() {
        return "resume-hint".equals(get("fullscreenExitOutput")) ? "resume-hint" : "transcript";
    }

    public void setFullscreenExitOutput(String output) {
        set("fullscreenExitOutput", output);
    }

    public String getFullscreenScrollbar() {
        Object value = get("fullscreenScrollbar");
        return "always".equals(value) || "hidden".equals(value) ? (String) value : "auto";
    }

    public void setFullscreenScrollbar(String mode) {
        set("fullscreenScrollbar", mode);
    }

    public boolean getFullscreenCopyOnSelect() {
        return bool("fullscreenCopyOnSelect", true);
    }

    public void setFullscreenCopyOnSelect(boolean enabled) {
        set("fullscreenCopyOnSelect", enabled);
    }

    public Object getFullscreenWheelScrollLines() {
        Object value = get("fullscreenWheelScrollLines");
        if (value instanceof Number n && Double.isFinite(n.doubleValue())) {
            return Math.max(1, Math.min(100, n.longValue()));
        }
        return "auto";
    }

    public void setFullscreenWheelScrollLines(Object lines) {
        if (lines instanceof String s && "auto".equals(s)) set("fullscreenWheelScrollLines", "auto");
        else if (lines instanceof Number n) set("fullscreenWheelScrollLines",
                Math.max(1, Math.min(100, n.longValue())));
    }

    public boolean getBlockImages() {
        Object images = get("images");
        if (images instanceof Map<?, ?> map && map.get("blockImages") instanceof Boolean b) return b;
        return false;
    }

    public void setBlockImages(boolean blocked) {
        set("images.blockImages", blocked);
    }

    public List<String> getEnabledModels() {
        Object value = get("enabledModels");
        if (value instanceof List<?> list) {
            List<String> result = new java.util.ArrayList<>();
            for (Object item : list) if (item instanceof String s) result.add(s);
            return result;
        }
        return null;
    }

    public void setEnabledModels(List<String> patterns) {
        set("enabledModels", patterns);
    }

    public String getDoubleEscapeAction() {
        Object value = get("doubleEscapeAction");
        return "fork".equals(value) || "none".equals(value) ? (String) value : "tree";
    }

    public void setDoubleEscapeAction(String action) {
        set("doubleEscapeAction", action);
    }

    public String getTreeFilterMode() {
        Object value = get("treeFilterMode");
        List<String> valid = List.of("default", "no-tools", "user-only", "labeled-only", "all");
        return value instanceof String s && valid.contains(s) ? s : "default";
    }

    public void setTreeFilterMode(String mode) {
        set("treeFilterMode", mode);
    }

    public boolean getShowHardwareCursor() {
        Object value = get("showHardwareCursor");
        if (value instanceof Boolean b) return b;
        return "1".equals(System.getenv("PI_HARDWARE_CURSOR"));
    }

    public void setShowHardwareCursor(boolean enabled) {
        set("showHardwareCursor", enabled);
    }

    public long getEditorPaddingX() {
        return number("editorPaddingX", 0);
    }

    public void setEditorPaddingX(long padding) {
        set("editorPaddingX", Math.max(0, Math.min(3, padding)));
    }

    public int getOutputPad() {
        Object value = get("outputPad");
        return value instanceof Number n && n.intValue() == 0 ? 0 : 1;
    }

    public void setOutputPad(int padding) {
        set("outputPad", padding == 0 ? 0 : 1);
    }

    public long getAutocompleteMaxVisible() {
        return number("autocompleteMaxVisible", 5);
    }

    public void setAutocompleteMaxVisible(long maxVisible) {
        set("autocompleteMaxVisible", Math.max(3, Math.min(20, maxVisible)));
    }

    public String getCodeBlockIndent() {
        Object markdown = get("markdown");
        if (markdown instanceof Map<?, ?> map && map.get("codeBlockIndent") instanceof String s) return s;
        return "  ";
    }

    public String getMermaidRenderingMode() {
        Object markdown = get("markdown");
        if (markdown instanceof Map<?, ?> map && map.get("mermaid") instanceof String s
                && ("off".equals(s) || "final".equals(s))) return s;
        return "streaming";
    }

    public void setMermaidRenderingMode(String mode) {
        set("markdown.mermaid", mode);
    }

    public Map<String, Object> getWarnings() {
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("anthropicExtraUsage", true);
        Object warnings = get("warnings");
        if (warnings instanceof Map<?, ?> map) {
            map.forEach((k, v) -> result.put(String.valueOf(k), v));
        }
        return result;
    }

    public void setWarnings(Map<String, Object> warnings) {
        set("warnings", warnings == null ? null : new java.util.LinkedHashMap<>(warnings));
    }

    public Map<String, Object> getNotices() {
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("cacheMisses", false);
        result.put("cacheWarming", false);
        result.put("compactionCosts", false);
        result.put("reasoningDrops", false);
        Object notices = get("notices");
        if (notices instanceof Map<?, ?> map) {
            map.forEach((k, v) -> result.put(String.valueOf(k), v));
        }
        return result;
    }

    public void setNotice(String key, boolean shown) {
        Object current = getGlobal("notices");
        Map<String, Object> map = new java.util.LinkedHashMap<>();
        if (current instanceof Map<?, ?> m) m.forEach((k, v) -> map.put(String.valueOf(k), v));
        map.put(key, shown);
        set("notices", map);
    }
}
