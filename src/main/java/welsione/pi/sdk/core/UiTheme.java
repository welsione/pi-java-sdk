package welsione.pi.sdk.core;

import com.fasterxml.jackson.databind.JsonNode;
import welsione.pi.sdk.util.Json;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Lightweight ANSI theme registry compatible with pi's TUI theme exports (pure styling, no renderer). */
public final class UiTheme {
    public static final class Theme {
        public final String name;
        public final String path;
        public final boolean light;
        private final Map<String, String> fg = new LinkedHashMap<>();
        private final Map<String, String> bg = new LinkedHashMap<>();

        public Theme(String name, String path, boolean light) {
            this.name = name == null ? "dark" : name;
            this.path = path;
            this.light = light;
            initDefaultColors(light);
        }

        private void initDefaultColors(boolean light) {
            // Basic 256-color approximations of pi's built-in dark/light tokens.
            fg.put("text", light ? "\u001B[38;5;235m" : "\u001B[38;5;252m");
            fg.put("muted", light ? "\u001B[38;5;244m" : "\u001B[38;5;245m");
            fg.put("dim", light ? "\u001B[38;5;250m" : "\u001B[38;5;240m");
            fg.put("accent", "\u001B[38;5;39m");
            fg.put("success", "\u001B[38;5;34m");
            fg.put("error", "\u001B[38;5;160m");
            fg.put("warning", "\u001B[38;5;214m");
            fg.put("toolDiffAdded", "\u001B[32m");
            fg.put("toolDiffRemoved", "\u001B[31m");
            fg.put("toolDiffContext", "\u001B[36m");
            fg.put("mdCodeBlock", "\u001B[38;5;180m");
            fg.put("thinking", "\u001B[38;5;141m");
            fg.put("border", "\u001B[38;5;240m");
            bg.put("default", "");
            bg.put("accent", "\u001B[48;5;24m");
            bg.put("error", "\u001B[48;5;52m");
            bg.put("success", "\u001B[48;5;22m");
            bg.put("warning", "\u001B[48;5;58m");
        }

        public String fg(String token, String text) {
            if (token == null || text == null) return text == null ? "" : text;
            String code = fg.getOrDefault(token, fg.getOrDefault("text", ""));
            return code + text + "\u001B[39m";
        }

        public String bg(String token, String text) {
            if (token == null || text == null) return text == null ? "" : text;
            String code = bg.getOrDefault(token, "");
            return code.isEmpty() ? text : code + text + "\u001B[49m";
        }

        public String style(String text, String token) {
            return fg(token, text);
        }

        public String bold(String text) { return "\u001B[1m" + text + "\u001B[22m"; }
        public String italic(String text) { return "\u001B[3m" + text + "\u001B[23m"; }
        public String underline(String text) { return "\u001B[4m" + text + "\u001B[24m"; }
        public String inverse(String text) { return "\u001B[7m" + text + "\u001B[27m"; }
        public String strikethrough(String text) { return "\u001B[9m" + text + "\u001B[29m"; }
        public String getFgAnsi(String token) { return fg.getOrDefault(token, ""); }
        public String getBgAnsi(String token) { return bg.getOrDefault(token, ""); }
        public String getColorMode() { return "truecolor"; }
        public String appearance() { return light ? "light" : "dark"; }
        public java.util.function.UnaryOperator<String> getThinkingBorderColor(String level) {
            return "\u001B[38;5;141m"::concat;
        }
        public java.util.function.UnaryOperator<String> getBashModeBorderColor() {
            return "\u001B[38;5;214m"::concat;
        }
    }

    public record ThemeInfo(String name, String path) {
    }
    public record ThemeResult(boolean success, String error) {
    }

    private static Theme current = new Theme("dark", null, false);
    private static final Map<String, Theme> REGISTERED = new LinkedHashMap<>();
    private static final List<Runnable> LISTENERS = new ArrayList<>();

    static {
        REGISTERED.put("dark", new Theme("dark", null, false));
        REGISTERED.put("light", new Theme("light", null, true));
    }

    private UiTheme() {
    }

    public static void initTheme(String themeName) {
        initTheme(themeName, false);
    }

    public static void initTheme(String themeName, boolean enableWatcher) {
        if (themeName != null && REGISTERED.containsKey(themeName)) {
            current = REGISTERED.get(themeName);
            return;
        }
        current = themeName == null || themeName.isBlank()
                ? REGISTERED.get("dark") : new Theme(themeName, null, false);
    }

    public static ThemeResult setTheme(String name) {
        return setTheme(name, false);
    }

    public static ThemeResult setTheme(String name, boolean enableWatcher) {
        if (name == null || !REGISTERED.containsKey(name)) {
            return new ThemeResult(false, "Theme not found: " + name);
        }
        current = REGISTERED.get(name);
        for (Runnable listener : new ArrayList<>(LISTENERS)) listener.run();
        return new ThemeResult(true, null);
    }

    public static void setThemeInstance(Theme instance) {
        if (instance != null) current = instance;
    }

    public static Theme getTheme() {
        return current;
    }

    public static Theme getThemeByName(String name) {
        return name == null ? null : REGISTERED.get(name);
    }

    public static List<String> getAvailableThemes() {
        return new ArrayList<>(REGISTERED.keySet());
    }

    public static List<ThemeInfo> getAvailableThemesWithPaths() {
        List<ThemeInfo> result = new ArrayList<>();
        for (Theme theme : REGISTERED.values()) result.add(new ThemeInfo(theme.name, theme.path));
        return result;
    }

    public static Theme loadThemeFromPath(String themePath) {
        return loadThemeFromPath(themePath, "truecolor");
    }

    public static Theme loadThemeFromPath(String themePath, String mode) {
        try {
            JsonNode json = Json.parse(Files.readString(Path.of(themePath)));
            String name = json.path("name").asText(Path.of(themePath).getFileName().toString());
            boolean light = "light".equalsIgnoreCase(json.path("appearance").asText(
                    json.path("theme").asText("dark")));
            Theme theme = new Theme(name, themePath, light);
            REGISTERED.put(name, theme);
            return theme;
        } catch (Exception e) {
            throw new IllegalArgumentException("Could not load theme " + themePath + ": " + e.getMessage(), e);
        }
    }

    public static void setRegisteredThemes(List<Theme> themes) {
        REGISTERED.clear();
        if (themes != null) for (Theme theme : themes) REGISTERED.put(theme.name, theme);
    }

    public static Runnable onThemeChange(Runnable callback) {
        if (callback != null) LISTENERS.add(callback);
        return () -> LISTENERS.remove(callback);
    }

    public static void stopThemeWatcher() {
    }

    public static Theme getMarkdownTheme() {
        return current;
    }

    public static Theme getSelectListTheme() {
        return current;
    }

    public static Theme getSettingsListTheme() {
        return current;
    }

    public static Theme getEditorTheme() {
        return current;
    }

    public static Map<String, String> getResolvedThemeColors(String themeName) {
        Theme theme = themeName == null ? current : REGISTERED.getOrDefault(themeName, current);
        Map<String, String> colors = new LinkedHashMap<>();
        colors.put("text", theme.getFgAnsi("text").replace("\u001B[38;5;", "").replace("m", ""));
        colors.put("muted", theme.getFgAnsi("muted").replace("\u001B[38;5;", "").replace("m", ""));
        return colors;
    }

    public static boolean isLightTheme(String themeName) {
        Theme theme = themeName == null ? current : REGISTERED.getOrDefault(themeName, current);
        return theme.light;
    }
}
