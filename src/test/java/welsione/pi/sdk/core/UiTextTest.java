package welsione.pi.sdk.core;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class UiTextTest {
    @Test
    void languageHighlightDiffAndVisualTruncate() {
        assertEquals("typescript", UiText.getLanguageFromPath("src/App.tsx"));
        assertEquals("java", UiText.getLanguageFromPath("Foo.JAVA"));
        assertEquals("yaml", UiText.getLanguageFromPath("config.yml"));
        assertNull(UiText.getLanguageFromPath("README"));
        assertNull(UiText.getLanguageFromPath("file.unknown"));
        List<String> highlighted = UiText.highlightCode("public class A {\n  return \"x\"; // comment\n}", "java");
        assertEquals(3, highlighted.size());
        assertTrue(highlighted.get(0).contains("\u001B[35mclass\u001B[0m"));
        assertTrue(highlighted.get(1).contains("\u001B[32m\"x\"\u001B[0m"));
        assertTrue(highlighted.get(1).contains("\u001B[90m// comment\u001B[0m"));
        assertEquals(List.of("plain", "text"), UiText.highlightCode("plain\ntext", null));

        String diff = " 1 context\n-2 removed\n+2 added\n trailing";
        String colored = UiText.renderDiff(diff);
        assertTrue(colored.contains("\u001B[36m 1 context\u001B[0m"));
        assertTrue(colored.contains("\u001B[31m-2 removed\u001B[0m"));
        assertTrue(colored.contains("\u001B[32m+2 added\u001B[0m"));
        assertTrue(colored.contains("\u001B[36m trailing\u001B[0m"));
        String plain = UiText.renderDiff(diff, new UiText.DiffRenderOptions(false));
        assertEquals(" 1 context\n-2 removed\n+2 added\n trailing", plain);

        UiText.VisualTruncateResult wrapped = UiText.truncateToVisualLines("abcdefghij", 2, 4, 0, "start");
        assertEquals(List.of("abcd", "efgh"), wrapped.visualLines());
        assertEquals(1, wrapped.skippedCount());
        UiText.VisualTruncateResult end = UiText.truncateToVisualLines("abcdefghij", 2, 4, 0, "end");
        assertEquals(List.of("efgh", "ij"), end.visualLines());
        assertEquals(1, end.skippedCount());
        UiText.VisualTruncateResult small = UiText.truncateToVisualLines("a\nb", 5, 20);
        assertEquals(0, small.skippedCount());
        assertEquals(List.of("a", "b"), small.visualLines());
        assertEquals("", UiText.truncateToVisualLines("", 2, 10).visualLines().size() == 0 ? "" : "x");

        assertTrue(UiText.keyHint("ctrl+p", "Cycle").contains("Cycle"));
        assertTrue(UiText.rawKeyHint("ctrl+a", "All").contains("ctrl+a"));
        assertTrue(UiText.formatKeyText("ctrl+shift+p", true).contains("Ctrl"));
        UiTheme.initTheme("dark");
        assertEquals("dark", UiTheme.getThemeByName("dark").name);
        assertTrue(UiTheme.getTheme().fg("text", "x").contains("x"));
        assertTrue(UiTheme.getTheme().fg("text", "x").contains("\u001B["));
        assertTrue(UiTheme.getTheme().bold("x").contains("\u001B[1m"));
        assertTrue(UiTheme.setTheme("light").success());
        assertEquals("light", UiTheme.getTheme().appearance());
        assertFalse(UiTheme.setTheme("missing").success());
        assertTrue(UiTheme.getAvailableThemes().contains("dark"));
        assertFalse(UiTheme.getAvailableThemesWithPaths().isEmpty());
        assertSame(UiTheme.getTheme(), UiTheme.getMarkdownTheme());
        assertSame(UiTheme.getTheme(), UiTheme.getSelectListTheme());
        assertSame(UiTheme.getTheme(), UiTheme.getSettingsListTheme());
        int[] changes = {0};
        Runnable off = UiTheme.onThemeChange(() -> changes[0]++);
        assertTrue(UiTheme.setTheme("dark").success());
        off.run();
        assertEquals(1, changes[0]);
        assertFalse(UiTheme.isLightTheme("dark"));
        assertFalse(UiTheme.getResolvedThemeColors("dark").isEmpty());
        UiTheme.initTheme("dark");
    }
}
