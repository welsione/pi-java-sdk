package welsione.pi.sdk.core;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Shell configuration helpers (pi's {@code utils/shell.ts}). */
public final class ShellConfig {
    public static final String SHELL_COMMAND_ENV_VAR = "PI_BASH_COMMAND";
    public static final List<String> POWERSHELL_ARGS = List.of(
            "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-Command");

    public record Config(String shell, List<String> args) {
    }

    private ShellConfig() {
    }

    public static final class PowerShellConfig {
        public String shell;
        public List<String> args = POWERSHELL_ARGS;
    }

    private static boolean exists(String path) {
        return path != null && Files.isExecutable(Path.of(path));
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    private static String findExecutable(String name) {
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null) return null;
        for (String dir : pathEnv.split(java.io.File.pathSeparator)) {
            if (dir.isBlank()) continue;
            Path candidate = Path.of(dir, name);
            if (Files.isExecutable(candidate)) return candidate.toString();
        }
        return null;
    }

    private static Config bashConfig(String shell) {
        return new Config(shell, List.of("-c"));
    }

    /** Resolve shell configuration: custom shell path, then platform defaults. */
    public static Config getShellConfig(String customShellPath) {
        if (customShellPath != null && !customShellPath.isBlank()) {
            if (!exists(customShellPath)) throw new IllegalArgumentException("Custom shell path not found: " + customShellPath);
            return bashConfig(customShellPath);
        }
        if (isWindows()) {
            for (String env : new String[]{"ProgramFiles", "ProgramFiles(x86)"}) {
                String base = System.getenv(env);
                if (base != null) {
                    Path candidate = Path.of(base, "Git", "bin", "bash.exe");
                    if (Files.exists(candidate)) return bashConfig(candidate.toString());
                }
            }
            String git = findExecutable("git.exe");
            if (git != null) {
                try {
                    Process p = new ProcessBuilder(git, "var", "GIT_SHELL_PATH").redirectErrorStream(true).start();
                    String out = new String(p.getInputStream().readAllBytes()).trim();
                    if (p.waitFor() == 0 && out.toLowerCase().endsWith("\\usr\\bin\\sh.exe")) {
                        Path bash = Path.of(out.substring(0, out.length() - "\\usr\\bin\\sh.exe".length()), "bin", "bash.exe");
                        if (Files.exists(bash)) return bashConfig(bash.toString());
                    }
                } catch (Exception ignored) {
                }
            }
            String bash = findExecutable("bash.exe");
            if (bash != null) return bashConfig(bash);
            throw new IllegalStateException("No bash shell found");
        }
        if (exists("/bin/bash")) return bashConfig("/bin/bash");
        String bash = findExecutable("bash");
        if (bash != null) return bashConfig(bash);
        return new Config("sh", List.of("-c"));
    }

    public static Config getShellConfig() {
        return getShellConfig(null);
    }

    public static PowerShellConfig getPowerShellConfig() {
        if (!isWindows()) throw new IllegalStateException("The powershell tool is only available on Windows.");
        PowerShellConfig config = new PowerShellConfig();
        String shell = findExecutable("pwsh.exe");
        String programFiles = System.getenv("ProgramFiles");
        if (shell == null && programFiles != null) {
            Path pwsh7 = Path.of(programFiles, "PowerShell", "7", "pwsh.exe");
            if (Files.exists(pwsh7)) shell = pwsh7.toString();
        }
        if (shell == null) shell = findExecutable("powershell.exe");
        String systemRoot = System.getenv("SystemRoot");
        if (shell == null && systemRoot != null) {
            Path ps = Path.of(systemRoot, "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
            if (Files.exists(ps)) shell = ps.toString();
        }
        if (shell == null) throw new IllegalStateException("No PowerShell executable found.");
        config.shell = shell;
        return config;
    }

    /** Remove binary/control characters that break display/storage. */
    public static String sanitizeBinaryOutput(String str) {
        if (str == null) return "";
        StringBuilder out = new StringBuilder(str.length());
        for (int i = 0; i < str.length(); i++) {
            char c = str.charAt(i);
            if ((c >= 0x00 && c <= 0x08) || c == 0x0B || c == 0x0C || (c >= 0x0E && c <= 0x1F)
                    || (c >= 0xFFF9 && c <= 0xFFFB)) {
                continue;
            }
            out.append(c);
        }
        return out.toString();
    }

    public static java.util.Map<String, String> getShellEnv() {
        java.util.Map<String, String> env = new java.util.LinkedHashMap<>(System.getenv());
        String pathKey = env.keySet().stream().filter(k -> k.equalsIgnoreCase("path")).findFirst().orElse("PATH");
        String binDir = welsione.pi.sdk.core.Config.getBinDir().toString();
        String current = env.getOrDefault(pathKey, "");
        if (!current.isEmpty() && !List.of(current.split(java.util.regex.Pattern.quote(java.io.File.pathSeparator))).contains(binDir)) {
            env.put(pathKey, binDir + java.io.File.pathSeparator + current);
        } else if (current.isEmpty()) {
            env.put(pathKey, binDir);
        }
        return env;
    }
}
