package welsione.pi.sdk.core;

import java.nio.file.Files;
import java.nio.file.Path;

/** SDK config constants and path helpers (pi's {@code config.ts}). */
public final class Config {
    public static final String CONFIG_DIR_NAME = ".pi";
    public static final String PACKAGE_NAME = "@earendil-works/pi-coding-agent";
    public static final String APP_NAME = "pi";
    public static final String APP_TITLE = "π";
    public static final String VERSION = "1.10.0";
    public static final String ENV_AGENT_DIR = "PI_CODING_AGENT_DIR";
    public static final String ENV_SESSION_DIR = "PI_CODING_AGENT_SESSION_DIR";
    private static final String DEFAULT_SHARE_VIEWER_URL = "https://pi.dev/session/";

    private Config() {
    }

    private static Path home() {
        return Path.of(System.getProperty("user.home", ""));
    }

    /** Global agent config directory ({@code ~/.pi/agent}) before env override. */
    public static Path getHomeAgentDir() {
        return home().resolve(CONFIG_DIR_NAME).resolve("agent");
    }

    /** Agent config directory, honoring {@code PI_CODING_AGENT_DIR} / {@code TAU_CODING_AGENT_DIR}. */
    public static Path getAgentDir() {
        String env = System.getenv(ENV_AGENT_DIR);
        if (env == null || env.isBlank()) env = System.getenv("TAU_CODING_AGENT_DIR");
        if (env != null && !env.isBlank()) return expandTildePath(env);
        return getHomeAgentDir();
    }

    public static boolean usesDefaultAgentDir() {
        return getAgentDir().normalize().toAbsolutePath().equals(getHomeAgentDir().normalize().toAbsolutePath());
    }

    public static Path expandTildePath(String path) {
        if (path == null) return null;
        if (path.equals("~")) return home();
        if (path.startsWith("~/") || path.startsWith("~\\")) return home().resolve(path.substring(2)).normalize();
        return Path.of(path).toAbsolutePath().normalize();
    }

    /** Directory containing resources shipped with the SDK (classpath root not exposed as a file path). */
    public static Path getPackageDir() {
        String env = System.getenv("PI_PACKAGE_DIR");
        if (env != null && !env.isBlank()) return expandTildePath(env);
        return Path.of(".").toAbsolutePath().normalize();
    }

    public static Path getPackageJsonPath() {
        return getPackageDir().resolve("package.json");
    }

    public static Path getReadmePath() {
        return getPackageDir().resolve("README.md");
    }

    public static Path getDocsPath() {
        return getPackageDir().resolve("docs");
    }

    public static Path getExamplesPath() {
        return getPackageDir().resolve("examples");
    }

    public static Path getChangelogPath() {
        return getPackageDir().resolve("CHANGELOG.md");
    }

    public static Path getExportTemplateDir() {
        Path packageDir = getPackageDir();
        Path source = packageDir.resolve("src");
        return (Files.isDirectory(source) ? source : packageDir.resolve("dist")).resolve("core").resolve("export-html");
    }

    public static Path getThemesDir() {
        Path packageDir = getPackageDir();
        Path source = packageDir.resolve("src");
        return (Files.isDirectory(source) ? source : packageDir.resolve("dist"))
                .resolve("modes").resolve("interactive").resolve("theme");
    }

    public static Path getCustomThemesDir() {
        return getAgentDir().resolve("themes");
    }

    public static Path getModelsPath() {
        return getAgentDir().resolve("models.json");
    }

    public static Path getAuthPath() {
        return getAgentDir().resolve("auth.json");
    }

    public static Path getSettingsPath() {
        return getAgentDir().resolve("settings.json");
    }

    public static Path getToolsDir() {
        return getAgentDir().resolve("tools");
    }

    public static Path getBinDir() {
        return getAgentDir().resolve("bin");
    }

    public static Path getPromptsDir() {
        return getAgentDir().resolve("prompts");
    }

    public static Path getSessionsDir() {
        return getAgentDir().resolve("sessions");
    }

    public static Path getDebugLogPath() {
        return getAgentDir().resolve(APP_NAME + "-debug.log");
    }

    public static String getShareViewerUrl(String gistId) {
        String baseUrl = System.getenv("PI_SHARE_VIEWER_URL");
        if (baseUrl == null || baseUrl.isBlank()) baseUrl = DEFAULT_SHARE_VIEWER_URL;
        return baseUrl + "#" + gistId;
    }
}
