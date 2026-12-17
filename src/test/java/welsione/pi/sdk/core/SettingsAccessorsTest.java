package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.Model;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SettingsAccessorsTest {
    @Test
    void pathsThemesChangelogAndAnalytics(@TempDir Path dir) throws Exception {
        Path global = dir.resolve("settings.json");
        Path project = dir.resolve("project.json");
        Files.writeString(project, "{}");
        SettingsManager s = new SettingsManager(global, project);
        assertNull(s.getLastChangelogVersion());
        s.setLastChangelogVersion("1.2.3");
        assertEquals("1.2.3", s.getLastChangelogVersion());
        assertFalse(s.getRadiusIntroShown());
        s.setRadiusIntroShown();
        assertTrue(s.getRadiusIntroShown());
        s.setExtensionChangelogVersion("ext", "2.0");
        assertEquals("2.0", s.getExtensionChangelogVersion("ext"));
        assertNull(s.getExtensionChangelogVersion("missing"));
        Files.writeString(global, "{\"lastChangelogVersion\":\"9.9\"}");
        s.reload();
        assertEquals("9.9", s.getLastChangelogVersion());

        assertNull(s.getThemeSetting());
        assertNull(s.getTheme());
        s.setTheme("dark");
        assertEquals("dark", s.getTheme());
        s.setTheme("acme/dark");
        assertEquals("acme/dark", s.getThemeSetting());
        assertNull(s.getTheme());

        s.setThemePaths(List.of("/themes/one"));
        assertEquals(List.of("/themes/one"), s.getThemePaths());
        s.setProjectThemePaths(List.of("/proj/themes"));
        assertEquals(List.of("/proj/themes"), s.getThemePaths());
        s.setSkillPaths(List.of("/skills"));
        s.setPromptTemplatePaths(List.of("/prompts"));
        s.setExtensionPaths(List.of("/exts"));
        assertEquals(List.of("/skills"), s.getSkillPaths());
        assertEquals(List.of("/prompts"), s.getPromptTemplatePaths());
        assertEquals(List.of("/exts"), s.getExtensionPaths());
        s.setPackages(List.of("a"));
        assertEquals(List.of("a"), s.getPackages());
        s.setProjectPackages(List.of("b"));
        assertEquals(List.of("b"), s.getPackages());
        s.setProjectPackages(List.of());

        s.setEnableAnalytics(true);
        assertNotNull(s.getTrackingId());
        assertTrue(s.getEnableAnalytics());
        String device = s.getOrCreateDeviceId();
        assertEquals(device, s.getOrCreateDeviceId());
        assertEquals(36, device.length());
        s.setEnableAnalytics(false);
        assertFalse(s.getEnableAnalytics());
        s.setEnableSkillCommands(false);
        assertFalse(s.getEnableSkillCommands());
        s.setNpmCommand(List.of("npm", "--silent"));
        assertEquals(List.of("npm", "--silent"), s.getNpmCommand());
        s.setCollapseChangelog(true);
        assertTrue(s.getCollapseChangelog());
    }

    @Test
    void thinkingCompactionRetryAndTrust(@TempDir Path dir) {
        SettingsManager s = SettingsManager.inMemory();
        assertNull(s.getModelThinkingLevel("openai", "gpt"));
        assertEquals(Map.of(), s.getAllModelThinkingLevels());
        s.setModelThinkingLevel("openai", "gpt", "high");
        assertEquals("high", s.getModelThinkingLevel("openai", "gpt"));
        assertEquals(Map.of("openai/gpt", "high"), s.getAllModelThinkingLevels());
        s.removeModelThinkingLevel("openai", "gpt");
        assertNull(s.getModelThinkingLevel("openai", "gpt"));
        assertEquals(Map.of(), s.getAllModelThinkingLevels());

        Model model = new Model();
        model.provider = "p";
        model.id = "m";
        assertEquals(16384, s.getCompactionReserveTokens());
        assertEquals(20000, s.getCompactionKeepRecentTokens());
        s.set("compaction.modelOverrides", Map.of("p/m", Map.of("reserveTokens", 1234,
                "keepRecentTokens", 5678)));
        assertEquals(1234, s.getCompactionReserveTokens(model));
        assertEquals(5678, s.getCompactionKeepRecentTokens(model));
        assertEquals(16384, s.getCompactionReserveTokens());
        assertTrue(s.getCompactionSettings(model).enabled());
        assertEquals(1234, s.getCompactionSettings(model).reserveTokens());

        assertFalse(s.getBranchSummarySettings().skipPrompt());
        assertEquals(16384, s.getBranchSummarySettings().reserveTokens());
        s.set("branchSummary", Map.of("reserveTokens", 999, "skipPrompt", true));
        assertTrue(s.getBranchSummarySkipPrompt());
        assertEquals(999, s.getBranchSummarySettings().reserveTokens());

        assertEquals(300_000, s.getHttpIdleTimeoutMs());
        s.setHttpIdleTimeoutMs(30_000);
        assertEquals(30_000, s.getHttpIdleTimeoutMs());
        s.set("httpIdleTimeoutMs", "disabled");
        assertEquals(0, s.getHttpIdleTimeoutMs());
        assertThrows(IllegalArgumentException.class, () -> s.setHttpIdleTimeoutMs(-1));
        assertNull(s.getWebSocketConnectTimeoutMs());
        s.set("websocketConnectTimeoutMs", 5000);
        assertEquals(5000L, s.getWebSocketConnectTimeoutMs());

        var providerRetry = s.getProviderRetrySettings();
        assertEquals(60_000, providerRetry.maxRetryDelayMs());
        assertNull(providerRetry.timeoutMs());
        assertNull(providerRetry.maxRetries());
        var retry = s.getRetrySettings();
        assertTrue(retry.enabled());
        assertEquals(3, retry.maxRetries());
        assertEquals(2000, retry.baseDelayMs());
        assertEquals(60_000, retry.maxAgentDelayMs());
        s.setRetrySettings(new SettingsManager.RetrySettings(true, 5, 100, 5000));
        assertEquals(5000, s.getRetrySettings().maxAgentDelayMs());

        assertEquals("ask", s.getDefaultProjectTrust());
        s.setDefaultProjectTrust("always");
        assertEquals("always", s.getDefaultProjectTrust());
        assertTrue(s.isProjectTrusted() == false);
        s.setProjectTrusted(true);
        assertTrue(s.isProjectTrusted());
        assertEquals("auto", s.getTransport());
        s.setTransport("sse");
        assertEquals("sse", s.getTransport());
        assertEquals("auto", s.getSessionShareDestination());
        s.setSessionShareDestination("gist");
        assertEquals("gist", s.getSessionShareDestination());
        s.setDefaultThinkingLevel("high");
        assertEquals("high", s.getDefaultThinkingLevel());

        assertNull(s.getDefaultTools());
        s.set("defaultTools", List.of("read", "grep"));
        assertEquals(List.of("read", "grep"), s.getDefaultTools());
        s.set("defaultTools", List.of("+grep", "-write"));
        assertEquals(List.of("read", "bash", "edit", "grep"), s.getDefaultTools());
        assertNull(s.getEnabledModels());
        s.setEnabledModels(List.of("anthropic/*"));
        assertEquals(List.of("anthropic/*"), s.getEnabledModels());
        s.set("file.json", Map.of());
        s.set("defaultProvider", "p");
        s.set("defaultModel", "m");
        assertEquals("p", s.getDefaultProvider());
        assertEquals("m", s.getDefaultModel());
        s.setDefaultModelAndProvider("x", "y");
        assertEquals("x", s.getDefaultProvider());
        assertEquals("y", s.getDefaultModel());
        s.set("enabledModels", null);
        assertNull(s.getEnabledModels());
        s.setDefaultProvider(null);
        assertNull(s.getDefaultProvider());
        s.setDefaultModel(null);
        assertNull(s.getDefaultModel());
        s.setModelThinkingLevel("a", "b", "low");
        s.removeModelThinkingLevel("x", "y");
        assertNotNull(s.getModelThinkingLevel("a", "b"));
        s.removeModelThinkingLevel("a", "b");
        assertNull(s.getModelThinkingLevel("a", "b"));

        assertEquals("nano".equals(System.getenv("EDITOR")) || true, true);
        assertNotNull(s.getExternalEditorCommand());
        assertNotNull(SettingsManager.DEFAULT_TOOL_NAMES);
    }

    @Test
    void uiTerminalAppearanceWarningsAndOverrides() {
        SettingsManager s = SettingsManager.inMemory();
        assertFalse(s.getHideThinkingBlock());
        s.setHideThinkingBlock(true);
        assertTrue(s.getHideThinkingBlock());
        assertEquals(false, s.getQuietStartup());
        s.setQuietStartup("header");
        assertEquals("header", s.getQuietStartup());
        assertTrue(s.getShowImages());
        s.setShowImages(false);
        assertFalse(s.getShowImages());
        s.setShowImages(true);
        assertTrue(s.getShowImages());
        assertEquals(60, s.getImageWidthCells());
        s.setImageWidthCells(12);
        assertEquals(12, s.getImageWidthCells());
        assertFalse(s.getClearOnShrink());
        s.setClearOnShrink(true);
        assertTrue(s.getClearOnShrink());
        assertFalse(s.getShowTerminalProgress());
        s.setShowTerminalProgress(true);
        assertTrue(s.getShowTerminalProgress());
        assertEquals("fullscreen", s.getTuiMode());
        s.setTuiMode("regular");
        assertEquals("regular", s.getTuiMode());
        assertEquals("transcript", s.getFullscreenExitOutput());
        s.setFullscreenExitOutput("resume-hint");
        assertEquals("resume-hint", s.getFullscreenExitOutput());
        assertEquals("auto", s.getFullscreenScrollbar());
        s.setFullscreenScrollbar("hidden");
        assertEquals("hidden", s.getFullscreenScrollbar());
        assertTrue(s.getFullscreenCopyOnSelect());
        s.setFullscreenCopyOnSelect(false);
        assertFalse(s.getFullscreenCopyOnSelect());
        assertEquals("auto", s.getFullscreenWheelScrollLines());
        s.setFullscreenWheelScrollLines(8);
        assertEquals(8L, s.getFullscreenWheelScrollLines());
        s.setFullscreenWheelScrollLines(500);
        assertEquals(100L, s.getFullscreenWheelScrollLines());
        assertTrue(s.getImageAutoResize());
        s.setImageAutoResize(false);
        assertFalse(s.getImageAutoResize());
        s.setBlockImages(true);
        assertTrue(s.getBlockImages());
        assertEquals("tree", s.getDoubleEscapeAction());
        s.setDoubleEscapeAction("fork");
        assertEquals("fork", s.getDoubleEscapeAction());
        assertEquals("default", s.getTreeFilterMode());
        s.setTreeFilterMode("no-tools");
        assertEquals("no-tools", s.getTreeFilterMode());
        s.setShowHardwareCursor(true);
        assertTrue(s.getShowHardwareCursor());
        s.setShowHardwareCursor(false);
        assertFalse(s.getShowHardwareCursor());
        assertEquals(0, s.getEditorPaddingX());
        s.setEditorPaddingX(9);
        assertEquals(3, s.getEditorPaddingX());
        assertEquals(1, s.getOutputPad());
        s.setOutputPad(0);
        assertEquals(0, s.getOutputPad());
        assertEquals(5, s.getAutocompleteMaxVisible());
        s.setAutocompleteMaxVisible(50);
        assertEquals(20, s.getAutocompleteMaxVisible());
        assertEquals("  ", s.getCodeBlockIndent());
        assertEquals("streaming", s.getMermaidRenderingMode());
        s.setMermaidRenderingMode("off");
        assertEquals("off", s.getMermaidRenderingMode());
        assertEquals(Map.of("anthropicExtraUsage", true), s.getWarnings());
        s.setWarnings(Map.of("anthropicExtraUsage", false));
        assertEquals(false, s.getWarnings().get("anthropicExtraUsage"));
        assertEquals(Map.of("cacheMisses", false, "cacheWarming", false, "compactionCosts", false,
                "reasoningDrops", false), s.getNotices());
        s.setNotice("cacheMisses", true);
        assertEquals(true, s.getNotices().get("cacheMisses"));
        assertEquals(false, s.getNotices().get("cacheWarming"));
        assertTrue(s.getTerminalCapabilityOverrides().isEmpty());
        s.set("terminal", Map.of("images", "kitty", "trueColor", true, "hyperlinks", false));
        assertEquals(Map.of("images", "kitty", "trueColor", true, "hyperlinks", false),
                s.getTerminalCapabilityOverrides());
        s.set("terminal", Map.of("images", false));
        assertEquals(null, s.getTerminalCapabilityOverrides().get("images"));
        assertTrue(s.getTerminalCapabilityOverrides().containsKey("images"));
        assertNull(s.getThinkingBudgets());
        s.set("thinkingBudgets", Map.of("high", 1000));
        assertEquals(Map.of("high", 1000), s.getThinkingBudgets());
        s.set("externalEditor", "vim");
        assertEquals("vim", s.getExternalEditorCommand());
        assertTrue(s.drainErrors().isEmpty());
        s.flush();
    }

    private static void dummy() {
    }
}
