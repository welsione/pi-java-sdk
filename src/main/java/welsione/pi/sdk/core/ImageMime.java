package welsione.pi.sdk.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/** Image MIME helpers (pi's {@code utils/mime.ts} / {@code utils/image-convert.ts}). */
public final class ImageMime {
    private static final int IMAGE_TYPE_SNIFF_BYTES = 4100;

    private ImageMime() {
    }

    /** Detect a supported image MIME type from file contents, or {@code null}. */
    public static String detectSupportedImageMimeTypeFromFile(Path file) {
        if (file == null) return null;
        try {
            byte[] all = Files.readAllBytes(file);
            byte[] bytes = all.length > IMAGE_TYPE_SNIFF_BYTES ? java.util.Arrays.copyOf(all, IMAGE_TYPE_SNIFF_BYTES) : all;
            String sniffed = detectSupportedImageMimeType(bytes);
            if (sniffed != null) return sniffed;
            return detectSupportedImageMimeTypeFromPath(file.toString());
        } catch (IOException e) {
            return null;
        }
    }

    public static String detectSupportedImageMimeTypeFromPath(String path) {
        if (path == null) return null;
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".bmp")) return "image/bmp";
        return null;
    }

    /** Detect supported image bytes (PNG/JPEG/GIF/WebP/BMP), rejecting animated PNG and JPEG 2000. */
    public static String detectSupportedImageMimeType(byte[] buffer) {
        if (buffer == null) return null;
        if (buffer.length >= 4 && (buffer[0] & 0xff) == 0xff && (buffer[1] & 0xff) == 0xd8 && (buffer[2] & 0xff) == 0xff) {
            return (buffer[3] & 0xff) == 0xf7 ? null : "image/jpeg";
        }
        byte[] pngSig = {(byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a};
        if (startsWith(buffer, 0, pngSig)) {
            return isPng(buffer) && !isAnimatedPng(buffer) ? "image/png" : null;
        }
        if (startsWithAscii(buffer, 0, "GIF87a") || startsWithAscii(buffer, 0, "GIF89a")) return "image/gif";
        if (startsWithAscii(buffer, 0, "RIFF") && startsWithAscii(buffer, 8, "WEBP")) return "image/webp";
        if (startsWithAscii(buffer, 0, "BM") && isBmp(buffer)) return "image/bmp";
        return null;
    }

    private static boolean isPng(byte[] b) {
        return b.length >= 16 && readUint32BE(b, 8) == 13 && startsWithAscii(b, 12, "IHDR");
    }

    private static boolean isAnimatedPng(byte[] b) {
        int offset = 8;
        while (offset + 8 <= b.length) {
            long chunkLength = readUint32BE(b, offset);
            int chunkTypeOffset = offset + 4;
            if (startsWithAscii(b, chunkTypeOffset, "acTL")) return true;
            if (startsWithAscii(b, chunkTypeOffset, "IDAT")) return false;
            long nextOffset = offset + 8L + chunkLength + 4L;
            if (nextOffset <= offset || nextOffset > b.length) return false;
            offset = (int) nextOffset;
        }
        return false;
    }

    private static boolean isBmp(byte[] b) {
        if (b.length < 26) return false;
        long declaredFileSize = readUint32LE(b, 2);
        long pixelDataOffset = readUint32LE(b, 10);
        long dibHeaderSize = readUint32LE(b, 14);
        if (declaredFileSize != 0 && declaredFileSize < 26) return false;
        if (pixelDataOffset < 14 + dibHeaderSize) return false;
        if (declaredFileSize != 0 && pixelDataOffset >= declaredFileSize) return false;
        long colorPlanes;
        long bitsPerPixel;
        if (dibHeaderSize == 12) {
            colorPlanes = readUint16LE(b, 22);
            bitsPerPixel = readUint16LE(b, 24);
        } else if (dibHeaderSize >= 40 && dibHeaderSize <= 124) {
            if (b.length < 30) return false;
            colorPlanes = readUint16LE(b, 26);
            bitsPerPixel = readUint16LE(b, 28);
        } else {
            return false;
        }
        if (colorPlanes != 1) return false;
        return bitsPerPixel == 1 || bitsPerPixel == 4 || bitsPerPixel == 8 || bitsPerPixel == 16
                || bitsPerPixel == 24 || bitsPerPixel == 32;
    }

    private static boolean startsWith(byte[] buffer, int offset, byte[] bytes) {
        if (buffer.length < offset + bytes.length) return false;
        for (int i = 0; i < bytes.length; i++) if (buffer[offset + i] != bytes[i]) return false;
        return true;
    }

    private static boolean startsWithAscii(byte[] buffer, int offset, String text) {
        if (buffer.length < offset + text.length()) return false;
        for (int i = 0; i < text.length(); i++) if (buffer[offset + i] != (byte) text.charAt(i)) return false;
        return true;
    }

    private static long readUint16LE(byte[] b, int offset) {
        return (b[offset] & 0xffL) + ((b[offset + 1] & 0xffL) << 8);
    }

    private static long readUint32BE(byte[] b, int offset) {
        return ((b[offset] & 0xffL) << 24) + ((b[offset + 1] & 0xffL) << 16)
                + ((b[offset + 2] & 0xffL) << 8) + (b[offset + 3] & 0xffL);
    }

    private static long readUint32LE(byte[] b, int offset) {
        return (b[offset] & 0xffL) + ((b[offset + 1] & 0xffL) << 8)
                + ((b[offset + 2] & 0xffL) << 16) + ((b[offset + 3] & 0xffL) << 24);
    }
}
