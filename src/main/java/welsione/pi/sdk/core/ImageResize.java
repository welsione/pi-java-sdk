package welsione.pi.sdk.core;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Base64;

/** Image resizing matching pi's {@code utils/image-resize.ts} contract (ImageIO implementation). */
public final class ImageResize {
    public static final class Options {
        public Integer maxWidth;
        public Integer maxHeight;
        public Integer maxBytes;
        public Float jpegQuality;
    }

    public static final class ResizedImage {
        public String data;
        public String mimeType;
        public int originalWidth;
        public int originalHeight;
        public int width;
        public int height;
        public boolean wasResized;
    }

    private ImageResize() {
    }

    private static Options defaultOptions(Options options) {
        Options o = new Options();
        o.maxWidth = 2000;
        o.maxHeight = 2000;
        o.maxBytes = 5 * 1024 * 1024;
        o.jpegQuality = 0.9f;
        if (options != null) {
            if (options.maxWidth != null) o.maxWidth = options.maxWidth;
            if (options.maxHeight != null) o.maxHeight = options.maxHeight;
            if (options.maxBytes != null) o.maxBytes = options.maxBytes;
            if (options.jpegQuality != null) o.jpegQuality = options.jpegQuality;
        }
        return o;
    }

    public static ResizedImage resizeImage(byte[] inputBytes, String mimeType, Options options) {
        if (inputBytes == null || inputBytes.length == 0) return null;
        Options o = defaultOptions(options);
        try {
            BufferedImage original = ImageIO.read(new ByteArrayInputStream(inputBytes));
            if (original == null) return null;
            int ow = original.getWidth();
            int oh = original.getHeight();
            double scale = Math.min(1.0, Math.min(o.maxWidth / (double) ow, o.maxHeight / (double) oh));
            int width = Math.max(1, (int) Math.round(ow * scale));
            int height = Math.max(1, (int) Math.round(oh * scale));
            BufferedImage scaled = original;
            if (width != ow || height != oh) {
                scaled = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
                Graphics2D g = scaled.createGraphics();
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.drawImage(original, 0, 0, width, height, null);
                g.dispose();
            }
            byte[] best = encode(scaled, mimeType, o.jpegQuality);
            String bestMime = mimeType;
            boolean wasResized = width != ow || height != oh || best.length != inputBytes.length;
            if (best == null || best.length > o.maxBytes) {
                // Try both PNG and JPEG, then decrease JPEG quality.
                byte[] png = encode(scaled, "image/png", 1f);
                byte[] jpeg = encode(scaled, "image/jpeg", o.jpegQuality);
                byte[][] candidates = {png, jpeg};
                String[] mimes = {"image/png", "image/jpeg"};
                byte[] chosen = null;
                String chosenMime = null;
                for (int i = 0; i < candidates.length; i++) {
                    if (candidates[i] != null && (chosen == null || candidates[i].length < chosen.length)) {
                        chosen = candidates[i];
                        chosenMime = mimes[i];
                    }
                }
                if (chosen == null || chosen.length > o.maxBytes) {
                    float q = o.jpegQuality;
                    while (q > 0.1f) {
                        q -= 0.1f;
                        byte[] attempt = encode(scaled, "image/jpeg", q);
                        if (attempt != null && (chosen == null || attempt.length < chosen.length)) {
                            chosen = attempt;
                            chosenMime = "image/jpeg";
                        }
                        if (attempt != null && attempt.length <= o.maxBytes) break;
                    }
                }
                if (chosen == null || chosen.length > o.maxBytes) return null;
                best = chosen;
                bestMime = chosenMime;
                wasResized = true;
            }
            ResizedImage result = new ResizedImage();
            result.data = Base64.getEncoder().encodeToString(best);
            result.mimeType = bestMime;
            result.originalWidth = ow;
            result.originalHeight = oh;
            result.width = width;
            result.height = height;
            result.wasResized = wasResized;
            return result;
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] encode(BufferedImage image, String mimeType, float quality) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if ("image/jpeg".equals(mimeType)) {
                BufferedImage rgb = image;
                if (image.getType() != BufferedImage.TYPE_INT_RGB) {
                    rgb = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_RGB);
                    Graphics2D g = rgb.createGraphics();
                    g.setColor(java.awt.Color.WHITE);
                    g.fillRect(0, 0, image.getWidth(), image.getHeight());
                    g.drawImage(image, 0, 0, null);
                    g.dispose();
                }
                ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
                ImageWriteParam param = writer.getDefaultWriteParam();
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(quality);
                try (ImageOutputStream ios = ImageIO.createImageOutputStream(out)) {
                    writer.setOutput(ios);
                    writer.write(null, new IIOImage(rgb, null, null), param);
                } finally {
                    writer.dispose();
                }
            } else if (!ImageIO.write(image, "png", out)) {
                return null;
            }
            return out.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    /** Format a dimension note for resized images (pi's {@code formatDimensionNote}). */
    public static String formatDimensionNote(ResizedImage result) {
        if (result == null || !result.wasResized) return null;
        double scale = result.originalWidth / (double) result.width;
        return String.format(java.util.Locale.ROOT,
                "[Image: original %dx%d, displayed at %dx%d. Multiply coordinates by %.2f to map to original image.]",
                result.originalWidth, result.originalHeight, result.width, result.height, scale);
    }
}
