package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import org.fuin.porelo.app.base.ShownPicture;
import org.junit.jupiter.api.Test;

/**
 * A picture a task shows is read by its bytes alone; its name is display text, its path checked.
 */
class ShownPictureTest {

    private static byte[] bytes(final int... values) {
        final byte[] bytes = new byte[values.length];
        for (int index = 0; index < values.length; index++) {
            bytes[index] = (byte) values[index];
        }
        return bytes;
    }

    @Test
    void readsEachKeptKindAndItsSizeFromItsHeader() {
        // The signature, IHDR with its CRC, and the head of a chunk after it.
        final ByteBuffer png = ByteBuffer.allocate(45);
        png.put(bytes(0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a, 0, 0, 0, 13, 'I', 'H', 'D', 'R'))
                .putInt(1280)
                .putInt(720);
        assertThat(ShownPicture.read(png.array()))
                .as("png")
                .isEqualTo(new ShownPicture.Read("png", 1280, 720));

        final ByteBuffer gif = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
        gif.put("GIF89a".getBytes(StandardCharsets.US_ASCII))
                .putShort((short) 300)
                .putShort((short) 200);
        assertThat(ShownPicture.read(gif.array()))
                .as("gif")
                .isEqualTo(new ShownPicture.Read("gif", 300, 200));

        // SOI, an APP0 of 16 bytes, then SOF0: precision, height 480, width 640, and a byte after.
        final byte[] jpeg = new byte[2 + 18 + 13 + 1];
        System.arraycopy(bytes(0xff, 0xd8, 0xff, 0xe0, 0, 16), 0, jpeg, 0, 6);
        System.arraycopy(bytes(0xff, 0xc0, 0, 11, 8, 0x01, 0xe0, 0x02, 0x80, 3), 0, jpeg, 20, 10);
        assertThat(ShownPicture.read(jpeg))
                .as("jpeg")
                .isEqualTo(new ShownPicture.Read("jpeg", 640, 480));

        final ByteBuffer webp = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN);
        webp.put("RIFF".getBytes(StandardCharsets.US_ASCII))
                .putInt(32)
                .put("WEBPVP8X".getBytes(StandardCharsets.US_ASCII))
                .putInt(10)
                .putInt(0);
        // Canvas width and height less one, 24 bits each.
        webp.put(bytes(0x1f, 0x03, 0x00, 0x57, 0x02, 0x00));
        assertThat(ShownPicture.read(webp.array()))
                .as("webp")
                .isEqualTo(new ShownPicture.Read("webp", 800, 600));
    }

    @Test
    void anythingElseIsNamedByWhatItsBytesAreAndNeverKept() {
        assertThat(
                        ShownPicture.read(
                                "  <!DOCTYPE html><html><script>alert(1)</script>"
                                        .getBytes(StandardCharsets.UTF_8)))
                .as("html named anything")
                .isEqualTo(new ShownPicture.Read("html", null, null));
        assertThat(
                        ShownPicture.read(
                                "<?xml version=\"1.0\"?>\n<svg xmlns=\"http://www.w3.org/2000/svg\"/>"
                                        .getBytes(StandardCharsets.UTF_8)))
                .as("an svg, until it is cleaned")
                .isEqualTo(new ShownPicture.Read("svg", null, null));
        assertThat(ShownPicture.read(bytes(0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a)))
                .as("a png cut before its header")
                .isEqualTo(new ShownPicture.Read("unknown", null, null));
        assertThat(ShownPicture.read(new byte[0]))
                .as("nothing")
                .returns(false, ShownPicture.Read::kept);
    }

    /** A PNG stating its size, {@code length} bytes long. */
    private static byte[] png(final long width, final long height, final int length) {
        final ByteBuffer png = ByteBuffer.allocate(length);
        png.put(bytes(0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a, 0, 0, 0, 13, 'I', 'H', 'D', 'R'))
                .putInt((int) width)
                .putInt((int) height);
        return png.array();
    }

    /** A GIF stating its size, {@code length} bytes long. */
    private static byte[] gif(final int width, final int height, final int length) {
        final ByteBuffer gif = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
        gif.put("GIF89a".getBytes(StandardCharsets.US_ASCII))
                .putShort((short) width)
                .putShort((short) height);
        return gif.array();
    }

    /** A JPEG whose SOF0 states its size, with {@code after} bytes after its frame header. */
    private static byte[] jpeg(final int width, final int height, final int after) {
        final ByteBuffer jpeg = ByteBuffer.allocate(2 + 2 + 17 + after);
        jpeg.put(bytes(0xff, 0xd8, 0xff, 0xc0, 0, 17, 8))
                .putShort((short) height)
                .putShort((short) width)
                .put((byte) 3);
        return jpeg.array();
    }

    /**
     * A WebP of the given chunk, its 10 bytes of fields set by {@code fields}, {@code length} long.
     */
    private static byte[] webp(final String chunk, final int length, final byte[] fields) {
        final ByteBuffer webp = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
        webp.put("RIFF".getBytes(StandardCharsets.US_ASCII))
                .putInt(length - 8)
                .put("WEBP".getBytes(StandardCharsets.US_ASCII))
                .put(chunk.getBytes(StandardCharsets.US_ASCII))
                .putInt(length - 20)
                .put(fields);
        return webp.array();
    }

    private static byte[] vp8x(final int width, final int height, final int length) {
        final int w = width - 1;
        final int h = height - 1;
        return webp("VP8X", length, bytes(0, 0, 0, 0, w, w >> 8, w >> 16, h, h >> 8, h >> 16));
    }

    private static byte[] vp8l(final int width, final int height, final int length) {
        final long bits = (width - 1) | (long) (height - 1) << 14;
        return webp(
                "VP8L",
                length,
                bytes(0x2f, (int) bits, (int) (bits >> 8), (int) (bits >> 16), (int) (bits >> 24)));
    }

    private static byte[] vp8(final int width, final int height, final int length) {
        return webp(
                "VP8 ",
                length,
                bytes(0, 0, 0, 0x9d, 0x01, 0x2a, width, width >> 8, height, height >> 8));
    }

    @Test
    void aPictureWhoseHeaderStatesTooManyPixelsIsItsKindWithoutASizeAndNeverKept() {
        final ShownPicture.Read wide = new ShownPicture.Read("png", null, null);
        assertThat(ShownPicture.read(png(16_385, 1, 64)))
                .as("png, a side too wide")
                .isEqualTo(wide);
        assertThat(ShownPicture.read(png(1, 1L << 31, 64)))
                .as("png, a side past an int")
                .isEqualTo(wide);
        assertThat(ShownPicture.read(png(16_384, 16_384, 64)))
                .as("png, sides within, pixels too many")
                .isEqualTo(wide);
        assertThat(ShownPicture.read(png(10_000, 10_000, 64)))
                .as("png at the pixel bound")
                .isEqualTo(new ShownPicture.Read("png", 10_000, 10_000));
        assertThat(ShownPicture.read(gif(20_000, 1, 32)))
                .as("gif, a side too wide")
                .isEqualTo(new ShownPicture.Read("gif", null, null));
        assertThat(ShownPicture.read(gif(16_384, 16_384, 32)))
                .as("gif, pixels too many")
                .isEqualTo(new ShownPicture.Read("gif", null, null));
        assertThat(ShownPicture.read(jpeg(1, 20_000, 1)))
                .as("jpeg, a side too high")
                .isEqualTo(new ShownPicture.Read("jpeg", null, null));
        assertThat(ShownPicture.read(jpeg(16_000, 16_000, 1)))
                .as("jpeg, pixels too many")
                .isEqualTo(new ShownPicture.Read("jpeg", null, null));
        final ShownPicture.Read webp = new ShownPicture.Read("webp", null, null);
        assertThat(ShownPicture.read(vp8x(16_385, 1, 40))).as("webp VP8X, a side").isEqualTo(webp);
        assertThat(ShownPicture.read(vp8l(16_384, 16_384, 40)))
                .as("webp VP8L, pixels too many")
                .isEqualTo(webp);
        assertThat(ShownPicture.read(vp8(16_383, 16_383, 40)))
                .as("webp VP8, pixels too many")
                .isEqualTo(webp);
        assertThat(ShownPicture.read(vp8(100, 50, 40)))
                .as("webp VP8 within")
                .isEqualTo(new ShownPicture.Read("webp", 100, 50));
    }

    @Test
    void aPictureWhoseBytesEndWithItsHeaderIsItsKindWithoutASizeAndNeverKept() {
        assertThat(ShownPicture.read(png(1, 1, 33)))
                .as("png: the signature and IHDR alone")
                .isEqualTo(new ShownPicture.Read("png", null, null));
        assertThat(ShownPicture.read(gif(1, 1, 13)))
                .as("gif: the header and screen descriptor alone")
                .isEqualTo(new ShownPicture.Read("gif", null, null));
        assertThat(ShownPicture.read(gif(1, 1, 14)))
                .as("gif with a byte after")
                .isEqualTo(new ShownPicture.Read("gif", 1, 1));
        assertThat(ShownPicture.read(jpeg(1, 1, 0)))
                .as("jpeg: SOI and the frame header alone")
                .isEqualTo(new ShownPicture.Read("jpeg", null, null));
        assertThat(ShownPicture.read(jpeg(1, 1, 1)))
                .as("jpeg with a byte after")
                .isEqualTo(new ShownPicture.Read("jpeg", 1, 1));
        assertThat(ShownPicture.read(vp8x(1, 1, 30)))
                .as("webp VP8X alone")
                .isEqualTo(new ShownPicture.Read("webp", null, null));
        assertThat(ShownPicture.read(vp8(1, 1, 30)))
                .as("webp VP8 frame header alone")
                .isEqualTo(new ShownPicture.Read("webp", null, null));
    }

    @Test
    void theAgentsNameIsDisplayTextWithoutPathOrControlCharacters() {
        assertThat(ShownPicture.displayName("/workspace/out/plot‮.png\u0007"))
                .as("last part, no bidi override, no bell")
                .isEqualTo("plot.png");
        assertThat(ShownPicture.displayName("x".repeat(300)))
                .as("cut to the most")
                .hasSize(ShownPicture.MOST_NAME);
        assertThat(ShownPicture.displayName("/workspace/dir/"))
                .as("nothing left")
                .isEqualTo("picture");
    }

    @Test
    void aPathIsOneInTheWorkspaceOrRefusedWithWhy() {
        assertThat(ShownPicture.workspacePath("out/./plot.png").path())
                .as("relative to the workspace")
                .isEqualTo("/workspace/out/plot.png");
        assertThat(ShownPicture.workspacePath("/workspace//plot.png").path())
                .as("absolute, normalized")
                .isEqualTo("/workspace/plot.png");
        assertThat(ShownPicture.workspacePath("/workspace/../etc/passwd").why())
                .as("dots")
                .contains("..");
        assertThat(ShownPicture.workspacePath("/etc/passwd").why()).as("outside").isNotNull();
        assertThat(ShownPicture.workspacePath("/workspace").why())
                .as("the workspace itself")
                .isNotNull();
        assertThat(ShownPicture.workspacePath("a\u0000b").why()).as("NUL").isNotNull();
    }
}
