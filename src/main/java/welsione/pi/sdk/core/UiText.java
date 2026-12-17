package welsione.pi.sdk.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure text/UI helper utilities exported by pi's root (no terminal dependency). */
public final class UiText {
    private static final Map<String, String> EXT_LANG = new LinkedHashMap<>();
    static {
        for (String e : List.of("ts", "tsx")) EXT_LANG.put(e, "typescript");
        for (String e : List.of("js", "jsx", "mjs", "cjs")) EXT_LANG.put(e, "javascript");
        EXT_LANG.put("py", "python");
        EXT_LANG.put("rb", "ruby");
        EXT_LANG.put("rs", "rust");
        EXT_LANG.put("go", "go");
        EXT_LANG.put("java", "java");
        EXT_LANG.put("kt", "kotlin");
        EXT_LANG.put("swift", "swift");
        EXT_LANG.put("dart", "dart");
        for (String e : List.of("groovy", "gradle")) EXT_LANG.put(e, "groovy");
        EXT_LANG.put("nix", "nix");
        for (String e : List.of("c", "h")) EXT_LANG.put(e, "c");
        for (String e : List.of("cpp", "cc", "cxx", "hpp")) EXT_LANG.put(e, "cpp");
        EXT_LANG.put("cs", "csharp");
        EXT_LANG.put("php", "php");
        for (String e : List.of("sh", "bash", "zsh")) EXT_LANG.put(e, "bash");
        EXT_LANG.put("fish", "fish");
        EXT_LANG.put("ps1", "powershell");
        EXT_LANG.put("sql", "sql");
        for (String e : List.of("html", "htm")) EXT_LANG.put(e, "html");
        EXT_LANG.put("css", "css");
        EXT_LANG.put("scss", "scss");
        EXT_LANG.put("sass", "sass");
        EXT_LANG.put("less", "less");
        EXT_LANG.put("json", "json");
        for (String e : List.of("yaml", "yml")) EXT_LANG.put(e, "yaml");
        EXT_LANG.put("toml", "toml");
        EXT_LANG.put("xml", "xml");
        for (String e : List.of("md", "markdown")) EXT_LANG.put(e, "markdown");
        EXT_LANG.put("dockerfile", "dockerfile");
        EXT_LANG.put("makefile", "makefile");
        EXT_LANG.put("cmake", "cmake");
        EXT_LANG.put("lua", "lua");
        EXT_LANG.put("perl", "perl");
        EXT_LANG.put("r", "r");
        EXT_LANG.put("scala", "scala");
        EXT_LANG.put("clj", "clojure");
        for (String e : List.of("ex", "exs")) EXT_LANG.put(e, "elixir");
        EXT_LANG.put("erl", "erlang");
        EXT_LANG.put("hs", "haskell");
        EXT_LANG.put("ml", "ocaml");
        EXT_LANG.put("vim", "vim");
        EXT_LANG.put("graphql", "graphql");
        EXT_LANG.put("proto", "protobuf");
        for (String e : List.of("tf", "hcl")) EXT_LANG.put(e, "hcl");
    }

    private UiText() {
    }

    public static String getLanguageFromPath(String filePath) {
        if (filePath == null) return null;
        int dot = filePath.lastIndexOf('.');
        if (dot < 0 || dot == filePath.length() - 1) return null;
        return EXT_LANG.get(filePath.substring(dot + 1).toLowerCase(Locale.ROOT));
    }

    private static final Pattern KEYWORDS = Pattern.compile(
            "\\b(class|interface|enum|record|public|private|protected|static|final|void|return|if|else|for|while|switch|case|new|import|package|extends|implements|try|catch|throw|throws|const|let|var|function|async|await|def|fn|func|struct|impl|type|true|false|null)\\b");
    private static final Pattern STRING = Pattern.compile("\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'");
    private static final Pattern COMMENT = Pattern.compile("//.*$|#.*$");

    /** Lightweight syntax coloring compatible with pi's {@code highlightCode} line-array shape. */
    public static List<String> highlightCode(String code, String lang) {
        String[] lines = (code == null ? "" : code).split("\n", -1);
        List<String> result = new ArrayList<>();
        boolean hasLang = lang != null && !lang.isBlank();
        for (String line : lines) {
            if (!hasLang) {
                result.add(line);
                continue;
            }
            String colored = highlightLine(line);
            result.add(colored);
        }
        return result;
    }

    private static String highlightLine(String line) {
        String result = line;
        Matcher comment = COMMENT.matcher(result);
        int commentStart = -1;
        if (comment.find() && result.indexOf("\"") != 0 && result.indexOf("'") != 0) commentStart = comment.start();
        String body = commentStart >= 0 ? result.substring(0, commentStart) : result;
        String commentPart = commentStart >= 0 ? result.substring(commentStart) : "";
        StringBuilder sb = new StringBuilder();
        int index = 0;
        Matcher strings = STRING.matcher(body);
        while (strings.find()) {
            String before = body.substring(index, strings.start());
            sb.append(highlightKeywords(before));
            sb.append("\u001B[32m").append(strings.group()).append("\u001B[0m");
            index = strings.end();
        }
        sb.append(highlightKeywords(body.substring(index)));
        if (!commentPart.isEmpty()) sb.append("\u001B[90m").append(commentPart).append("\u001B[0m");
        return sb.toString();
    }

    private static String highlightKeywords(String text) {
        Matcher matcher = KEYWORDS.matcher(text);
        StringBuilder sb = new StringBuilder();
        int index = 0;
        while (matcher.find()) {
            sb.append(text, index, matcher.start());
            sb.append("\u001B[35m").append(matcher.group()).append("\u001B[0m");
            index = matcher.end();
        }
        sb.append(text.substring(index));
        return sb.toString();
    }

    public record DiffRenderOptions(boolean color) {
    }

    private static final Pattern DIFF_LINE = Pattern.compile("^([ +-])(\\d+)\\s?(.*)$");

    public static String renderDiff(String diffText) {
        return renderDiff(diffText, new DiffRenderOptions(true));
    }

    public static String renderDiff(String diffText, DiffRenderOptions options) {
        if (diffText == null) return "";
        boolean color = options == null || options.color();
        String[] lines = diffText.split("\n", -1);
        List<String> result = new ArrayList<>();
        for (String line : lines) {
            Matcher matcher = DIFF_LINE.matcher(line);
            if (!matcher.matches()) {
                result.add(diffColor(color, "\u001B[36m", line));
                continue;
            }
            String prefix = matcher.group(1);
            String number = matcher.group(2);
            String content = matcher.group(3).replace("\t", "   ");
            if ("-".equals(prefix)) {
                result.add(diffColor(color, "\u001B[31m", "-" + number + " " + content));
            } else if ("+".equals(prefix)) {
                result.add(diffColor(color, "\u001B[32m", "+" + number + " " + content));
            } else {
                result.add(diffColor(color, "\u001B[36m", " " + number + " " + content));
            }
        }
        return String.join("\n", result);
    }

    private static String diffColor(boolean color, String code, String text) {
        return color ? code + text + "\u001B[0m" : text;
    }

    public record VisualTruncateResult(List<String> visualLines, int skippedCount) {
    }

    public static VisualTruncateResult truncateToVisualLines(String text, int maxVisualLines, int width,
                                                              int paddingX, String keep) {
        if (text == null || text.isEmpty()) return new VisualTruncateResult(List.of(), 0);
        int usable = Math.max(1, width - paddingX * 2);
        List<String> lines = new ArrayList<>();
        for (String rawLine : stripAnsi(text).split("\n", -1)) {
            if (rawLine.isEmpty()) {
                lines.add("");
                continue;
            }
            StringBuilder current = new StringBuilder();
            for (int i = 0; i < rawLine.length(); ) {
                int cp = rawLine.codePointAt(i);
                int cpWidth = codePointWidth(cp);
                if (current.length() > 0 && visibleLength(current.toString()) + cpWidth > usable) {
                    lines.add(current.toString());
                    current.setLength(0);
                }
                current.appendCodePoint(cp);
                i += Character.charCount(cp);
            }
            lines.add(current.toString());
        }
        if (lines.size() <= maxVisualLines) {
            return new VisualTruncateResult(List.copyOf(lines), 0);
        }
        int skipped = lines.size() - maxVisualLines;
        List<String> kept = "start".equals(keep)
                ? new ArrayList<>(lines.subList(0, maxVisualLines))
                : new ArrayList<>(lines.subList(lines.size() - maxVisualLines, lines.size()));
        return new VisualTruncateResult(List.copyOf(kept), skipped);
    }

    public static VisualTruncateResult truncateToVisualLines(String text, int maxVisualLines, int width) {
        return truncateToVisualLines(text, maxVisualLines, width, 0, "end");
    }

    private static int codePointWidth(int cp) {
        if (cp == 0) return 0;
        if (Character.isISOControl(cp)) return 0;
        if (cp >= 0x300 && cp <= 0x36F) return 0;
        if ((cp >= 0x1100 && cp <= 0x115F) || (cp >= 0x2E80 && cp <= 0xA4CF)
                || (cp >= 0xAC00 && cp <= 0xD7A3) || (cp >= 0xF900 && cp <= 0xFAFF)
                || (cp >= 0xFE30 && cp <= 0xFE6F) || (cp >= 0xFF00 && cp <= 0xFF60)
                || (cp >= 0x1F300 && cp <= 0x1FAFF)) return 2;
        return 1;
    }

    private static int visibleLength(String text) {
        int total = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            total += codePointWidth(cp);
            i += Character.charCount(cp);
        }
        return total;
    }

    private static String stripAnsi(String text) {
        return text.replaceAll("\\x1B\\[[0-9;?]*[ -/]*[@-~]", "");
    }

    public static String formatKeyText(String key) {
        return formatKeyText(key, false);
    }

    public static String formatKeyText(String key, boolean capitalize) {
        if (key == null) return "";
        boolean mac = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < key.length(); i++) {
            String rest = key.substring(i);
            int slash = rest.indexOf('/');
            int plus = rest.indexOf('+');
            int end;
            if (slash < 0 && plus < 0) end = key.length();
            else if (slash < 0) end = i + plus;
            else if (plus < 0) end = i + slash;
            else end = i + Math.min(slash, plus);
            String part = key.substring(i, end);
            if (mac && part.equalsIgnoreCase("alt")) part = "option";
            if (capitalize && !part.isEmpty()) part = Character.toUpperCase(part.charAt(0)) + part.substring(1);
            out.append(part);
            i = end - 1;
            if (i + 1 < key.length()) out.append(key.charAt(end));
            if (end < key.length()) i = end;
        }
        return out.toString();
    }

    public static String keyText(String keybinding) {
        return keybinding == null ? "" : keybinding;
    }

    public static String keyHint(String keybinding, String description) {
        return "\u001B[2m" + keyText(keybinding) + "\u001B[0m\u001B[90m " + description + "\u001B[0m";
    }

    public static String rawKeyHint(String key, String description) {
        return "\u001B[2m" + formatKeyText(key) + "\u001B[0m\u001B[90m " + description + "\u001B[0m";
    }
}
