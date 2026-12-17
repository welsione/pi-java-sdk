package welsione.pi.sdk.core;

import java.nio.file.Path;
import java.util.List;

/** Coherent cwd-bound services for one effective session cwd (pi's {@code AgentSessionServices}). */
public final class AgentSessionServices {
    public final Path cwd;
    public final Path agentDir;
    public final ModelRuntime modelRuntime;
    public final SettingsManager settingsManager;
    public final ResourceLoader resourceLoader;
    public final List<ResourceDiagnostic> diagnostics;

    public AgentSessionServices(Path cwd, Path agentDir, ModelRuntime modelRuntime,
                                SettingsManager settingsManager, ResourceLoader resourceLoader,
                                List<ResourceDiagnostic> diagnostics) {
        this.cwd = cwd;
        this.agentDir = agentDir;
        this.modelRuntime = modelRuntime;
        this.settingsManager = settingsManager;
        this.resourceLoader = resourceLoader;
        this.diagnostics = diagnostics == null ? List.of() : List.copyOf(diagnostics);
    }
}
