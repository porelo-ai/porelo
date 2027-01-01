package org.fuin.porelo.core.archive;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** Writes an archive in the one form that GNU's tar, busybox and Docker's own tools read alike. */
public final class TarWriter {

    private static final int BLOCK = TarReader.BLOCK;

    /** The largest number of eleven digits of 8. */
    private static final long LARGEST_IN_DIGITS = (1L << 33) - 1;

    private final OutputStream out;

    private long left;

    private int filling;

    /**
     * Constructor with the stream.
     *
     * @param out Where the archive goes.
     */
    public TarWriter(final OutputStream out) {
        this.out = out;
    }

    /**
     * Begins an entry, whose content follows with {@link #write}.
     *
     * @param entry Its head.
     * @throws IOException When the stream takes no more.
     */
    public void put(final TarEntry entry) throws IOException {
        done();
        final char type =
                switch (entry.kind()) {
                    case FILE -> '0';
                    case FOLDER -> '5';
                    case LINK -> '2';
                    case HARD_LINK -> '1';
                    case OTHER -> throw new IllegalArgumentException("not passed on");
                };
        final byte[] name =
                bytes(entry.kind() == TarEntry.Kind.FOLDER ? entry.name() + "/" : entry.name());
        final byte[] target = bytes(entry.target());
        longer('K', target);
        longer('L', name);
        head(name, type, entry, target);
        left = entry.size();
        filling = (int) ((BLOCK - left % BLOCK) % BLOCK);
    }

    private static byte[] bytes(final String text) {
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }

    /** Writes a text that has no room in the entry's own head before it. */
    private void longer(final char type, final byte[] text) throws IOException {
        if (text.length <= 100) {
            return;
        }
        final int size = text.length + 1;
        final TarEntry about = new TarEntry("", TarEntry.Kind.FILE, 0644, 0, 0, size, 0, "");
        head(bytes("././@LongLink"), type, about, new byte[0]);
        out.write(text);
        out.write(new byte[1 + (BLOCK - size % BLOCK) % BLOCK]);
    }

    private void head(final byte[] name, final char type, final TarEntry entry, final byte[] target)
            throws IOException {
        final ByteBuffer head = ByteBuffer.allocate(BLOCK);
        head.put(0, name, 0, Math.min(name.length, 100));
        number(head, 100, 8, entry.mode());
        number(head, 108, 8, entry.user());
        number(head, 116, 8, entry.group());
        number(head, 124, 12, entry.size());
        number(head, 136, 12, entry.modified());
        head.put(148, bytes("        "));
        head.put(156, (byte) type);
        head.put(157, target, 0, Math.min(target.length, 100));
        head.put(257, bytes("ustar  \0"));
        int sum = 0;
        for (final byte each : head.array()) {
            sum += each & 0xff;
        }
        head.put(148, bytes(String.format("%06o\0 ", sum)));
        out.write(head.array());
    }

    private static void number(
            final ByteBuffer head, final int at, final int length, final long number) {
        if (number <= Math.min(LARGEST_IN_DIGITS, (1L << 3 * (length - 1)) - 1)) {
            head.put(at, bytes(String.format("%0" + (length - 1) + "o\0", number)));
            return;
        }
        long rest = number;
        for (int i = at + length - 1; i > at; i--) {
            head.put(i, (byte) rest);
            rest >>>= 8;
        }
        head.put(at, (byte) 0x80);
    }

    /**
     * Writes content of the entry begun.
     *
     * @param bytes Holds it, from the first byte on.
     * @param length How many bytes of it are written.
     * @throws IOException When the stream takes no more.
     */
    public void write(final byte[] bytes, final int length) throws IOException {
        if (length > left) {
            throw new IllegalArgumentException("more than the entry's size");
        }
        out.write(bytes, 0, length);
        left -= length;
    }

    /**
     * Fills up the last block of an entry whose content is all written.
     *
     * @throws IOException When the stream takes no more.
     */
    public void done() throws IOException {
        if (left != 0) {
            throw new IllegalStateException("an entry is not whole");
        }
        out.write(new byte[filling]);
        filling = 0;
    }

    /**
     * Ends the archive, without which no reader takes it as whole.
     *
     * @throws IOException When the stream takes no more.
     */
    public void end() throws IOException {
        done();
        out.write(new byte[2 * BLOCK]);
        out.flush();
    }
}
