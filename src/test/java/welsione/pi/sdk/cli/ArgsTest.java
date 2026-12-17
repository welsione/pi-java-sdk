package welsione.pi.sdk.cli;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ArgsTest {
    @Test
    void parsesPositionalsFilesAndCoreFlags() {
        Args args = Args.parseArgs("--provider", "openai", "--model", "gpt", "--api-key", "k",
                "--system-prompt", "sys", "--append-system-prompt", "a", "--append-system-prompt", "b",
                "--mode", "json", "-c", "-r", "--name", "demo", "--no-session",
                "--session", "s.jsonl", "--session-id", "id1", "--fork", "f1", "--session-dir", "/tmp/sessions",
                "--models", "a/*, b ,,c", "--thinking", "high", "-p", "do it",
                "@file.txt", "hello");
        assertEquals("openai", args.provider);
        assertEquals("gpt", args.model);
        assertEquals("k", args.apiKey);
        assertEquals("sys", args.systemPrompt);
        assertEquals(List.of("a", "b"), args.appendSystemPrompt);
        assertEquals("json", args.mode);
        assertEquals(true, args.continueSession);
        assertEquals(true, args.resume);
        assertEquals("demo", args.name);
        assertEquals(true, args.noSession);
        assertEquals("s.jsonl", args.session);
        assertEquals("id1", args.sessionId);
        assertEquals("f1", args.fork);
        assertEquals("/tmp/sessions", args.sessionDir);
        assertEquals(List.of("a/*", "b", "c"), args.models);
        assertEquals("high", args.thinking);
        assertEquals(true, args.print);
        assertEquals(List.of("do it", "hello"), args.messages);
        assertEquals(List.of("file.txt"), args.fileArgs);
        assertTrue(args.diagnostics.isEmpty(), args.diagnostics.toString());
        assertEquals("hi", Args.normalizeSessionName("  hi  "));
        assertNull(Args.normalizeSessionName("   "));
        assertTrue(Args.isValidThinkingLevel("xhigh"));
        assertFalse(Args.isValidThinkingLevel("bogus"));
    }

    @Test
    void parsesResourcesToolsAndTrustFlags() {
        Args args = Args.parseArgs(
                "--tools", "read,grep", "--exclude-tools", "bash, write", "--no-tools", "--no-builtin-tools",
                "-e", "ext.ts", "--extension", "builtin:mcp", "--no-extensions", "--no-mcp",
                "--skill", "/s1", "--no-skills", "--prompt-template", "/p1", "--no-prompt-templates",
                "--theme", "/t1", "--use-theme", "dark/blue", "--no-themes", "--no-context-files",
                "--list-models", "sonnet", "--tui-mode", "fullscreen", "--verbose",
                "--approve", "--offline", "--", "@f", "msg", "--not-a-flag");
        assertEquals(List.of("read", "grep"), args.tools);
        assertEquals(List.of("bash", "write"), args.excludeTools);
        assertEquals(true, args.noTools);
        assertEquals(true, args.noBuiltinTools);
        assertEquals(List.of("ext.ts", "builtin:mcp"), args.extensions);
        assertEquals(true, args.noExtensions);
        assertEquals(true, args.noMcp);
        assertEquals(List.of("/s1"), args.skills);
        assertEquals(true, args.noSkills);
        assertEquals(List.of("/p1"), args.promptTemplates);
        assertEquals(true, args.noPromptTemplates);
        assertEquals(List.of("/t1"), args.themes);
        assertEquals("dark/blue", args.useTheme);
        assertEquals(true, args.noThemes);
        assertEquals(true, args.noContextFiles);
        assertEquals("sonnet", args.listModels);
        assertEquals("fullscreen", args.tuiMode);
        assertEquals(true, args.verbose);
        assertEquals(true, args.projectTrustOverride);
        assertEquals(true, args.offline);
        assertEquals(List.of("f"), args.fileArgs);
        assertEquals(List.of("msg", "--not-a-flag"), args.messages);
        assertFalse(args.resumeFlags.isEmpty());
        assertTrue(args.resumeFlags.contains("--tools"));
        assertFalse(args.resumeFlags.contains("--use-theme"));
    }

    @Test
    void diagnosticsUnknownFlagsAndModifiers() {
        Args args = Args.parseArgs("--tools", "read,+bash", "--thinking", "warp",
                "--mode", "bogus", "--tui-mode", "huge", "-x",
                "--plan", "--foo=bar", "--ext", "value", "--flag", "positional");
        assertEquals(1, args.diagnostics.stream().filter(d -> d.type().equals("warning")).count());
        // mixed modifiers, invalid mode, invalid tui mode, unknown short option
        assertEquals(4, args.diagnostics.stream().filter(d -> d.type().equals("error")).count(), args.diagnostics.toString());
        assertNull(args.tools);
        assertNull(args.thinking);
        assertNull(args.name);
        Args missingName = Args.parseArgs("--name");
        assertTrue(missingName.diagnostics.stream().anyMatch(d -> d.type().equals("error")
                && d.message().contains("--name requires a value")));
        assertEquals("true", args.unknownFlags.get("plan").toString());
        assertEquals("bar", args.unknownFlags.get("foo"));
        assertEquals("value", args.unknownFlags.get("ext"));
        assertEquals("positional", args.unknownFlags.get("flag"));
        assertEquals("tool names cannot be mixed with +name or -name entries",
                Args.getToolListError(List.of("read", "+bash")));
        assertTrue(Args.getToolListError(List.of("+foo*")).contains("exact tool names"));
        assertEquals(List.of("read", "edit", "grep"),
                Args.applyToolModifiers(List.of("read", "bash"), List.of("+edit", "-bash", "+grep")));
        Args noApprove = Args.parseArgs("--approve", "--no-approve");
        assertEquals(false, noApprove.projectTrustOverride);
    }
}
