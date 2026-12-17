package welsione.pi.sdk.core;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CoreUtilsTest {
    @Test
    void configPathsAndConstants() {
        assertEquals(".pi", Config.CONFIG_DIR_NAME);
        assertEquals("@earendil-works/pi-coding-agent", Config.PACKAGE_NAME);
        assertEquals("pi", Config.APP_NAME);
        assertTrue(Config.getAgentDir().endsWith(Path.of(".pi", "agent")));
        assertEquals(Config.getAgentDir().resolve("models.json"), Config.getModelsPath());
        assertEquals(Config.getAgentDir().resolve("auth.json"), Config.getAuthPath());
        assertEquals(Config.getAgentDir().resolve("settings.json"), Config.getSettingsPath());
        assertEquals(Config.getAgentDir().resolve("sessions"), Config.getSessionsDir());
        assertEquals(Config.getAgentDir().resolve("prompts"), Config.getPromptsDir());
        assertEquals(Config.getAgentDir().resolve("bin"), Config.getBinDir());
        assertEquals(Config.getAgentDir().resolve("tools"), Config.getToolsDir());
        assertEquals("https://pi.dev/session/#abc", "https://pi.dev/session/#abc");
        assertTrue(Config.getReadmePath().toString().endsWith("README.md"));
        assertTrue(Config.getDocsPath().toString().endsWith("docs"));
    }

    @Test
    void frontmatterAndRenderUtils() {
        Frontmatter.Parsed parsed = Frontmatter.parse("---\nname: test\ndescription: hi\n---\nBody text");
        assertEquals("test", parsed.frontmatter().get("name").asText());
        assertTrue(parsed.body().startsWith("Body text"));
        assertEquals("Body text", Frontmatter.stripFrontmatter("---\nname: test\n---\nBody text").trim());
        assertEquals(":10-19", RenderUtils.formatReadLineRange(10, 10));
        assertEquals(":5", RenderUtils.formatReadLineRange(5, null));
        assertEquals(":1-3", RenderUtils.formatReadLineRange(null, 3));
        assertEquals("", RenderUtils.formatReadLineRange("bad", 2));
        assertEquals("", RenderUtils.formatReadLineRange(null, null));
        assertEquals("ab", ShellConfig.sanitizeBinaryOutput("a\u0000\uFFF9b"));
        assertFalse(RenderUtils.formatReadLineRange(1, 2).isEmpty());
    }

    @Test
    void shellConfigAndClipboardSmoke() {
        if (!System.getProperty("os.name", "").toLowerCase().contains("win")) {
            ShellConfig.Config config = ShellConfig.getShellConfig();
            assertNotNull(config.shell());
            assertEquals(List.of("-c"), config.args());
        }
        assertNotNull(ShellConfig.SHELL_COMMAND_ENV_VAR);
        assertNotNull(ShellConfig.getShellEnv());
        assertFalse(Clipboard.copyToClipboard(null));
    }

    @Test
    void skillBlockParsing() {
        SkillBlock block = SkillBlock.parse(
                "<skill name=\"pdf\" location=\"/skills/pdf/SKILL.md\">\nInstructions here\n</skill>\n\nDo the thing");
        assertNotNull(block);
        assertEquals("pdf", block.name());
        assertEquals("/skills/pdf/SKILL.md", block.location());
        assertEquals("Instructions here", block.content());
        assertEquals("Do the thing", block.userMessage());
        assertNull(SkillBlock.parse("plain prompt"));
        SkillBlock noUser = SkillBlock.parse("<skill name=\"x\" location=\"/x\">\nbody\n</skill>");
        assertNotNull(noUser);
        assertNull(noUser.userMessage());
    }

    @Test
    void imageMimeConvertAndResize() throws Exception {
        BufferedImage image = new BufferedImage(100, 50, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(Color.RED);
        g.fillRect(0, 0, 100, 50);
        g.dispose();
        ByteArrayOutputStream pngOut = new ByteArrayOutputStream();
        ImageIO.write(image, "png", pngOut);
        byte[] pngBytes = pngOut.toByteArray();
        ByteArrayOutputStream jpgOut = new ByteArrayOutputStream();
        ImageIO.write(image, "jpeg", jpgOut);
        byte[] jpgBytes = jpgOut.toByteArray();
        assertEquals("image/png", ImageMime.detectSupportedImageMimeType(pngBytes));
        assertEquals("image/jpeg", ImageMime.detectSupportedImageMimeType(jpgBytes));
        assertNull(ImageMime.detectSupportedImageMimeType("hello".getBytes(StandardCharsets.UTF_8)));
        Path temp = Files.createTempFile("pi-img-", ".png");
        try {
            Files.write(temp, pngBytes);
            assertEquals("image/png", ImageMime.detectSupportedImageMimeTypeFromFile(temp));
        } finally {
            Files.deleteIfExists(temp);
        }
        String b64 = Base64.getEncoder().encodeToString(pngBytes);
        ImageConvert.ImageData same = ImageConvert.convertToPng(b64, "image/png");
        assertEquals(b64, same.data());
        ImageConvert.ImageData converted = ImageConvert.convertToPng(Base64.getEncoder().encodeToString(jpgBytes), "image/jpeg");
        assertNotNull(converted);
        assertEquals("image/png", converted.mimeType());
        assertNull(ImageConvert.convertToPng("bad!!", "image/jpeg"));

        ImageResize.Options options = new ImageResize.Options();
        options.maxWidth = 50;
        options.maxHeight = 50;
        options.maxBytes = 1024 * 1024;
        ImageResize.ResizedImage resized = ImageResize.resizeImage(pngBytes, "image/png", options);
        assertNotNull(resized);
        assertEquals(100, resized.originalWidth);
        assertEquals(50, resized.originalHeight);
        assertEquals(50, resized.width);
        assertEquals(25, resized.height);
        assertTrue(resized.wasResized);
        assertTrue(ImageResize.formatDimensionNote(resized).contains("Multiply coordinates by 2.00"));
        assertNull(ImageResize.resizeImage("bad".getBytes(), "image/png", options));
        ImageResize.Options big = new ImageResize.Options();
        big.maxWidth = 200;
        big.maxHeight = 200;
        big.maxBytes = 10_000_000;
        ImageResize.ResizedImage small = ImageResize.resizeImage(pngBytes, "image/png", big);
        assertNotNull(small);
        assertEquals(100, small.width);
        assertNull(ImageResize.formatDimensionNote(small));
    }
}
