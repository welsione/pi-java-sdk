package welsione.pi.sdk.core;

import welsione.pi.sdk.util.Json;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Extension discovery/loading helpers (pi's extension {@code loader.ts} exports). */
public final class ExtensionLoader {
    private ExtensionLoader() {
    }

    private static void discoverInDir(Path dir, List<String> out) {
        if (dir == null || !Files.isDirectory(dir)) return;
        try (var stream = Files.list(dir)) {
            List<Path> entries = stream.sorted().toList();
            for (Path entry : entries) {
                if (Files.isRegularFile(entry)) {
                    String name = entry.getFileName().toString();
                    if (name.endsWith(".ts") || name.endsWith(".js") || name.endsWith(".mjs") || name.endsWith(".cjs")) {
                        out.add(entry.toAbsolutePath().normalize().toString());
                    }
                } else if (Files.isDirectory(entry)) {
                    for (String index : List.of("index.ts", "index.js")) {
                        Path idx = entry.resolve(index);
                        if (Files.isRegularFile(idx)) {
                            out.add(idx.toAbsolutePath().normalize().toString());
                            break;
                        }
                    }
                }
            }
        } catch (IOException ignored) {
        }
    }

    private static List<String> resolveExtensionEntries(Path dir) {
        List<String> entries = new ArrayList<>();
        Path packageJson = dir.resolve("package.json");
        if (Files.isRegularFile(packageJson)) {
            try {
                var root = Json.parse(Files.readString(packageJson));
                var pi = root.path("pi");
                var ext = pi.path("extensions");
                if (ext.isArray()) {
                    for (var node : ext) {
                        if (node.isTextual()) {
                            Path entry = dir.resolve(node.asText()).normalize();
                            if (Files.exists(entry)) entries.add(entry.toAbsolutePath().normalize().toString());
                        }
                    }
                    return entries;
                }
            } catch (Exception ignored) {
            }
        }
        for (String index : List.of("index.ts", "index.js")) {
            Path idx = dir.resolve(index);
            if (Files.isRegularFile(idx)) {
                entries.add(idx.toAbsolutePath().normalize().toString());
                break;
            }
        }
        return entries;
    }

    /** Discover project/global/configured extension paths and load them through the resource loader. */
    public static LoadExtensionsResult discoverAndLoadExtensions(List<String> configuredPaths, Path cwd, Path agentDir,
                                                                 EventBus eventBus) {
        Path resolvedCwd = cwd == null ? Path.of(System.getProperty("user.dir")) : cwd.toAbsolutePath().normalize();
        Path resolvedAgent = agentDir == null ? welsione.pi.sdk.ai.Credentials.defaultAgentDir()
                : agentDir.toAbsolutePath().normalize();
        Set<String> seen = new LinkedHashSet<>();
        List<String> allPaths = new ArrayList<>();
        List<String> local = new ArrayList<>();
        discoverInDir(resolvedCwd.resolve(Config.CONFIG_DIR_NAME).resolve("extensions"), local);
        for (String p : local) if (seen.add(p)) allPaths.add(p);
        local.clear();
        discoverInDir(resolvedAgent.resolve("extensions"), local);
        for (String p : local) if (seen.add(p)) allPaths.add(p);
        if (configuredPaths != null) {
            for (String configured : configuredPaths) {
                if (configured == null || configured.isBlank()) continue;
                Path resolved = Path.of(configured);
                if (!resolved.isAbsolute()) resolved = resolvedCwd.resolve(resolved);
                resolved = resolved.normalize();
                if (Files.isDirectory(resolved)) {
                    List<String> entries = resolveExtensionEntries(resolved);
                    if (entries.isEmpty()) discoverInDir(resolved, entries);
                    for (String p : entries) if (seen.add(p)) allPaths.add(p);
                } else {
                    String p = resolved.toAbsolutePath().normalize().toString();
                    if (seen.add(p)) allPaths.add(p);
                }
            }
        }
        DefaultResourceLoader.Options options = new DefaultResourceLoader.Options()
                .cwd(resolvedCwd).agentDir(resolvedAgent)
                .additionalExtensionPaths(allPaths);
        DefaultResourceLoader loader = new DefaultResourceLoader(options);
        return loader.getExtensions();
    }

    public static LoadExtensionsResult discoverAndLoadExtensions(List<String> configuredPaths, Path cwd, Path agentDir) {
        return discoverAndLoadExtensions(configuredPaths, cwd, agentDir, null);
    }

    /** Load extensions from explicit paths. */
    public static LoadExtensionsResult loadExtensions(List<String> paths, Path cwd, Path agentDir, EventBus eventBus) {
        DefaultResourceLoader.Options options = new DefaultResourceLoader.Options()
                .cwd(cwd).agentDir(agentDir).additionalExtensionPaths(paths == null ? List.of() : paths);
        return new DefaultResourceLoader(options).getExtensions();
    }
}
