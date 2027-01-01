package org.fuin.porelo.core.archive;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** An archive a test writes block by block, so that it can be a wrong one. */
public final class Archive {

    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

    public static byte[] latin(final String text) {
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }

    public Archive file(final String name, final String content) {
        return entry('0', name, "", 0644, latin(content));
    }

    public Archive folder(final String name) {
        return entry('5', name, "", 0755, new byte[0]);
    }

    public Archive entry(
            final char type,
            final String name,
            final String target,
            final int mode,
            final byte[] content) {
        head(type, name, target, mode, content.length, "ustar\00000");
        return raw(content).raw(new byte[(512 - content.length % 512) % 512]);
    }

    /** A head alone, whose size may be a lie. */
    public Archive head(
            final char type,
            final String name,
            final String target,
            final int mode,
            final long size,
            final String form) {
        final byte[] head = new byte[512];
        put(head, 0, name);
        put(head, 100, String.format("%07o", mode));
        put(head, 108, "0002322");
        put(head, 116, "0002322");
        put(head, 124, String.format("%011o", size));
        put(head, 136, "14000000000");
        put(head, 148, "        ");
        head[156] = (byte) type;
        put(head, 157, target);
        put(head, 257, form);
        int sum = 0;
        for (final byte each : head) {
            sum += each & 0xff;
        }
        put(head, 148, String.format("%06o\0 ", sum));
        return raw(head);
    }

    private static void put(final byte[] head, final int at, final String text) {
        System.arraycopy(latin(text), 0, head, at, text.length());
    }

    /** An extension of the entry that follows. */
    public Archive extension(final String key, final String value) {
        return entry('x', "pax", "", 0644, latin(record(key, value)));
    }

    public static String record(final String key, final String value) {
        final String rest = " " + key + "=" + value + "\n";
        int length = rest.length() + 1;
        while (String.valueOf(length).length() + rest.length() != length) {
            length++;
        }
        return length + rest;
    }

    public Archive raw(final byte[] some) {
        bytes.writeBytes(some);
        return this;
    }

    public byte[] open() {
        return bytes.toByteArray();
    }

    public byte[] ended() {
        return raw(new byte[1024]).open();
    }
}
