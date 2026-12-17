package welsione.pi.sdk.tools;

import com.fasterxml.jackson.databind.JsonNode;
import welsione.pi.sdk.agent.AgentToolResult;
import welsione.pi.sdk.ai.Content;
import welsione.pi.sdk.util.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ToolsOperationsTest {
    private JsonNode args(String json) { return Json.parse(json); }

    @Test
    void readWriteEditUseCustomOperations(@TempDir Path dir) throws Exception {
        AtomicReference<String> accessed = new AtomicReference<>();
        AtomicInteger reads = new AtomicInteger();
        ReadOperations readOps = new ReadOperations() {
            @Override public byte[] readFile(String absolutePath) { reads.incrementAndGet(); return "virtual".getBytes(StandardCharsets.UTF_8); }
            @Override public void access(String absolutePath) { accessed.set(absolutePath); }
            @Override public String detectImageMimeType(String absolutePath) { return null; }
        };
        ReadTool read = new ReadTool(dir, new ReadToolOptions().operations(readOps));
        AgentToolResult readResult = read.execute("c1", args("{\"path\":\"in.txt\"}"), null, null);
        assertFalse(readResult.isError);
        assertTrue(Content.contentText(readResult.content).contains("virtual"));
        assertEquals(dir.resolve("in.txt").toString(), accessed.get());
        assertEquals(1, reads.get());

        ReadOperations imageOps = new ReadOperations() {
            @Override public byte[] readFile(String absolutePath) { return "abc".getBytes(StandardCharsets.UTF_8); }
            @Override public void access(String absolutePath) { }
            @Override public String detectImageMimeType(String absolutePath) { return "image/png"; }
        };
        AgentToolResult image = new ReadTool(dir, new ReadToolOptions().operations(imageOps)
                .autoResizeImages(false))
                .execute("c2", args("{\"path\":\"pic.png\"}"), null, null);
        assertFalse(image.isError);
        assertTrue(image.content.stream().anyMatch(c -> c instanceof Content.ImageContent img
                && "image/png".equals(img.mimeType) && "YWJj".equals(img.data)));

        ReadOperations missingOps = new ReadOperations() {
            @Override public byte[] readFile(String absolutePath) throws Exception { throw new NoSuchFileException(absolutePath); }
            @Override public void access(String absolutePath) throws Exception { throw new NoSuchFileException(absolutePath); }
        };
        AgentToolResult missing = new ReadTool(dir, new ReadToolOptions().operations(missingOps))
                .execute("c3", args("{\"path\":\"gone.txt\"}"), null, null);
        assertTrue(missing.isError);
        assertTrue(Content.contentText(missing.content).contains("File not found: gone.txt"));

        List<String> dirs = new ArrayList<>();
        Map<String, String> files = new LinkedHashMap<>();
        WriteOperations writeOps = new WriteOperations() {
            @Override public void writeFile(String absolutePath, String content) { files.put(absolutePath, content); }
            @Override public void mkdir(String dirPath) { dirs.add(dirPath); }
        };
        AgentToolResult written = new WriteTool(dir, new WriteToolOptions().operations(writeOps))
                .execute("c4", args("{\"path\":\"sub/out.txt\",\"content\":\"hello\\nworld\"}"), null, null);
        assertFalse(written.isError);
        assertTrue(Content.contentText(written.content).contains("Wrote 11 bytes (2 lines)"));
        assertEquals("hello\nworld", files.get(dir.resolve("sub/out.txt").toString()));
        assertEquals(List.of(dir.resolve("sub").toString()), dirs);

        Map<String, String> disk = new LinkedHashMap<>();
        disk.put(dir.resolve("edit.txt").toString(), "alpha beta gamma");
        EditOperations editOps = new EditOperations() {
            final Map<String, String> accessCalls = new LinkedHashMap<>();
            @Override public byte[] readFile(String absolutePath) { return disk.get(absolutePath).getBytes(StandardCharsets.UTF_8); }
            @Override public void writeFile(String absolutePath, String content) { disk.put(absolutePath, content); }
            @Override public void access(String absolutePath) { accessCalls.put(absolutePath, "ok"); }
        };
        AgentToolResult edited = new EditTool(dir, new EditToolOptions().operations(editOps))
                .execute("c5", args("{\"path\":\"edit.txt\",\"edits\":[{\"oldText\":\"beta\",\"newText\":\"BETA\"}]}"), null, null);
        assertFalse(edited.isError);
        assertEquals("alpha BETA gamma", disk.get(dir.resolve("edit.txt").toString()));
        assertTrue(edited.details.path("diff").asText().contains("BETA"));
        assertFalse(edited.details.path("patch").asText().isEmpty());
        assertTrue(edited.details.path("firstChangedLine").asInt() >= 1);
    }

    @Test
    void lsFindGrepAndFactoriesUseOptions(@TempDir Path dir) throws Exception {
        LsOperations lsOps = new LsOperations() {
            @Override public boolean exists(String absolutePath) { return true; }
            @Override public Stat stat(String absolutePath) {
                return new Stat(absolutePath.endsWith("/sub") || absolutePath.equals(dir.toString()));
            }
            @Override public List<String> readdir(String absolutePath) { return List.of("sub", "a.txt"); }
        };
        AgentToolResult ls = new LsTool(dir, new LsToolOptions().operations(lsOps))
                .execute("l1", args("{}"), null, null);
        assertFalse(ls.isError);
        String lsText = Content.contentText(ls.content);
        assertTrue(lsText.contains("a.txt"));
        assertTrue(lsText.contains("sub/"));
        assertTrue(lsText.indexOf("a.txt") < lsText.indexOf("sub/"));

        LsOperations missingLs = new LsOperations() {
            @Override public boolean exists(String absolutePath) { return false; }
            @Override public Stat stat(String absolutePath) { return new Stat(false); }
            @Override public List<String> readdir(String absolutePath) { return List.of(); }
        };
        assertTrue(new LsTool(dir, new LsToolOptions().operations(missingLs))
                .execute("l2", args("{}"), null, null).isError);

        FindOperations findOps = new FindOperations() {
            @Override public boolean exists(String absolutePath) { return true; }
            @Override public List<String> glob(String pattern, String cwd, List<String> ignore, int limit) {
                return List.of(dir.resolve("b.java").toString(), dir.resolve("a.java").toString());
            }
        };
        AgentToolResult found = new FindTool(dir, new FindToolOptions().operations(findOps))
                .execute("f1", args("{\"pattern\":\"*.java\",\"limit\":5}"), null, null);
        assertFalse(found.isError);
        String foundText = Content.contentText(found.content);
        assertTrue(foundText.contains("a.java"));
        assertTrue(foundText.contains("b.java"));
        FindOperations noFiles = new FindOperations() {
            @Override public boolean exists(String absolutePath) { return true; }
            @Override public List<String> glob(String pattern, String cwd, List<String> ignore, int limit) { return List.of(); }
        };
        AgentToolResult none = new FindTool(dir, new FindToolOptions().operations(noFiles))
                .execute("f2", args("{\"pattern\":\"*.x\"}"), null, null);
        assertTrue(Content.contentText(none.content).contains("No files found"));

        GrepOperations grepOps = new GrepOperations() {
            @Override public boolean isDirectory(String absolutePath) { return false; }
        };
        AgentToolResult grepMissing = new GrepTool(dir, new GrepToolOptions().operations(grepOps))
                .execute("g1", args("{\"pattern\":\"x\",\"path\":\"none\"}"), null, null);
        assertTrue(grepMissing.isError);
        assertTrue(Content.contentText(grepMissing.content).contains("Path not found"));

        ToolsOptions toolOptions = new ToolsOptions()
                .read(new ReadToolOptions().operations(new ReadOperations() {
                    @Override public byte[] readFile(String absolutePath) { return "x".getBytes(); }
                    @Override public void access(String absolutePath) { }
                }))
                .bash(new BashToolOptions().commandPrefix("echo prefix"));
        assertEquals(4, Tools.createCodingTools(dir, toolOptions).size());
        assertEquals(4, Tools.createReadOnlyTools(dir, toolOptions).size());
        assertEquals(8, Tools.createAllTools(dir, toolOptions).size());
        assertEquals(8, Tools.createAllToolDefinitions(dir, toolOptions).size());
        assertEquals(4, Tools.createCodingToolDefinitions(dir, toolOptions).size());
        assertEquals(4, Tools.createReadOnlyToolDefinitions(dir, toolOptions).size());
        ToolDefinition readDef = Tools.createToolDefinition("read", dir, toolOptions);
        AgentToolResult viaDef = readDef.createTool(dir).execute("d1", args("{\"path\":\"x\"}"), null, null);
        assertTrue(Content.contentText(viaDef.content).contains("x"));
        assertEquals("read", Tools.createTool("read", dir, toolOptions).name());
        assertNotNull(Tools.createLocalBashOperations());
        assertNotNull(Tools.createLocalPowerShellOperations());
        assertTrue(Tools.ALL_TOOL_NAMES.contains("powershell"));
    }

    @Test
    void readStreamingAndAutoResizeOptions(@TempDir Path dir) throws Exception {
        ReadOperations streamOps = new ReadOperations() {
            @Override public byte[] readFile(String absolutePath) { throw new AssertionError("stream must be used"); }
            @Override public void access(String absolutePath) { }
            @Override public String detectImageMimeType(String absolutePath) { return null; }
            @Override public Iterable<byte[]> createReadStream(String absolutePath, welsione.pi.sdk.util.CancellationToken signal) {
                return List.of("line1\nli".getBytes(StandardCharsets.UTF_8), "ne2\nline3".getBytes(StandardCharsets.UTF_8));
            }
        };
        ReadTool streamed = new ReadTool(dir, new ReadToolOptions().operations(streamOps));
        AgentToolResult page = streamed.execute("r1", args("{\"path\":\"x.txt\",\"offset\":2,\"limit\":1}"), null, null);
        assertFalse(page.isError);
        String pageText = Content.contentText(page.content);
        assertTrue(pageText.contains("line2"));
        assertTrue(pageText.contains("Use offset=3 to continue"));
        AgentToolResult beyond = streamed.execute("r2", args("{\"path\":\"x.txt\",\"offset\":9}"), null, null);
        assertTrue(beyond.isError);
        assertTrue(Content.contentText(beyond.content).contains("beyond end of file (3 lines total)"));

        java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(100, 50, java.awt.image.BufferedImage.TYPE_INT_RGB);
        java.io.ByteArrayOutputStream png = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image, "png", png);
        byte[] pngBytes = png.toByteArray();
        ReadOperations imageOps = new ReadOperations() {
            @Override public byte[] readFile(String absolutePath) { return pngBytes; }
            @Override public void access(String absolutePath) { }
            @Override public String detectImageMimeType(String absolutePath) { return "image/png"; }
        };
        Map<String, Object> resize = Map.of("maxWidth", 10, "maxHeight", 10, "maxBytes", 1_000_000);
        AgentToolResult resized = new ReadTool(dir, new ReadToolOptions().operations(imageOps)
                .autoResizeImages(true).resizeOptions(resize))
                .execute("r3", args("{\"path\":\"pic.png\"}"), null, null);
        assertFalse(resized.isError);
        Content.ImageContent resizedImage = resized.content.stream()
                .filter(c -> c instanceof Content.ImageContent).map(c -> (Content.ImageContent) c).findFirst().orElseThrow();
        java.awt.image.BufferedImage decoded = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(
                java.util.Base64.getDecoder().decode(resizedImage.data)));
        assertEquals(10, decoded.getWidth());
        assertEquals(5, decoded.getHeight());

        AgentToolResult original = new ReadTool(dir, new ReadToolOptions().operations(imageOps)
                .autoResizeImages(false)).execute("r4", args("{\"path\":\"pic.png\"}"), null, null);
        Content.ImageContent originalImage = original.content.stream()
                .filter(c -> c instanceof Content.ImageContent).map(c -> (Content.ImageContent) c).findFirst().orElseThrow();
        assertEquals(java.util.Base64.getEncoder().encodeToString(pngBytes), originalImage.data);
        assertEquals("image/png", originalImage.mimeType);
    }

    @Test
    void bashAndPowerShellCustomOperations(@TempDir Path dir) {
        List<String> seenCommands = new ArrayList<>();
        AtomicReference<String> seenCwd = new AtomicReference<>();
        AtomicReference<Map<String, String>> seenEnv = new AtomicReference<>();
        BashOperations ops = (command, cwd, options) -> {
            seenCommands.add(command);
            seenCwd.set(cwd);
            seenEnv.set(options.env);
            byte[] data = "hello\nworld\n".getBytes(StandardCharsets.UTF_8);
            if (options.onData != null) options.onData.accept(data);
            BashOperations.ExecOutcome outcome = new BashOperations.ExecOutcome();
            outcome.exitCode = command.contains("fail") ? 2 : 0;
            if (command.contains("timeout")) outcome.timedOut = true;
            return outcome;
        };
        BashToolOptions bashOptions = new BashToolOptions()
                .operations(ops)
                .commandPrefix("prelude")
                .spawnHook(ctx -> new BashSpawnContext(ctx.command, dir.toString(), Map.of("PI_TEST", "1")));
        BashTool bash = new BashTool(dir, bashOptions);
        List<String> partials = new ArrayList<>();
        AgentToolResult ok = bash.execute("b1", args("{\"command\":\"echo hi\"}"), null,
                update -> partials.add(Content.contentText(update.content)));
        assertFalse(ok.isError);
        String text = Content.contentText(ok.content);
        assertTrue(text.contains("hello"));
        assertTrue(text.contains("Wall time:"));
        assertEquals("prelude\necho hi", seenCommands.get(0));
        assertEquals(dir.toString(), seenCwd.get());
        assertEquals("1", seenEnv.get().get("PI_TEST"));
        assertEquals(List.of("hello\nworld\n"), partials);
        assertEquals("hello\nworld\n", ok.details.path("output").asText());
        assertEquals(0, ok.details.path("exit_code").asInt());

        AgentToolResult failed = bash.execute("b2", args("{\"command\":\"fail\"}"), null, null);
        assertTrue(failed.isError);
        assertTrue(Content.contentText(failed.content).contains("Command exited with code 2"));
        AgentToolResult timedOut = bash.execute("b3", args("{\"command\":\"timeout\"}"), null, null);
        assertTrue(timedOut.isError);
        assertTrue(Content.contentText(timedOut.content).contains("Command timed out after"));

        BashOperations throwing = (command, cwd, options) -> { throw new IllegalArgumentException("boom"); };
        AgentToolResult error = new BashTool(dir, new BashToolOptions().operations(throwing))
                .execute("b4", args("{\"command\":\"x\"}"), null, null);
        assertTrue(error.isError);
        assertTrue(Content.contentText(error.content).contains("Could not execute command: boom"));

        PowerShellToolOptions psOptions = new PowerShellToolOptions().operations(ops);
        AgentToolResult ps = new PowerShellTool(dir, psOptions)
                .execute("p1", args("{\"command\":\"Write-Output hi\"}"), null, null);
        assertFalse(ps.isError);
        assertTrue(Content.contentText(ps.content).contains("hello"));
        assertTrue(seenCommands.stream().anyMatch(c -> c.contains("Write-Output hi")));
    }
}
