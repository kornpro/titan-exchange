package dev.starterkit.core.util;

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.Set;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

/**
 * Purpose: Decode bounded PNG/JPEG images and create proportionally scaled PNG thumbnails.
 * Dependencies: JDK java.desktop (works in headless mode). Caller limits encoded byte size.
 * Example: ImageUtils.writePngThumbnail(inputStream, pngOutput, 512, 12_000_000).
 */
public final class ImageUtils {
    private static final Set<String> SUPPORTED = Set.of("png", "jpeg");

    private ImageUtils() {}

    public static Dimensions writePngThumbnail(InputStream input, OutputStream output, int maxEdge, long maxPixels)
            throws IOException {
        if (maxEdge < 1 || maxPixels < 1) {
            throw new IllegalArgumentException("Positive thumbnail and pixel limits are required");
        }
        BufferedImage original = read(input, maxPixels);
        try {
            double scale = Math.min(1, (double) maxEdge / Math.max(original.getWidth(), original.getHeight()));
            int width = Math.max(1, (int) Math.round(original.getWidth() * scale));
            int height = Math.max(1, (int) Math.round(original.getHeight() * scale));
            var thumbnail = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            var graphics = thumbnail.createGraphics();
            try {
                graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                graphics.drawImage(original, 0, 0, width, height, null);
            } finally {
                graphics.dispose();
            }
            try {
                if (!ImageIO.write(thumbnail, "png", output)) {
                    throw new IOException("No PNG encoder available");
                }
            } finally {
                thumbnail.flush();
            }
            return new Dimensions(width, height);
        } finally {
            original.flush();
        }
    }

    private static BufferedImage read(InputStream input, long maxPixels) throws IOException {
        try (var stream = new MemoryCacheImageInputStream(input)) {
            var readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) {
                throw new UnsupportedImageException();
            }
            var reader = readers.next();
            try {
                if (!SUPPORTED.contains(reader.getFormatName().toLowerCase(Locale.ROOT))) {
                    throw new UnsupportedImageException();
                }
                reader.setInput(stream, true, true);
                if ((long) reader.getWidth(0) * reader.getHeight(0) > maxPixels) {
                    throw new ImageTooLargeException();
                }
                return reader.read(0);
            } finally {
                reader.dispose();
            }
        }
    }

    public record Dimensions(int width, int height) {}

    public static class UnsupportedImageException extends IOException {
        public UnsupportedImageException() {
            super("Expected a PNG or JPEG image");
        }
    }

    public static class ImageTooLargeException extends IOException {
        public ImageTooLargeException() {
            super("Image exceeds the pixel limit");
        }
    }
}
