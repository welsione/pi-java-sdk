package welsione.pi.sdk.core;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Base64;

/** Image conversion helpers (pi's {@code utils/image-convert.ts}). */
public final class ImageConvert {
    public record ImageData(String data, String mimeType) {
    }

    private ImageConvert() {
    }

    /** Convert base64 image data to PNG for terminal display; returns null if decoding fails. */
    public static ImageData convertToPng(String base64Data, String mimeType) {
        if ("image/png".equals(mimeType)) return new ImageData(base64Data, mimeType);
        try {
            byte[] bytes = Base64.getDecoder().decode(base64Data);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (!ImageIO.write(javax.imageio.ImageIO.read(new ByteArrayInputStream(bytes)), "png", out)) {
                return null;
            }
            return new ImageData(Base64.getEncoder().encodeToString(out.toByteArray()), "image/png");
        } catch (Exception e) {
            return null;
        }
    }
}
