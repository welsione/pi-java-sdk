package welsione.pi.sdk.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import welsione.pi.sdk.util.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Basic package manager for pi packages (npm:, git URLs, and local paths) with settings
 * persistence and resource discovery. Mirrors pi's {@code DefaultPackageManager} API.
 */
public final class DefaultPackageManager {

    public static final class PathMetadata {
        public String source;
        public String scope;
        public String origin;
        public String baseDir;
        public String changelogPath;
        public String packageRoot;
    }

    public static final class ResolvedResource {
        public String path;
        public boolean enabled;
        public PathMetadata metadata;

        public ResolvedResource(String path, boolean enabled, PathMetadata metadata) {
            this.path = path;
            this.enabled = enabled;
            this.metadata = metadata;
        }
    }

    public static final class ResolvedPaths {
        public List<ResolvedResource> extensions = new ArrayList<>();
        public List<ResolvedResource> skills = new ArrayList<>();
        public List<ResolvedResource> prompts = new ArrayList<>();
        public List<ResolvedResource> themes = new ArrayList<>();
        public List<PackageInstallFailure> installFailures = new ArrayList<>();
    }

    public record PackageInstallFailure(String source, String scope, String message) {
    }

    public static final class ProgressEvent {
        public String type;
        public String action;
        public String source;
        public String message;
    }

    public static final class PackageUpdate {
        public String source;
        public String displayName;
        public String type; // npm | git
        public String scope;
    }

    public static final class ConfiguredPackage {
        public String source;
        public String scope;
        public boolean filtered;
        public String installedPath;
    }

    public static final class Options {
        public Path cwd;
        public Path agentDir;
        public SettingsManager settingsManager;

        public Options cwd(Path value) { cwd = value; return this; }
        public Options agentDir(Path value) { agentDir = value; return this; }
        public Options settingsManager(SettingsManager value) { settingsManager = value; return this; }
    }

    private final Path cwd;
    private final Path agentDir;
    private final SettingsManager settingsManager;
    private Function<ProgressEvent, Void> progressCallback;

    public DefaultPackageManager(Options options) {
        this.cwd = options.cwd != null ? options.cwd : Path.of(System.getProperty("user.dir"));
        this.agentDir = options.agentDir != null ? options.agentDir : SettingsManager.agentDir();
        this.settingsManager = options.settingsManager != null ? options.settingsManager
                : SettingsManager.create(cwd, agentDir);
    }

    /** Root directory for temporary extension checkouts. */
    public static Path getExtensionTempFolder(Path agentDir) {
        Path dir = agentDir != null ? agentDir : SettingsManager.agentDir();
        return dir.resolve("tmp");
    }

    public void setProgressCallback(java.util.function.Consumer<ProgressEvent> callback) {
        this.progressCallback = callback == null ? null : event -> {
            callback.accept(event);
            return null;
        };
    }

    private void emit(String type, String action, String source, String message) {
        if (progressCallback == null) return;
        ProgressEvent event = new ProgressEvent();
        event.type = type;
        event.action = action;
        event.source = source;
        event.message = message;
        progressCallback.apply(event);
    }

    // ---- settings persistence ----

    public boolean addSourceToSettings(String source, boolean local) {
        List<Object> packages = readConfiguredSources(local ? "project" : "user");
        if (packages.contains(source)) {
            return false;
        }
        packages.add(source);
        writeConfiguredSources(local ? "project" : "user", packages);
        return true;
    }

    public boolean removeSourceFromSettings(String source, boolean local) {
        List<Object> packages = readConfiguredSources(local ? "project" : "user");
        boolean removed = packages.removeIf(item -> sourceOf(item).equals(source));
        if (removed) {
            writeConfiguredSources(local ? "project" : "user", packages);
        }
        return removed;
    }

    private List<Object> readConfiguredSources(String scope) {
        Map<String, Object> settings = "project".equals(scope)
                ? settingsManager.getProjectSettings() : settingsManager.getGlobalSettings();
        List<Object> result = new ArrayList<>();
        Object packages = settings.get("packages");
        if (packages instanceof List<?> list) {
            for (Object item : list) {
                result.add(item);
            }
        }
        return result;
    }

    private void writeConfiguredSources(String scope, List<Object> packages) {
        if ("project".equals(scope)) {
            settingsManager.setProjectPackages(packages);
        } else {
            settingsManager.setPackages(packages);
        }
    }

    private static String sourceOf(Object item) {
        if (item instanceof String s) return s;
        if (item instanceof Map<?, ?> map) {
            Object source = map.get("source");
            return source == null ? "" : String.valueOf(source);
        }
        return String.valueOf(item);
    }

    public List<ConfiguredPackage> listConfiguredPackages() {
        List<ConfiguredPackage> result = new ArrayList<>();
        for (String[] scoped : List.of(new String[]{"project", "project"}, new String[]{"user", "user"})) {
            // placeholder to keep below loops explicit
        }
        for (Object item : readConfiguredSources("project")) {
            result.add(toConfigured(sourceOf(item), "project", item));
        }
        for (Object item : readConfiguredSources("user")) {
            result.add(toConfigured(sourceOf(item), "user", item));
        }
        return result;
    }

    private ConfiguredPackage toConfigured(String source, String scope, Object raw) {
        ConfiguredPackage pkg = new ConfiguredPackage();
        pkg.source = source;
        pkg.scope = scope;
        pkg.filtered = raw instanceof Map<?, ?> map && Boolean.FALSE.equals(map.get("autoload"));
        pkg.installedPath = getInstalledPath(source, scope);
        return pkg;
    }

    // ---- source parsing and paths ----

    private static final class ParsedSource {
        String type; // npm | git | local
        String spec;
        String name;
        String version;
        String host;
        String path;
        String ref;
        String repo;
    }

    private ParsedSource parseSource(String source) {
        ParsedSource parsed = new ParsedSource();
        if (source.startsWith("npm:")) {
            parsed.type = "npm";
            parsed.spec = source.substring(4).trim();
            int at = parsed.spec.lastIndexOf('@');
            if (at > 0) {
                parsed.name = parsed.spec.substring(0, at);
                parsed.version = parsed.spec.substring(at + 1);
            } else {
                parsed.name = parsed.spec;
            }
            return parsed;
        }
        String ref = null;
        String base = source;
        int hash = source.indexOf('#');
        if (hash > 0) {
            base = source.substring(0, hash);
            ref = source.substring(hash + 1);
        }
        java.util.regex.Matcher scp = java.util.regex.Pattern
                .compile("^(?:git\\+)?ssh://(?:[^@]+@)?([^/:]+)(?::\\d+)?/(.+?)(?:\\.git)?$").matcher(base);
        java.util.regex.Matcher scp2 = java.util.regex.Pattern
                .compile("^(?:[^@]+@)?([^:]+):(.+?)(?:\\.git)?$").matcher(base);
        java.util.regex.Matcher http = java.util.regex.Pattern
                .compile("^(?:git\\+)?(https?://[^/]+)/(.+?)(?:\\.git)?$").matcher(base);
        if (scp.matches() || scp2.matches() || http.matches()) {
            java.util.regex.Matcher matched = scp.matches() ? scp : (http.matches() ? http : scp2);
            matched.reset();
            matched.matches();
            parsed.type = "git";
            parsed.host = matched.group(1);
            parsed.path = matched.group(2);
            parsed.ref = ref;
            parsed.repo = parsed.host + "/" + parsed.path;
            return parsed;
        }
        parsed.type = "local";
        parsed.path = source;
        return parsed;
    }

    private Path resolveLocal(String input, Path baseDir) {
        String expanded = input.startsWith("~/")
                ? System.getProperty("user.home") + input.substring(1) : input;
        Path path = Path.of(expanded);
        return (path.isAbsolute() ? path : baseDir.resolve(path)).normalize();
    }

    private Path baseDirForScope(String scope) {
        if ("project".equals(scope)) {
            assertProjectTrusted(scope);
            return cwd.resolve(Config.CONFIG_DIR_NAME);
        }
        if ("user".equals(scope)) {
            return agentDir;
        }
        return cwd;
    }

    private void assertProjectTrusted(String scope) {
        if ("project".equals(scope) && !settingsManager.isProjectTrusted()) {
            throw new IllegalStateException("Project is not trusted; refusing to access project package storage");
        }
    }

    private Path npmInstallRoot(String scope) {
        if ("project".equals(scope)) {
            assertProjectTrusted(scope);
            return cwd.resolve(Config.CONFIG_DIR_NAME).resolve("npm");
        }
        if ("temporary".equals(scope)) {
            return getExtensionTempFolder(agentDir).resolve("npm");
        }
        return agentDir.resolve("npm");
    }

    private Path npmInstallPath(ParsedSource source, String scope) {
        return npmInstallRoot(scope).resolve("node_modules").resolve(source.name);
    }

    private Path gitInstallRoot(String scope) {
        if ("project".equals(scope)) {
            assertProjectTrusted(scope);
            return cwd.resolve(Config.CONFIG_DIR_NAME).resolve("git");
        }
        if ("temporary".equals(scope)) {
            return getExtensionTempFolder(agentDir).resolve("git");
        }
        return agentDir.resolve("git");
    }

    private Path gitInstallPath(ParsedSource source, String scope) {
        String safeHost = source.host.replaceAll("[^A-Za-z0-9._-]", "_");
        String safePath = source.path.replaceAll("[^A-Za-z0-9._/-]", "_");
        return gitInstallRoot(scope).resolve(safeHost).resolve(safePath).normalize();
    }

    public String getInstalledPath(String source, String scope) {
        ParsedSource parsed = parseSource(source);
        Path path;
        if ("npm".equals(parsed.type)) {
            path = npmInstallPath(parsed, scope);
        } else if ("git".equals(parsed.type)) {
            path = gitInstallPath(parsed, scope);
        } else {
            path = resolveLocal(parsed.path, baseDirForScope(scope));
        }
        return Files.exists(path) ? path.toString() : null;
    }

    // ---- install / remove / update ----

    public void install(String source, boolean local) {
        ParsedSource parsed = parseSource(source);
        String scope = local ? "project" : "user";
        emit("start", "install", source, "Installing " + source + "...");
        try {
            if ("npm".equals(parsed.type)) {
                Path root = npmInstallRoot(scope);
                Files.createDirectories(root);
                Path packageJson = root.resolve("package.json");
                if (!Files.exists(packageJson)) {
                    Files.writeString(packageJson, "{\"name\":\"pi-extensions\",\"private\":true}\n");
                }
                runCommand(List.of("npm", "install", parsed.spec, "--prefix", root.toString(),
                        "--legacy-peer-deps", "--no-audit", "--no-fund"), root);
            } else if ("git".equals(parsed.type)) {
                Path target = gitInstallPath(parsed, scope);
                Files.createDirectories(target.getParent());
                runCommand(List.of("git", "clone", "https://" + parsed.host + "/" + parsed.path + ".git",
                        target.toString()), cwd);
                if (parsed.ref != null && !parsed.ref.isBlank()) {
                    runCommand(List.of("git", "checkout", parsed.ref), target);
                }
            } else {
                Path path = resolveLocal(parsed.path, baseDirForScope(scope));
                if (!Files.exists(path)) {
                    throw new IllegalStateException("Path not found: " + path);
                }
            }
            emit("complete", "install", source, null);
        } catch (IOException | RuntimeException e) {
            emit("error", "install", source, e.getMessage());
            throw e instanceof RuntimeException re ? re : new IllegalStateException(e.getMessage(), e);
        }
    }

    public void installAndPersist(String source, boolean local) {
        install(source, local);
        addSourceToSettings(source, local);
    }

    public void remove(String source, boolean local) {
        ParsedSource parsed = parseSource(source);
        String scope = local ? "project" : "user";
        emit("start", "remove", source, "Removing " + source + "...");
        try {
            if ("npm".equals(parsed.type)) {
                Path root = npmInstallRoot(scope);
                Path installed = npmInstallPath(parsed, scope);
                if (Files.exists(installed) && Files.isDirectory(root)) {
                    runCommand(List.of("npm", "uninstall", parsed.name, "--prefix", root.toString(),
                            "--legacy-peer-deps", "--no-audit", "--no-fund"), root);
                }
            } else if ("git".equals(parsed.type)) {
                deleteRecursively(gitInstallPath(parsed, scope));
            }
            emit("complete", "remove", source, null);
        } catch (IOException | RuntimeException e) {
            emit("error", "remove", source, e.getMessage());
            throw e instanceof RuntimeException re ? re : new IllegalStateException(e.getMessage(), e);
        }
    }

    public boolean removeAndPersist(String source, boolean local) {
        remove(source, local);
        return removeSourceFromSettings(source, local);
    }

    public void update(String source) {
        List<String> sources = new ArrayList<>();
        if (source != null) {
            sources.add(source);
        } else {
            for (ConfiguredPackage pkg : listConfiguredPackages()) {
                sources.add(pkg.source);
            }
        }
        for (String item : sources) {
            boolean local = listConfiguredPackages().stream()
                    .anyMatch(p -> p.source.equals(item) && "project".equals(p.scope));
            ParsedSource parsed = parseSource(item);
            emit("start", "update", item, "Updating " + item + "...");
            try {
                if ("npm".equals(parsed.type)) {
                    install(item, local);
                } else if ("git".equals(parsed.type)) {
                    Path target = gitInstallPath(parsed, local ? "project" : "user");
                    if (Files.isDirectory(target)) {
                        runCommand(List.of("git", "pull", "--ff-only"), target);
                    } else {
                        install(item, local);
                    }
                }
                emit("complete", "update", item, null);
            } catch (IOException | RuntimeException e) {
                emit("error", "update", item, e.getMessage());
                if (e instanceof RuntimeException re) throw re;
                throw new IllegalStateException(e.getMessage(), e);
            }
        }
    }

    public List<PackageUpdate> checkForAvailableUpdates() {
        return List.of();
    }

    // ---- resource resolution ----

    public ResolvedPaths resolve() {
        return resolve(null);
    }

    public ResolvedPaths resolve(Function<String, String> onMissing) {
        ResolvedPaths paths = new ResolvedPaths();
        List<ConfiguredPackage> configured = listConfiguredPackages();
        // Project first so project resources win collisions.
        for (String scope : List.of("project", "user")) {
            for (ConfiguredPackage pkg : configured) {
                if (!scope.equals(pkg.scope)) continue;
                Path packageRoot = findPackageRoot(pkg.source, scope, onMissing);
                if (packageRoot == null) {
                    continue;
                }
                if (pkg.filtered) {
                    continue;
                }
                collectResources(packageRoot, pkg.source, scope, paths);
            }
        }
        return paths;
    }

    public ResolvedPaths resolveExtensionSources(List<String> sources, boolean local, boolean temporary) {
        ResolvedPaths paths = new ResolvedPaths();
        String scope = temporary ? "temporary" : (local ? "project" : "user");
        for (String source : sources) {
            ParsedSource parsed = parseSource(source);
            Path root;
            if ("local".equals(parsed.type)) {
                root = resolveLocal(parsed.path, temporary ? cwd : baseDirForScope(scope));
            } else if ("npm".equals(parsed.type)) {
                root = npmInstallPath(parsed, scope);
            } else {
                root = gitInstallPath(parsed, scope);
            }
            if (Files.exists(root)) {
                collectResources(root, source, scope, paths);
            }
        }
        return paths;
    }

    private Path findPackageRoot(String source, String scope, Function<String, String> onMissing) {
        ParsedSource parsed = parseSource(source);
        Path path;
        if ("npm".equals(parsed.type)) {
            path = npmInstallPath(parsed, scope);
        } else if ("git".equals(parsed.type)) {
            path = gitInstallPath(parsed, scope);
        } else {
            path = resolveLocal(parsed.path, baseDirForScope(scope));
        }
        if (Files.exists(path)) {
            return path;
        }
        if (onMissing != null) {
            String action = onMissing.apply(source);
            if ("install".equals(action)) {
                install(source, "project".equals(scope));
                return Files.exists(path) ? path : null;
            }
            if ("error".equals(action)) {
                throw new IllegalStateException("Package not installed: " + source);
            }
        }
        return "local".equals(parsed.type) ? (Files.exists(path) ? path : null) : null;
    }

    private void collectResources(Path packageRoot, String source, String scope, ResolvedPaths paths) {
        for (String type : List.of("extensions", "skills", "prompts", "themes")) {
            Path dir = packageRoot.resolve(type);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            PathMetadata metadata = new PathMetadata();
            metadata.source = source;
            metadata.scope = scope;
            metadata.origin = "package";
            metadata.baseDir = packageRoot.toString();
            metadata.packageRoot = packageRoot.toString();
            try (Stream<Path> stream = Files.walk(dir)) {
                stream.filter(Files::isRegularFile)
                        .sorted(Comparator.comparing(Path::toString))
                        .forEach(file -> {
                            ResolvedResource resource = new ResolvedResource(file.toString(), true, metadata);
                            switch (type) {
                                case "extensions" -> paths.extensions.add(resource);
                                case "skills" -> paths.skills.add(resource);
                                case "prompts" -> paths.prompts.add(resource);
                                case "themes" -> paths.themes.add(resource);
                                default -> {
                                }
                            }
                        });
            } catch (IOException ignored) {
                // Skip unreadable package resources.
            }
        }
    }

    private static void runCommand(List<String> command, Path cwd) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(command);
        if (cwd != null) {
            builder.directory(cwd.toFile());
        }
        builder.redirectErrorStream(true);
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        try {
            if (!process.waitFor(120, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IOException("Command timed out: " + String.join(" ", command));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw new IOException("Command interrupted: " + String.join(" ", command), e);
        }
        if (process.exitValue() != 0) {
            throw new IOException("Command failed (" + process.exitValue() + "): "
                    + String.join(" ", command) + "\n" + output);
        }
    }

    private static void deleteRecursively(Path path) throws IOException {
        if (!Files.exists(path)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(path)) {
            stream.sorted(Comparator.reverseOrder()).forEach(item -> {
                try {
                    Files.deleteIfExists(item);
                } catch (IOException ignored) {
                    // Best-effort removal.
                }
            });
        }
    }
}
