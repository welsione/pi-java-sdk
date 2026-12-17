package welsione.pi.sdk.tools;

import welsione.pi.sdk.agent.AgentTool;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Built-in tool factories, ported from pi's {@code tools/index.js}: the coding tool set
 * (read, bash, edit, write), the read-only set (read, ls, grep, find), and every tool.
 */
public final class Tools {

    /** Tool names in pi's canonical order. */
    public static final List<String> ALL_TOOL_NAMES = List.of("read", "bash", "powershell", "edit", "write", "grep", "find", "ls");
    /** pi's default active tools for coding sessions. */
    public static final List<String> CODING_TOOL_NAMES = List.of("read", "bash", "edit", "write");
    /** Read-only tools (no file mutation). */
    public static final List<String> READ_ONLY_TOOL_NAMES = List.of("read", "ls", "grep", "find");

    private Tools() {
    }

    /** Definitions for every built-in tool. */
    public static Map<String, ToolDefinition> allDefinitions(Path cwd) {
        Map<String, ToolDefinition> definitions = new LinkedHashMap<>();
        definitions.put("read", readDefinition());
        definitions.put("bash", bashDefinition());
        definitions.put("edit", editDefinition());
        definitions.put("write", writeDefinition());
        definitions.put("grep", grepDefinition());
        definitions.put("find", findDefinition());
        definitions.put("ls", lsDefinition());
        definitions.put("powershell", powerShellDefinition());
        return definitions;
    }

    /** Create the default coding tools (read, bash, edit, write). */
    public static List<AgentTool> createCodingTools(Path cwd) {
        List<AgentTool> tools = new ArrayList<>();
        for (String name : CODING_TOOL_NAMES) {
            tools.add(createTool(name, cwd));
        }
        return tools;
    }

    /** Create the read-only tools (read, ls, grep, find). */
    public static List<AgentTool> createReadOnlyTools(Path cwd) {
        List<AgentTool> tools = new ArrayList<>();
        for (String name : READ_ONLY_TOOL_NAMES) {
            tools.add(createTool(name, cwd));
        }
        return tools;
    }

    // ---- pi SDK tool-definition factory names ----

    public static ToolDefinition readToolDefinition() { return allDefinitions(Path.of(".")).get("read"); }
    public static ToolDefinition writeToolDefinition() { return allDefinitions(Path.of(".")).get("write"); }
    public static ToolDefinition editToolDefinition() { return allDefinitions(Path.of(".")).get("edit"); }
    public static ToolDefinition bashToolDefinition() { return allDefinitions(Path.of(".")).get("bash"); }
    public static ToolDefinition grepToolDefinition() { return allDefinitions(Path.of(".")).get("grep"); }
    public static ToolDefinition findToolDefinition() { return allDefinitions(Path.of(".")).get("find"); }
    public static ToolDefinition lsToolDefinition() { return allDefinitions(Path.of(".")).get("ls"); }
    public static ToolDefinition definition(String name) { return allDefinitions(Path.of(".")).get(name); }

    // ---- pi SDK factory names ----

    public static AgentTool createReadTool(Path cwd) { return new ReadTool(cwd); }
    public static AgentTool createReadTool(Path cwd, Map<String, Object> options) { return new ReadTool(cwd); }
    public static AgentTool createWriteTool(Path cwd) { return new WriteTool(cwd); }
    public static AgentTool createWriteTool(Path cwd, Map<String, Object> options) { return new WriteTool(cwd); }
    public static AgentTool createEditTool(Path cwd) { return new EditTool(cwd); }
    public static AgentTool createEditTool(Path cwd, Map<String, Object> options) { return new EditTool(cwd); }
    public static AgentTool createBashTool(Path cwd) { return new BashTool(cwd); }
    public static AgentTool createBashTool(Path cwd, Map<String, Object> options) { return new BashTool(cwd); }
    public static AgentTool createGrepTool(Path cwd) { return new GrepTool(cwd); }
    public static AgentTool createGrepTool(Path cwd, Map<String, Object> options) { return new GrepTool(cwd); }
    public static AgentTool createFindTool(Path cwd) { return new FindTool(cwd); }
    public static AgentTool createFindTool(Path cwd, Map<String, Object> options) { return new FindTool(cwd); }
    public static AgentTool createLsTool(Path cwd) { return new LsTool(cwd); }
    public static AgentTool createLsTool(Path cwd, Map<String, Object> options) { return new LsTool(cwd); }

    /** PowerShell is only available on Windows in pi; this port targets POSIX shells. */
    public static AgentTool createPowerShellTool(Path cwd) { return new PowerShellTool(cwd); }
    public static AgentTool createPowerShellTool(Path cwd, Map<String, Object> options) { return new PowerShellTool(cwd); }

    public static List<AgentTool> createCodingTools(Path cwd, ToolsOptions options) {
        ToolsOptions opts = options == null ? new ToolsOptions() : options;
        return List.of(new ReadTool(cwd, opts.read), new BashTool(cwd, opts.bash),
                new EditTool(cwd, opts.edit), new WriteTool(cwd, opts.write));
    }

    public static List<AgentTool> createReadOnlyTools(Path cwd, ToolsOptions options) {
        ToolsOptions opts = options == null ? new ToolsOptions() : options;
        return List.of(new ReadTool(cwd, opts.read), new GrepTool(cwd, opts.grep),
                new FindTool(cwd, opts.find), new LsTool(cwd, opts.ls));
    }

    public static Map<String, AgentTool> createAllTools(Path cwd, ToolsOptions options) {
        ToolsOptions opts = options == null ? new ToolsOptions() : options;
        Map<String, AgentTool> map = new LinkedHashMap<>();
        map.put("read", new ReadTool(cwd, opts.read));
        map.put("bash", new BashTool(cwd, opts.bash));
        map.put("powershell", new PowerShellTool(cwd, opts.powershell));
        map.put("edit", new EditTool(cwd, opts.edit));
        map.put("write", new WriteTool(cwd, opts.write));
        map.put("grep", new GrepTool(cwd, opts.grep));
        map.put("find", new FindTool(cwd, opts.find));
        map.put("ls", new LsTool(cwd, opts.ls));
        return map;
    }

    public static List<ToolDefinition> createCodingToolDefinitions(Path cwd, ToolsOptions options) {
        ToolsOptions opts = options == null ? new ToolsOptions() : options;
        return List.of(createReadToolDefinition(cwd, opts.read), createBashToolDefinition(cwd, opts.bash),
                createEditToolDefinition(cwd, opts.edit), createWriteToolDefinition(cwd, opts.write));
    }

    public static List<ToolDefinition> createReadOnlyToolDefinitions(Path cwd, ToolsOptions options) {
        ToolsOptions opts = options == null ? new ToolsOptions() : options;
        return List.of(createReadToolDefinition(cwd, opts.read), createGrepToolDefinition(cwd, opts.grep),
                createFindToolDefinition(cwd, opts.find), createLsToolDefinition(cwd, opts.ls));
    }

    public static Map<String, ToolDefinition> createAllToolDefinitions(Path cwd, ToolsOptions options) {
        ToolsOptions opts = options == null ? new ToolsOptions() : options;
        Map<String, ToolDefinition> map = new LinkedHashMap<>();
        map.put("read", createReadToolDefinition(cwd, opts.read));
        map.put("bash", createBashToolDefinition(cwd, opts.bash));
        map.put("powershell", createPowerShellToolDefinition(cwd, opts.powershell));
        map.put("edit", createEditToolDefinition(cwd, opts.edit));
        map.put("write", createWriteToolDefinition(cwd, opts.write));
        map.put("grep", createGrepToolDefinition(cwd, opts.grep));
        map.put("find", createFindToolDefinition(cwd, opts.find));
        map.put("ls", createLsToolDefinition(cwd, opts.ls));
        return map;
    }

    public static ToolDefinition createToolDefinition(String toolName, Path cwd, ToolsOptions options) {
        ToolsOptions opts = options == null ? new ToolsOptions() : options;
        return switch (toolName) {
            case "read" -> createReadToolDefinition(cwd, opts.read);
            case "bash" -> createBashToolDefinition(cwd, opts.bash);
            case "powershell" -> createPowerShellToolDefinition(cwd, opts.powershell);
            case "edit" -> createEditToolDefinition(cwd, opts.edit);
            case "write" -> createWriteToolDefinition(cwd, opts.write);
            case "grep" -> createGrepToolDefinition(cwd, opts.grep);
            case "find" -> createFindToolDefinition(cwd, opts.find);
            case "ls" -> createLsToolDefinition(cwd, opts.ls);
            default -> throw new IllegalArgumentException("Unknown built-in tool: " + toolName);
        };
    }

    public static AgentTool createTool(String toolName, Path cwd, ToolsOptions options) {
        ToolsOptions opts = options == null ? new ToolsOptions() : options;
        return switch (toolName) {
            case "read" -> new ReadTool(cwd, opts.read);
            case "bash" -> new BashTool(cwd, opts.bash);
            case "powershell" -> new PowerShellTool(cwd, opts.powershell);
            case "edit" -> new EditTool(cwd, opts.edit);
            case "write" -> new WriteTool(cwd, opts.write);
            case "grep" -> new GrepTool(cwd, opts.grep);
            case "find" -> new FindTool(cwd, opts.find);
            case "ls" -> new LsTool(cwd, opts.ls);
            default -> throw new IllegalArgumentException("Unknown built-in tool: " + toolName);
        };
    }

    public static AgentTool createReadTool(Path cwd, ReadToolOptions options) { return new ReadTool(cwd, options); }
    public static AgentTool createWriteTool(Path cwd, WriteToolOptions options) { return new WriteTool(cwd, options); }
    public static AgentTool createEditTool(Path cwd, EditToolOptions options) { return new EditTool(cwd, options); }
    public static AgentTool createBashTool(Path cwd, BashToolOptions options) { return new BashTool(cwd, options); }
    public static AgentTool createGrepTool(Path cwd, GrepToolOptions options) { return new GrepTool(cwd, options); }
    public static AgentTool createFindTool(Path cwd, FindToolOptions options) { return new FindTool(cwd, options); }
    public static AgentTool createLsTool(Path cwd, LsToolOptions options) { return new LsTool(cwd, options); }
    public static AgentTool createPowerShellTool(Path cwd, PowerShellToolOptions options) { return new PowerShellTool(cwd, options); }

    public static ToolDefinition createReadToolDefinition(Path cwd, ReadToolOptions options) {
        ReadTool prototype = new ReadTool(Path.of("."), options);
        return new ToolDefinition("read", prototype.description(), prototype.parameters(), snippet("read"),
                guidelines("read"), (dir, ignored) -> new ReadTool(dir, options));
    }
    public static ToolDefinition createWriteToolDefinition(Path cwd, WriteToolOptions options) {
        WriteTool prototype = new WriteTool(Path.of("."), options);
        return new ToolDefinition("write", prototype.description(), prototype.parameters(), snippet("write"),
                guidelines("write"), (dir, ignored) -> new WriteTool(dir, options));
    }
    public static ToolDefinition createEditToolDefinition(Path cwd, EditToolOptions options) {
        EditTool prototype = new EditTool(Path.of("."), options);
        return new ToolDefinition("edit", prototype.description(), prototype.parameters(), snippet("edit"),
                guidelines("edit"), (dir, ignored) -> new EditTool(dir, options));
    }
    public static ToolDefinition createBashToolDefinition(Path cwd, BashToolOptions options) {
        BashTool prototype = new BashTool(Path.of("."), options);
        return new ToolDefinition("bash", prototype.description(), prototype.parameters(), snippet("bash"),
                guidelines("bash"), (dir, ignored) -> new BashTool(dir, options));
    }
    public static ToolDefinition createGrepToolDefinition(Path cwd, GrepToolOptions options) {
        GrepTool prototype = new GrepTool(Path.of("."), options);
        return new ToolDefinition("grep", prototype.description(), prototype.parameters(), snippet("grep"),
                guidelines("grep"), (dir, ignored) -> new GrepTool(dir, options));
    }
    public static ToolDefinition createFindToolDefinition(Path cwd, FindToolOptions options) {
        FindTool prototype = new FindTool(Path.of("."), options);
        return new ToolDefinition("find", prototype.description(), prototype.parameters(), snippet("find"),
                guidelines("find"), (dir, ignored) -> new FindTool(dir, options));
    }
    public static ToolDefinition createLsToolDefinition(Path cwd, LsToolOptions options) {
        LsTool prototype = new LsTool(Path.of("."), options);
        return new ToolDefinition("ls", prototype.description(), prototype.parameters(), snippet("ls"),
                guidelines("ls"), (dir, ignored) -> new LsTool(dir, options));
    }
    public static ToolDefinition createPowerShellToolDefinition(Path cwd, PowerShellToolOptions options) {
        PowerShellTool prototype = new PowerShellTool(Path.of("."), options);
        return new ToolDefinition("powershell", prototype.description(), prototype.parameters(), snippet("powershell"),
                guidelines("powershell"), (dir, ignored) -> new PowerShellTool(dir, options));
    }

    /** Local shell execution operations used by the bash tool (pi's {@code createLocalBashOperations}). */
    public static BashOperations createLocalBashOperations() {
        return BashOperations.local(null);
    }

    public static BashOperations createLocalBashOperations(String shellPath) {
        return BashOperations.local(shellPath);
    }

    /** Local PowerShell execution operations (uses pwsh/powershell when installed). */
    public static PowerShellOperations createLocalPowerShellOperations() {
        return (command, cwd, options) -> {
            String shell = null;
            for (String candidate : List.of("pwsh", "powershell")) {
                try {
                    Process p = new ProcessBuilder(candidate, "-NoProfile", "-Command", "$PSVersionTable.PSVersion.Major")
                            .redirectErrorStream(true).start();
                    if (p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS) && p.exitValue() == 0) {
                        shell = candidate;
                        break;
                    }
                } catch (Exception ignored) {
                }
            }
            if (shell == null) throw new IllegalStateException("PowerShell is not available on this system");
            List<String> args = new ArrayList<>(List.of(shell, "-NoProfile", "-Command", command));
            ProcessBuilder builder = new ProcessBuilder(args);
            if (cwd != null && !cwd.isBlank()) builder.directory(new java.io.File(cwd));
            if (options != null && options.env != null) builder.environment().putAll(options.env);
            builder.redirectErrorStream(true);
            Process process = builder.start();
            boolean[] killed = {false};
            Runnable cancel = () -> {
                if (!killed[0]) { killed[0] = true; process.destroy(); }
            };
            if (options != null && options.signal != null) {
                if (options.signal.isCancelled()) cancel.run();
                else options.signal.onCancel(cancel);
            }
            Thread reader = new Thread(() -> {
                byte[] buffer = new byte[8192];
                try (java.io.InputStream in = process.getInputStream()) {
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        if (options != null && options.onData != null) {
                            byte[] chunk = new byte[read];
                            System.arraycopy(buffer, 0, chunk, 0, read);
                            options.onData.accept(chunk);
                        }
                    }
                } catch (java.io.IOException ignored) {
                }
            }, "pi-pwsh-ops-reader");
            reader.setDaemon(true);
            reader.start();
            long timeout = options != null && options.timeout != null ? options.timeout : 0;
            boolean finished;
            if (timeout > 0) finished = process.waitFor(timeout, java.util.concurrent.TimeUnit.MILLISECONDS);
            else { process.waitFor(); finished = true; }
            BashOperations.ExecOutcome outcome = new BashOperations.ExecOutcome();
            if (!finished) {
                outcome.timedOut = true;
                process.destroyForcibly();
                process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS);
            }
            reader.join(1000);
            outcome.exitCode = finished ? process.exitValue() : 143;
            return outcome;
        };
    }

    public static List<AgentTool> createCodingTools(Path cwd, Map<String, Object> options) {
        return createCodingTools(cwd);
    }

    public static List<AgentTool> createReadOnlyTools(Path cwd, Map<String, Object> options) {
        return createReadOnlyTools(cwd);
    }

    /** Serialize file mutations for one path. */
    public static void withFileMutationQueue(java.nio.file.Path path, Runnable action) {
        FileMutationQueue.run(path, action);
    }

    /** Async mutation queue helper aligned with pi's Promise-returning {@code withFileMutationQueue}. */
    public static <T> java.util.concurrent.CompletableFuture<T> withFileMutationQueue(
            java.nio.file.Path path, java.util.function.Supplier<java.util.concurrent.CompletableFuture<T>> operation) {
        return FileMutationQueue.withFileMutationQueue(path, operation);
    }

    /** Create one built-in tool by name. */
    public static AgentTool createTool(String name, Path cwd) {
        return switch (name) {
            case "read" -> new ReadTool(cwd);
            case "bash" -> new BashTool(cwd);
            case "edit" -> new EditTool(cwd);
            case "write" -> new WriteTool(cwd);
            case "grep" -> new GrepTool(cwd);
            case "find" -> new FindTool(cwd);
            case "ls" -> new LsTool(cwd);
            case "powershell" -> new PowerShellTool(cwd);
            default -> throw new IllegalArgumentException("Unknown built-in tool: " + name);
        };
    }

    // ---- prompt contributions (pi's *ToolSystemPromptContribution) ----

    public static String snippet(String toolName) {
        return switch (toolName) {
            case "read" -> "Read file contents";
            case "write" -> "Create or overwrite files";
            case "edit" -> "Make precise file edits with exact text replacement, including multiple disjoint edits in one call";
            case "bash" -> "Execute bash commands (ls, grep, find, etc.)";
            case "grep" -> "Search file contents for patterns (respects .gitignore)";
            case "find" -> "Find files by glob pattern (respects .gitignore)";
            case "ls" -> "List directory contents";
            case "powershell" -> "Execute PowerShell commands";
            default -> null;
        };
    }

    public static List<String> guidelines(String toolName) {
        return switch (toolName) {
            case "read" -> List.of("Use read to examine files instead of cat or sed.");
            case "write" -> List.of("Use write only for new files or complete rewrites.");
            case "edit" -> List.of(
                    "Use edit for targeted changes. Batch changes to one file in a single call.",
                    "Each edits[].oldText must exactly and uniquely match the original file. Keep matches short and non-overlapping; merge nearby changes without including large unchanged regions.");
            case "bash" -> List.of();
            default -> List.of();
        };
    }

    private static ToolDefinition readDefinition() {
        ReadTool prototype = new ReadTool(Path.of("."));
        return new ToolDefinition("read", prototype.description(), prototype.parameters(),
                snippet("read"), guidelines("read"), (cwd, options) -> new ReadTool(cwd));
    }

    private static ToolDefinition bashDefinition() {
        BashTool prototype = new BashTool(Path.of("."));
        return new ToolDefinition("bash", prototype.description(), prototype.parameters(),
                snippet("bash"), guidelines("bash"), (cwd, options) -> new BashTool(cwd));
    }

    private static ToolDefinition editDefinition() {
        EditTool prototype = new EditTool(Path.of("."));
        return new ToolDefinition("edit", prototype.description(), prototype.parameters(),
                snippet("edit"), guidelines("edit"), (cwd, options) -> new EditTool(cwd));
    }

    private static ToolDefinition writeDefinition() {
        WriteTool prototype = new WriteTool(Path.of("."));
        return new ToolDefinition("write", prototype.description(), prototype.parameters(),
                snippet("write"), guidelines("write"), (cwd, options) -> new WriteTool(cwd));
    }

    private static ToolDefinition grepDefinition() {
        GrepTool prototype = new GrepTool(Path.of("."));
        return new ToolDefinition("grep", prototype.description(), prototype.parameters(),
                snippet("grep"), guidelines("grep"), (cwd, options) -> new GrepTool(cwd));
    }

    private static ToolDefinition findDefinition() {
        FindTool prototype = new FindTool(Path.of("."));
        return new ToolDefinition("find", prototype.description(), prototype.parameters(),
                snippet("find"), guidelines("find"), (cwd, options) -> new FindTool(cwd));
    }

    private static ToolDefinition powerShellDefinition() {
        PowerShellTool prototype = new PowerShellTool(Path.of("."));
        return new ToolDefinition("powershell", prototype.description(), prototype.parameters(),
                snippet("powershell"), guidelines("powershell"), (cwd, options) -> new PowerShellTool(cwd));
    }

    private static ToolDefinition lsDefinition() {
        LsTool prototype = new LsTool(Path.of("."));
        return new ToolDefinition("ls", prototype.description(), prototype.parameters(),
                snippet("ls"), guidelines("ls"), (cwd, options) -> new LsTool(cwd));
    }
}