package welsione.pi.sdk.core;

import welsione.pi.sdk.ai.Model;
import welsione.pi.sdk.util.Json;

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
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Image normalization and resizing, ported from pi's {@code utils/image-process.js} and
 * {@code utils/image-resize-core.js}, using the JDK's ImageIO plus TwelveMonkeys for WebP
 * (replaces pi's Photon WASM resizer).
 */
public final class ImageProcessor {

    private static final long DEFAULT_MAX_BYTES = 4_718_592L; // 4.5MB base64 payload
    private static final int DEFAULT_MAX_WIDTH = 2000;
    private static final int DEFAULT_MAX_HEIGHT = 2000;
    private static final int DEFAULT_JPEG_QUALITY = 80;

    /** Result of processing one image. */
    public static final class Result {
        public boolean ok;
        public String data;
        public String mimeType;
        public List<String> hints = new ArrayList<>();
        public String message;
    }

    private ImageProcessor() {
    }

    /** Extract the resize options configured for a model ({@code inputLimits.images.resize}). */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> resizeOptionsFor(Model model) {
        if (model == null || model.inputLimits == null) {
            return Map.of();
        }
        Object images = model.inputLimits.get("images");
        if (images instanceof Map<?, ?> imagesMap) {
            Object resize = ((Map<String, Object>) imagesMap).get("resize");
            if (resize instanceof Map<?, ?> resizeMap) {
                return (Map<String, Object>) resizeMap;
            }
        }
        return Map.of();
    }

    /** Normalize a base64 image and resize it to the provider-safe dimensions and byte limit. */
    public static Result process(String base64Data, String mimeType, Map<String, Object> resizeOptions) {
        Result result = new Result();
        String baseMime = baseMimeType(mimeType);
        String normalizedMime = normalizeSupportedMime(baseMime);
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(base64Data == null ? "" : base64Data);
        } catch (IllegalArgumentException e) {
            result.message = "[Image omitted: could not be converted to a supported inline image format.]";
            return result;
        }
        BufferedImage image;
        try {
            image = ImageIO.read(new ByteArrayInputStream(bytes));
        } catch (Exception e) {
            image = null;
        }
        String convertedFrom = null;
        if (normalizedMime == null) {
            if (image == null) {
                result.message = "[Image omitted: could not be converted to a supported inline image format.]";
                return result;
            }
            convertedFrom = baseMime;
            normalizedMime = "image/png";
            bytes = encode(image, "png", DEFAULT_JPEG_QUALITY);
            if (bytes == null) {
                result.message = "[Image omitted: could not be converted to a supported inline image format.]";
                return result;
            }
        }
        if (image == null) {
            result.message = "[Image omitted: could not be converted to a supported inline image format.]";
            return result;
        }

        long maxBytes = numberOption(resizeOptions, "maxBytes", DEFAULT_MAX_BYTES);
        int maxWidth = (int) numberOption(resizeOptions, "maxWidth", DEFAULT_MAX_WIDTH);
        int maxHeight = (int) numberOption(resizeOptions, "maxHeight", DEFAULT_MAX_HEIGHT);
        int jpegQuality = (int) numberOption(resizeOptions, "jpegQuality", DEFAULT_JPEG_QUALITY);

        int originalWidth = image.getWidth();
        int originalHeight = image.getHeight();
        long inputBase64Size = (long) Math.ceil(bytes.length / 3.0) * 4;
        Resized resized;
        if (originalWidth <= maxWidth && originalHeight <= maxHeight && inputBase64Size < maxBytes) {
            resized = new Resized(bytes, normalizedMime, originalWidth, originalHeight, originalWidth, originalHeight, false);
        } else {
            resized = resize(image, originalWidth, originalHeight, maxWidth, maxHeight, maxBytes, jpegQuality);
        }
        if (resized == null) {
            result.message = "[Image omitted: could not be resized below the inline image size limit.]";
            return result;
        }
        result.ok = true;
        result.data = Base64.getEncoder().encodeToString(resized.bytes());
        result.mimeType = resized.mimeType();
        if (convertedFrom != null && !convertedFrom.equals(result.mimeType)) {
            result.hints.add("[Image converted from " + convertedFrom + " to " + result.mimeType + ".]");
        }
        if (resized.wasResized()) {
            double scale = (double) originalWidth / resized.width();
            result.hints.add("[Image: original " + originalWidth + "x" + originalHeight
                    + ", displayed at " + resized.width() + "x" + resized.height() + ". Multiply coordinates by "
                    + String.format(Locale.ROOT, "%.2f", scale) + " to map to original image.]");
        }
        return result;
    }

    private record Resized(byte[] bytes, String mimeType, int originalWidth, int originalHeight,
                           int width, int height, boolean wasResized) {
    }

    private static Resized resize(BufferedImage source, int originalWidth, int originalHeight,
                                  int maxWidth, int maxHeight, long maxBytes, int jpegQuality) {
        double scale = Math.min(1.0, Math.min((double) maxWidth / originalWidth, (double) maxHeight / originalHeight));
        int currentWidth = Math.max(1, (int) Math.round(originalWidth * scale));
        int currentHeight = Math.max(1, (int) Math.round(originalHeight * scale));
        int[] qualitySteps = uniqueQualities(jpegQuality);
        while (true) {
            BufferedImage scaled = scaleImage(source, currentWidth, currentHeight);
            byte[] png = encode(scaled, "png", jpegQuality);
            List<byte[]> jpegs = new ArrayList<>();
            for (int quality : qualitySteps) {
                byte[] jpeg = encode(scaled, "jpeg", quality);
                if (jpeg != null) {
                    jpegs.add(jpeg);
                }
            }
            List<Candidate> candidates = new ArrayList<>();
            if (png != null) {
                candidates.add(new Candidate(png, "image/png"));
            }
            for (byte[] jpeg : jpegs) {
                candidates.add(new Candidate(jpeg, "image/jpeg"));
            }
            candidates.sort((a, b) -> Integer.compare(a.bytes.length, b.bytes.length));
            for (Candidate candidate : candidates) {
                long encodedSize = (long) Math.ceil(candidate.bytes.length / 3.0) * 4;
                if (encodedSize < maxBytes) {
                    return new Resized(candidate.bytes, candidate.mimeType, originalWidth, originalHeight,
                            currentWidth, currentHeight, true);
                }
            }
            if (currentWidth == 1 && currentHeight == 1) {
                break;
            }
            int nextWidth = currentWidth == 1 ? 1 : Math.max(1, (int) Math.floor(currentWidth * 0.75));
            int nextHeight = currentHeight == 1 ? 1 : Math.max(1, (int) Math.floor(currentHeight * 0.75));
            if (nextWidth == currentWidth && nextHeight == currentHeight) {
                break;
            }
            currentWidth = nextWidth;
            currentHeight = nextHeight;
        }
        return null;
    }

    private record Candidate(byte[] bytes, String mimeType) {
    }

    private static int[] uniqueQualities(int configured) {
        java.util.LinkedHashSet<Integer> values = new java.util.LinkedHashSet<>();
        values.add(configured);
        values.add(85);
        values.add(70);
        values.add(55);
        values.add(40);
        return values.stream().mapToInt(Integer::intValue).toArray();
    }

    private static BufferedImage scaleImage(BufferedImage source, int width, int height) {
        if (source.getWidth() == width && source.getHeight() == height) {
            return source;
        }
        BufferedImage target = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = target.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.drawImage(source, 0, 0, width, height, null);
        } finally {
            g.dispose();
        }
        return target;
    }

    private static byte[] encode(BufferedImage image, String format, int jpegQuality) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if ("jpeg".equals(format)) {
                // JPEG has no alpha: flatten onto white.
                BufferedImage rgb = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_RGB);
                Graphics2D g = rgb.createGraphics();
                try {
                    g.setColor(java.awt.Color.WHITE);
                    g.fillRect(0, 0, rgb.getWidth(), rgb.getHeight());
                    g.drawImage(image, 0, 0, null);
                } finally {
                    g.dispose();
                }
                ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
                ImageWriteParam param = writer.getDefaultWriteParam();
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(Math.max(0.05f, Math.min(1f, jpegQuality / 100f)));
                try (ImageOutputStream ios = ImageIO.createImageOutputStream(out)) {
                    writer.setOutput(ios);
                    writer.write(null, new IIOImage(rgb, null, null), param);
                } finally {
                    writer.dispose();
                }
            } else {
                if (!ImageIO.write(image, format, out)) {
                    return null;
                }
            }
            return out.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    private static long numberOption(Map<String, Object> options, String key, long fallback) {
        if (options == null) {
            return fallback;
        }
        Object value = options.get(key);
        if (value instanceof Number n) {
            return n.longValue();
        }
        return fallback;
    }

    private static String baseMimeType(String mimeType) {
        if (mimeType == null) {
            return "";
        }
        int semicolon = mimeType.indexOf(';');
        String base = semicolon >= 0 ? mimeType.substring(0, semicolon) : mimeType;
        return base.trim().toLowerCase(Locale.ROOT);
    }

    private static String normalizeSupportedMime(String baseMime) {
        return switch (baseMime) {
            case "image/png" -> "image/png";
            case "image/jpeg", "image/jpg" -> "image/jpeg";
            case "image/gif" -> "image/gif";
            case "image/webp" -> "image/webp";
            default -> null;
        };
    }
}
