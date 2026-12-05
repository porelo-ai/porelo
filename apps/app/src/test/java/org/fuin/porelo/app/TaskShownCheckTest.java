package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.fuin.porelo.app.base.ShownPicture;
import org.fuin.porelo.app.base.ShownSvg;
import org.fuin.porelo.app.base.TaskShown;
import org.junit.jupiter.api.Test;

/**
 * The store keeps only a picture checked before its lock: a raster kind that is what its bytes say,
 * and an svg only as the cleaner wrote it.
 */
class TaskShownCheckTest {

    /** A PNG as the store keeps one: signature, IHDR with its CRC, a chunk's head; 45 bytes. */
    private static byte[] png(final int width, final int height) {
        final ByteBuffer png = ByteBuffer.allocate(45);
        png.put(new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a, 0, 0, 0, 13})
                .put("IHDR".getBytes(StandardCharsets.US_ASCII))
                .putInt(width)
                .putInt(height);
        return png.array();
    }

    @Test
    void aRasterPictureIsTakenOnlyAsItsBytesSay() {
        final byte[] bytes = png(2, 2);
        assertThat(TaskShown.check(ShownPicture.read(bytes), bytes).read())
                .as("as read")
                .isEqualTo(new ShownPicture.Read("png", 2, 2));
        assertThatThrownBy(() -> TaskShown.check(new ShownPicture.Read("png", 4000, 3000), bytes))
                .as("another size")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TaskShown.check(new ShownPicture.Read("gif", 2, 2), bytes))
                .as("another kind")
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anSvgIsTakenOnlyAsTheCleanerWroteIt() {
        final byte[] raw =
                ("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"40\" height=\"30\">"
                                + "<script>console.log('marker')</script></svg>")
                        .getBytes(StandardCharsets.UTF_8);
        final ShownSvg.Cleaned cleaned = (ShownSvg.Cleaned) ShownSvg.clean(raw, 1024 * 1024);
        assertThatThrownBy(() -> TaskShown.check(cleaned.read(), raw))
                .as("the agent's own bytes")
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(TaskShown.check(cleaned.read(), cleaned.bytes()).read())
                .as("the cleaned bytes")
                .isEqualTo(new ShownPicture.Read("svg", 40, 30));
    }
}
