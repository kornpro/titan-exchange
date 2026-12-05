package dev.starterkit.core.util;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ImageUtilsTest {
    @Test
    void resizesProportionallyAndWritesPngWithoutUpscaling() throws Exception {
        var encoded = image(80, 40, "jpeg");
        var output = new ByteArrayOutputStream();
        assertEquals(new ImageUtils.Dimensions(20, 10),
                ImageUtils.writePngThumbnail(new ByteArrayInputStream(encoded), output, 20, 3200));
        var thumbnail = ImageIO.read(new ByteArrayInputStream(output.toByteArray()));
        assertEquals(20, thumbnail.getWidth());
        assertEquals(10, thumbnail.getHeight());
        assertEquals(new ImageUtils.Dimensions(80, 40),
                ImageUtils.writePngThumbnail(new ByteArrayInputStream(encoded), output, 100, 3200));
    }

    @Test
    void rejectsUnsupportedContentAndLimitsDimensionsBeforeDecoding() throws Exception {
        var output = new ByteArrayOutputStream();
        assertThrows(ImageUtils.UnsupportedImageException.class,
                () -> ImageUtils.writePngThumbnail(new ByteArrayInputStream(new byte[]{1}), output, 10, 100));
        var encoded = image(11, 10, "png");
        assertThrows(ImageUtils.ImageTooLargeException.class,
                () -> ImageUtils.writePngThumbnail(new ByteArrayInputStream(encoded), output, 10, 100));
        assertEquals(0, output.size());
    }

    private byte[] image(int width, int height, String format) throws Exception {
        var output = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), format, output));
        return output.toByteArray();
    }
}
