package welsione.pi.sdk.core;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Image normalization/resize using ImageIO. */
class ImageProcessorTest {

    private static String pngBase64(int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(Color.BLUE);
        g.fillRect(0, 0, width, height);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return Base64.getEncoder().encodeToString(out.toByteArray());
    }

    @Test
    void keepsSmallImageWithinLimits() throws Exception {
        String data = pngBase64(10, 10);
        ImageProcessor.Result result = ImageProcessor.process(data, "image/png", Map.of());
        assertTrue(result.ok);
        assertEquals("image/png", result.mimeType);
        assertTrue(result.hints.isEmpty());
        assertEquals(data, result.data);
    }

    @Test
    void resizesOversizedImageAndAddsDimensionHint() throws Exception {
        String data = pngBase64(300, 200);
        ImageProcessor.Result result = ImageProcessor.process(data, "image/png",
                Map.of("maxWidth", 100, "maxHeight", 100, "maxBytes", 5_000_000, "jpegQuality", 80));
        assertTrue(result.ok, result.message);
        assertFalse(result.hints.isEmpty());
        assertTrue(result.hints.get(0).contains("original 300x200"), result.hints.toString());
        assertTrue(result.hints.get(0).contains("100x67"), result.hints.toString());
        BufferedImage resized = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(result.data)));
        assertEquals(100, resized.getWidth());
        assertEquals(67, resized.getHeight());
    }

    @Test
    void convertsUnsupportedMimeToPng() throws Exception {
        String data = pngBase64(10, 10);
        ImageProcessor.Result result = ImageProcessor.process(data, "image/tiff", Map.of());
        assertTrue(result.ok);
        assertEquals("image/png", result.mimeType);
        assertTrue(result.hints.stream().anyMatch(h -> h.contains("converted from image/tiff to image/png")));
    }

    @Test
    void rejectsInvalidImageData() {
        ImageProcessor.Result result = ImageProcessor.process("not-base64!!!", "image/png", Map.of());
        assertFalse(result.ok);
        assertTrue(result.message.startsWith("[Image omitted"));
    }
}
