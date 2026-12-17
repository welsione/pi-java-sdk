package welsione.pi.sdk.cli;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Parsed CLI arguments, ported from pi's {@code cli/args.ts} ({@code parseArgs} / {@code Args}). */
public final class Args {
    public static final List<String> VALID_THINKING_LEVELS = List.of(
            "off", "minimal", "low", "medium", "high", "xhigh", "max");
    private static final List<String> RESUME_FLAGS = List.of(
            "--tools", "-t", "--exclude-tools", "-xt", "--no-tools", "-nt", "--no-builtin-tools", "-nbt",
            "--extension", "-e", "--no-extensions", "-ne", "--no-mcp", "--skill", "--no-skills", "-ns",
            "--prompt-template", "--no-prompt-templates", "-np", "--theme", "--no-themes", "--no-context-files",
            "-nc", "--system-prompt", "--append-system-prompt", "--approve", "-a", "--no-approve", "-na", "--models");

    public String provider;
    public String model;
    public String apiKey;
    public String systemPrompt;
    public List<String> appendSystemPrompt;
    public String thinking;
    public Boolean continueSession;
    public Boolean resume;
    public Boolean help;
    public Boolean version;
    public String mode;
    public String name;
    public Boolean noSession;
    public String session;
    public String sessionId;
    public String fork;
    public String sessionDir;
    public List<String> models;
    public List<String> tools;
    public List<String> excludeTools;
    public Boolean noTools;
    public Boolean noBuiltinTools;
    public Boolean print;
    public String export;
    public List<String> extensions;
    public Boolean noExtensions;
    public Boolean noMcp;
    public List<String> skills;
    public Boolean noSkills;
    public List<String> promptTemplates;
    public Boolean noPromptTemplates;
    public List<String> themes;
    public String useTheme;
    public Boolean noThemes;
    public Boolean noContextFiles;
    /** {@code null}, a search string, or {@code Boolean.TRUE}. */
    public Object listModels;
    public Boolean offline;
    public String tuiMode;
    public Boolean verbose;
    public Boolean projectTrustOverride;
    public List<String> messages = new ArrayList<>();
    public List<String> fileArgs = new ArrayList<>();
    public Map<String, Object> unknownFlags = new LinkedHashMap<>();
    public List<String> resumeFlags = new ArrayList<>();
    public List<Diagnostic> diagnostics = new ArrayList<>();

    public record Diagnostic(String type, String message) {
    }

    public static boolean isValidThinkingLevel(String level) {
        return VALID_THINKING_LEVELS.contains(level);
    }

    public static String normalizeSessionName(String value) {
        if (value == null) return null;
        String name = value.trim();
        return name.isEmpty() ? null : name;
    }

    /** Validate a tools/comma-list: {{@code +name}/{{@code -name}} modifiers cannot mix with names/patterns. */
    public static String getToolListError(List<String> entries) {
        List<String> modifiers = entries.stream().filter(e -> e != null && (e.startsWith("+") || e.startsWith("-"))).toList();
        if (modifiers.isEmpty()) return null;
        if (modifiers.size() < entries.size()) return "tool names cannot be mixed with +name or -name entries";
        for (String entry : modifiers) {
            if (entry.contains("*")) return "+name and -name entries take exact tool names, not patterns: " + entry;
        }
        return null;
    }

    /** Apply {@code +name}/{@code -name} modifiers to a base tool-name list. */
    public static List<String> applyToolModifiers(List<String> base, List<String> entries) {
        List<String> tools = new ArrayList<>(base);
        if (entries == null) return tools;
        for (String entry : entries) {
            if (entry == null || (!entry.startsWith("+") && !entry.startsWith("-"))) continue;
            String name = entry.substring(1);
            int index = tools.indexOf(name);
            if (entry.startsWith("+") && index == -1 && !name.isEmpty()) tools.add(name);
            else if (entry.startsWith("-") && index != -1) tools.remove(index);
        }
        return tools;
    }

    public static Args parseArgs(String... args) {
        return parseArgs(Arrays.asList(args));
    }

    public static Args parseArgs(List<String> args) {
        Args result = new Args();
        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            int flagStart = i;
            if (arg.equals("--")) {
                for (String positional : args.subList(i + 1, args.size())) {
                    if (positional.startsWith("@")) result.fileArgs.add(positional.substring(1));
                    else result.messages.add(positional);
                }
                break;
            } else if (arg.equals("--help") || arg.equals("-h")) {
                result.help = true;
            } else if (arg.equals("--version") || arg.equals("-v")) {
                result.version = true;
            } else if (arg.equals("--mode")) {
                String mode = i + 1 < args.size() ? args.get(i + 1) : null;
                if (mode == null || mode.startsWith("-")) {
                    result.diagnostics.add(new Diagnostic("error", "--mode requires text, json, or rpc"));
                    continue;
                }
                i++;
                if (!mode.equals("text") && !mode.equals("json") && !mode.equals("rpc")) {
                    result.diagnostics.add(new Diagnostic("error",
                            "Invalid mode \"" + mode + "\". Valid values: text, json, rpc"));
                    continue;
                }
                result.mode = mode;
            } else if (arg.equals("--continue") || arg.equals("-c")) {
                result.continueSession = true;
            } else if (arg.equals("--resume") || arg.equals("-r")) {
                result.resume = true;
            } else if (arg.equals("--provider") && i + 1 < args.size()) {
                result.provider = args.get(++i);
            } else if (arg.equals("--model") && i + 1 < args.size()) {
                result.model = args.get(++i);
            } else if (arg.equals("--api-key") && i + 1 < args.size()) {
                result.apiKey = args.get(++i);
            } else if (arg.equals("--system-prompt") && i + 1 < args.size()) {
                result.systemPrompt = args.get(++i);
            } else if (arg.equals("--append-system-prompt") && i + 1 < args.size()) {
                if (result.appendSystemPrompt == null) result.appendSystemPrompt = new ArrayList<>();
                result.appendSystemPrompt.add(args.get(++i));
            } else if (arg.equals("--name") || arg.equals("-n")) {
                if (i + 1 < args.size()) result.name = args.get(++i);
                else result.diagnostics.add(new Diagnostic("error", "--name requires a value"));
            } else if (arg.equals("--no-session")) {
                result.noSession = true;
            } else if (arg.equals("--session") && i + 1 < args.size()) {
                result.session = args.get(++i);
            } else if (arg.equals("--session-id") && i + 1 < args.size()) {
                result.sessionId = args.get(++i);
            } else if (arg.equals("--fork") && i + 1 < args.size()) {
                result.fork = args.get(++i);
            } else if (arg.equals("--session-dir") && i + 1 < args.size()) {
                result.sessionDir = args.get(++i);
            } else if (arg.equals("--models") && i + 1 < args.size()) {
                result.models = splitComma(args.get(++i));
            } else if (arg.equals("--no-tools") || arg.equals("-nt")) {
                result.noTools = true;
            } else if (arg.equals("--no-builtin-tools") || arg.equals("-nbt")) {
                result.noBuiltinTools = true;
            } else if ((arg.equals("--tools") || arg.equals("-t")) && i + 1 < args.size()) {
                List<String> tools = splitComma(args.get(++i));
                String error = getToolListError(tools);
                if (error != null) result.diagnostics.add(new Diagnostic("error", arg + ": " + error));
                else result.tools = tools;
            } else if ((arg.equals("--exclude-tools") || arg.equals("-xt")) && i + 1 < args.size()) {
                result.excludeTools = splitComma(args.get(++i));
            } else if (arg.equals("--thinking") && i + 1 < args.size()) {
                String level = args.get(++i);
                if (isValidThinkingLevel(level)) result.thinking = level;
                else result.diagnostics.add(new Diagnostic("warning",
                        "Invalid thinking level \"" + level + "\". Valid values: " + String.join(", ", VALID_THINKING_LEVELS)));
            } else if (arg.equals("--print") || arg.equals("-p")) {
                result.print = true;
                String next = i + 1 < args.size() ? args.get(i + 1) : null;
                if (next != null && !next.startsWith("@") && (!next.startsWith("-") || next.startsWith("---"))) {
                    result.messages.add(next);
                    i++;
                }
            } else if (arg.equals("--export") && i + 1 < args.size()) {
                result.export = args.get(++i);
            } else if ((arg.equals("--extension") || arg.equals("-e")) && i + 1 < args.size()) {
                if (result.extensions == null) result.extensions = new ArrayList<>();
                result.extensions.add(args.get(++i));
            } else if (arg.equals("--no-extensions") || arg.equals("-ne")) {
                result.noExtensions = true;
            } else if (arg.equals("--no-mcp")) {
                result.noMcp = true;
            } else if (arg.equals("--skill") && i + 1 < args.size()) {
                if (result.skills == null) result.skills = new ArrayList<>();
                result.skills.add(args.get(++i));
            } else if (arg.equals("--prompt-template") && i + 1 < args.size()) {
                if (result.promptTemplates == null) result.promptTemplates = new ArrayList<>();
                result.promptTemplates.add(args.get(++i));
            } else if (arg.equals("--theme") && i + 1 < args.size()) {
                if (result.themes == null) result.themes = new ArrayList<>();
                result.themes.add(args.get(++i));
            } else if (arg.equals("--use-theme")) {
                String themeName = i + 1 < args.size() ? args.get(i + 1) : null;
                if (themeName == null || themeName.startsWith("-")) {
                    result.diagnostics.add(new Diagnostic("error", "--use-theme requires a theme name"));
                } else {
                    result.useTheme = themeName;
                    i++;
                }
            } else if (arg.equals("--no-skills") || arg.equals("-ns")) {
                result.noSkills = true;
            } else if (arg.equals("--no-prompt-templates") || arg.equals("-np")) {
                result.noPromptTemplates = true;
            } else if (arg.equals("--no-themes")) {
                result.noThemes = true;
            } else if (arg.equals("--no-context-files") || arg.equals("-nc")) {
                result.noContextFiles = true;
            } else if (arg.equals("--list-models")) {
                String next = i + 1 < args.size() ? args.get(i + 1) : null;
                if (next != null && !next.startsWith("-") && !next.startsWith("@")) {
                    result.listModels = next;
                    i++;
                } else {
                    result.listModels = Boolean.TRUE;
                }
            } else if (arg.equals("--tui-mode")) {
                String mode = i + 1 < args.size() ? args.get(i + 1) : null;
                if ("regular".equals(mode) || "fullscreen".equals(mode)) {
                    result.tuiMode = mode;
                    i++;
                } else if (mode == null || mode.startsWith("-")) {
                    result.diagnostics.add(new Diagnostic("error", "--tui-mode requires regular or fullscreen"));
                } else {
                    i++;
                    result.diagnostics.add(new Diagnostic("error",
                            "Invalid TUI mode \"" + mode + "\". Valid values: regular, fullscreen"));
                }
            } else if (arg.equals("--verbose")) {
                result.verbose = true;
            } else if (arg.equals("--approve") || arg.equals("-a")) {
                result.projectTrustOverride = true;
            } else if (arg.equals("--no-approve") || arg.equals("-na")) {
                result.projectTrustOverride = false;
            } else if (arg.equals("--offline")) {
                result.offline = true;
            } else if (arg.startsWith("@")) {
                result.fileArgs.add(arg.substring(1));
            } else if (arg.startsWith("--")) {
                int eqIndex = arg.indexOf('=');
                if (eqIndex != -1) {
                    result.unknownFlags.put(arg.substring(2, eqIndex), arg.substring(eqIndex + 1));
                } else {
                    String flagName = arg.substring(2);
                    String next = i + 1 < args.size() ? args.get(i + 1) : null;
                    if (next != null && !next.startsWith("-") && !next.startsWith("@")) {
                        result.unknownFlags.put(flagName, next);
                        i++;
                    } else {
                        result.unknownFlags.put(flagName, Boolean.TRUE);
                    }
                }
            } else if (arg.startsWith("-")) {
                result.diagnostics.add(new Diagnostic("error", "Unknown option: " + arg));
            } else {
                result.messages.add(arg);
            }
            if (RESUME_FLAGS.contains(arg)) {
                result.resumeFlags.addAll(args.subList(flagStart, Math.min(i + 1, args.size())));
            }
        }
        return result;
    }

    private static List<String> splitComma(String value) {
        List<String> result = new ArrayList<>();
        if (value == null) return result;
        for (String part : value.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) result.add(trimmed);
        }
        return result;
    }
}
