package org.fuin.porelo.app.base;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * What a picture a task shows is, read from its bytes alone, never from its name: a PNG, JPEG, WebP
 * or GIF with its size in pixels from its header, or what else it was read as.
 */
public final class ShownPicture {

    /** The kinds Porelo keeps. */
    public static final java.util.Set<String> KEPT = java.util.Set.of("png", "jpeg", "webp", "gif");

    /** The most code points of a draft's display name. */
    public static final int MOST_NAME = 128;

    /** The most pixels of a kept picture's side, as its header states it. */
    public static final int MOST_SIDE = 16_384;

    /** The most pixels of a kept picture in all, as its header states it. */
    public static final long MOST_PIXELS = 100_000_000L;

    private ShownPicture() {}

    /**
     * What the bytes were read as.
     *
     * @param kind png, jpeg, webp or gif as its bytes were read, kept or not; svg, kept only once
     *     {@link ShownSvg#clean} wrote it anew; otherwise html or unknown.
     * @param width Width in pixels, or {@code null} when not kept.
     * @param height Height in pixels, or {@code null} when not kept.
     */
    public record Read(String kind, @Nullable Integer width, @Nullable Integer height) {

        /**
         * Returns whether Porelo keeps it.
         *
         * @return Whether its kind is one of {@link #KEPT} and its size was read.
         */
        public boolean kept() {
            return KEPT.contains(kind) && width != null && height != null;
        }
    }

    /**
     * Reads what the bytes are, by their magic bytes and their header.
     *
     * @param bytes The file as it was taken.
     * @return Its kind and size; a header that does not parse is {@code unknown}, and a picture
     *     whose header states a size beyond {@link #MOST_SIDE} or {@link #MOST_PIXELS}, or whose
     *     bytes end with the header, is its kind without a size, which Porelo does not keep.
     */
    public static Read read(final byte[] bytes) {
        if (starts(bytes, new int[] {0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a})) {
            // The first chunk is IHDR, 13 bytes long, width and height big-endian.
            if (bytes.length >= 24 && be32(bytes, 8) == 13 && "IHDR".equals(ascii(bytes, 12, 4))) {
                // The signature, IHDR with its CRC, then at least one more chunk's head.
                return sized("png", be32(bytes, 16), be32(bytes, 20), bytes, 33 + 12);
            }
            return unknown();
        }
        if (bytes.length >= 10
                && ("GIF87a".equals(ascii(bytes, 0, 6)) || "GIF89a".equals(ascii(bytes, 0, 6)))) {
            // The header and the logical screen descriptor, then at least one more byte.
            return sized("gif", le16(bytes, 6), le16(bytes, 8), bytes, 13 + 1);
        }
        if (bytes.length >= 12
                && "RIFF".equals(ascii(bytes, 0, 4))
                && "WEBP".equals(ascii(bytes, 8, 4))) {
            return webp(bytes);
        }
        if (starts(bytes, new int[] {0xff, 0xd8, 0xff})) {
            return jpeg(bytes);
        }
        return new Read(textKind(bytes), null, null);
    }

    /**
     * Returns the agent's file name as display text: its last path part, without control, format or
     * separator characters, at most {@link #MOST_NAME} code points; never a path to open.
     *
     * @param path The path the agent gave.
     * @return The cleaned name, {@code picture} when nothing is left.
     */
    public static String displayName(final String path) {
        final String last = path.substring(path.lastIndexOf('/') + 1);
        final StringBuilder kept = new StringBuilder();
        last.codePoints()
                .filter(
                        point ->
                                !Character.isISOControl(point)
                                        && Character.getType(point) != Character.FORMAT
                                        && Character.getType(point) != Character.LINE_SEPARATOR
                                        && Character.getType(point) != Character.PARAGRAPH_SEPARATOR
                                        && Character.getType(point) != Character.SURROGATE
                                        && Character.getType(point) != Character.PRIVATE_USE
                                        && Character.getType(point) != Character.UNASSIGNED)
                .limit(MOST_NAME)
                .forEach(kept::appendCodePoint);
        final String name = kept.toString().strip();
        return name.isEmpty() ? "picture" : name;
    }

    /** Where a task's workspace is in its container. */
    public static final String WORKSPACE = "/workspace";

    /**
     * A path a task gave, as Porelo reads it in the workspace.
     *
     * @param path The absolute, normalized path under {@link #WORKSPACE}, or {@code null} when
     *     refused.
     * @param why Why it was refused, or {@code null}.
     */
    public record WorkspacePath(@Nullable String path, @Nullable String why) {}

    /**
     * Reads a path a task gave as one in its workspace: absolute under {@link #WORKSPACE} or
     * relative to it, no {@code ..}, no NUL or control character, at most 4096 bytes. Whether a
     * link lies on the way is checked where the file is, in the container.
     *
     * @param given What the task gave.
     * @return The path, or why it is refused.
     */
    public static WorkspacePath workspacePath(final String given) {
        if (given.isEmpty()
                || given.getBytes(StandardCharsets.UTF_8).length > 4096
                || given.codePoints().anyMatch(Character::isISOControl)) {
            return new WorkspacePath(null, "not a path in the workspace");
        }
        final String rooted = given.startsWith("/") ? given : WORKSPACE + "/" + given;
        final java.util.List<String> parts = new java.util.ArrayList<>();
        for (final String part : rooted.split("/")) {
            if (part.isEmpty() || ".".equals(part)) {
                continue;
            }
            if ("..".equals(part)) {
                return new WorkspacePath(null, "a path with .. leaves the workspace");
            }
            parts.add(part);
        }
        if (parts.size() < 2 || !WORKSPACE.substring(1).equals(parts.getFirst())) {
            return new WorkspacePath(null, "not a file in the workspace");
        }
        return new WorkspacePath("/" + String.join("/", parts), null);
    }

    private static Read webp(final byte[] bytes) {
        if (bytes.length < 30) {
            return unknown();
        }
        final String chunk = ascii(bytes, 12, 4);
        switch (chunk) {
            case "VP8 " -> {
                // A key frame's start code, then 14 bits of width and of height, little-endian.
                if ((bytes[23] & 0xff) == 0x9d
                        && (bytes[24] & 0xff) == 0x01
                        && (bytes[25] & 0xff) == 0x2a) {
                    return sized(
                            "webp", le16(bytes, 26) & 0x3fff, le16(bytes, 28) & 0x3fff, bytes, 31);
                }
                return unknown();
            }
            case "VP8L" -> {
                if ((bytes[20] & 0xff) != 0x2f) {
                    return unknown();
                }
                final long bits =
                        (bytes[21] & 0xffL)
                                | (bytes[22] & 0xffL) << 8
                                | (bytes[23] & 0xffL) << 16
                                | (bytes[24] & 0xffL) << 24;
                return sized("webp", (bits & 0x3fff) + 1, (bits >> 14 & 0x3fff) + 1, bytes, 26);
            }
            case "VP8X" -> {
                return sized("webp", le24(bytes, 24) + 1, le24(bytes, 27) + 1, bytes, 31);
            }
            default -> {
                return unknown();
            }
        }
    }

    private static Read jpeg(final byte[] bytes) {
        int at = 2;
        while (at + 4 <= bytes.length) {
            if ((bytes[at] & 0xff) != 0xff) {
                return unknown();
            }
            final int marker = bytes[at + 1] & 0xff;
            if (marker == 0xff) {
                // Fill bytes before a marker.
                at++;
                continue;
            }
            if (marker == 0xd8 || marker >= 0xd0 && marker <= 0xd7 || marker == 0x01) {
                at += 2;
                continue;
            }
            if (marker == 0xd9 || marker == 0xda) {
                // The image ended or its data began before a frame header said its size.
                return unknown();
            }
            final int length = be16(bytes, at + 2);
            if (length < 2) {
                return unknown();
            }
            final boolean frame =
                    marker >= 0xc0
                            && marker <= 0xcf
                            && marker != 0xc4
                            && marker != 0xc8
                            && marker != 0xcc;
            if (frame) {
                if (at + 9 > bytes.length) {
                    return unknown();
                }
                // The frame header whole, then at least one more byte.
                return sized(
                        "jpeg",
                        be16(bytes, at + 7),
                        be16(bytes, at + 5),
                        bytes,
                        at + 2 + length + 1);
            }
            at += 2 + length;
        }
        return unknown();
    }

    /** What text that is no picture Porelo keeps reads as, for the refusal. */
    private static String textKind(final byte[] bytes) {
        final int length = Math.min(bytes.length, 1024);
        String head = new String(bytes, 0, length, StandardCharsets.UTF_8);
        if (head.startsWith("﻿")) {
            head = head.substring(1);
        }
        head = head.stripLeading().toLowerCase(Locale.ROOT);
        if (head.startsWith("<?xml")) {
            final int end = head.indexOf("?>");
            head = end < 0 ? "" : head.substring(end + 2).stripLeading();
        }
        while (head.startsWith("<!--")) {
            final int end = head.indexOf("-->");
            head = end < 0 ? "" : head.substring(end + 3).stripLeading();
        }
        if (head.startsWith("<svg") || head.startsWith("<!doctype svg")) {
            return "svg";
        }
        if (head.startsWith("<!doctype html") || head.startsWith("<html")) {
            return "html";
        }
        return "unknown";
    }

    /**
     * Returns the kind with its size, or the kind alone when the size is out of bounds or the bytes
     * end before {@code least}: a header with nothing after it is no picture.
     */
    private static Read sized(
            final String kind,
            final long width,
            final long height,
            final byte[] bytes,
            final int least) {
        if (width < 1
                || height < 1
                || width > MOST_SIDE
                || height > MOST_SIDE
                || width * height > MOST_PIXELS
                || bytes.length < least) {
            return new Read(kind, null, null);
        }
        return new Read(kind, (int) width, (int) height);
    }

    private static Read unknown() {
        return new Read("unknown", null, null);
    }

    private static boolean starts(final byte[] bytes, final int[] magic) {
        if (bytes.length < magic.length) {
            return false;
        }
        for (int index = 0; index < magic.length; index++) {
            if ((bytes[index] & 0xff) != magic[index]) {
                return false;
            }
        }
        return true;
    }

    private static String ascii(final byte[] bytes, final int at, final int length) {
        return new String(bytes, at, length, StandardCharsets.ISO_8859_1);
    }

    private static long be32(final byte[] bytes, final int at) {
        return (bytes[at] & 0xffL) << 24
                | (bytes[at + 1] & 0xffL) << 16
                | (bytes[at + 2] & 0xffL) << 8
                | bytes[at + 3] & 0xffL;
    }

    private static int be16(final byte[] bytes, final int at) {
        return (bytes[at] & 0xff) << 8 | bytes[at + 1] & 0xff;
    }

    private static int le16(final byte[] bytes, final int at) {
        return bytes[at] & 0xff | (bytes[at + 1] & 0xff) << 8;
    }

    private static long le24(final byte[] bytes, final int at) {
        return bytes[at] & 0xffL | (bytes[at + 1] & 0xffL) << 8 | (bytes[at + 2] & 0xffL) << 16;
    }
}
