package org.fuin.porelo.containers;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.fuin.porelo.core.archive.ArchiveRefused;
import org.fuin.porelo.core.archive.TarEntry;
import org.fuin.porelo.core.archive.TarReader;
import org.jspecify.annotations.Nullable;

/**
 * The one plain file an archive holds. An archive with anything else in it, or one this does not
 * read whole, gives no file; the names in it are compared at most, never used.
 *
 * @param bytes How many bytes it has.
 * @param sha256 Their hash, lower-case hex.
 */
public record ArchivedFile(long bytes, String sha256) {

    /** What stands where a plain file was looked for. */
    public enum Kind {
        /** A folder. */
        FOLDER,
        /** A pipe. */
        PIPE,
        /** A device. */
        DEVICE,
        /** Something else. */
        OTHER
    }

    /** The archive holds something else than a plain file. */
    public static final class NotPlain extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final Kind kind;

        NotPlain(final Kind kind) {
            super("the archive holds no plain file");
            this.kind = kind;
        }

        /**
         * Returns what it holds.
         *
         * @return The kind.
         */
        public Kind kind() {
            return kind;
        }
    }

    /** The file is larger than it may be; nothing of its content was read. */
    public static final class TooLarge extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final long bytes;

        TooLarge(final long bytes) {
            super("the file is too large");
            this.bytes = bytes;
        }

        /**
         * Returns how large it is.
         *
         * @return The bytes.
         */
        public long bytes() {
            return bytes;
        }
    }

    /** The archive holds something of another name; nothing of its content was read. */
    public static final class OtherName extends RuntimeException {

        private static final long serialVersionUID = 1L;

        OtherName() {
            super("the archive holds something of another name");
        }
    }

    /**
     * Reads an archive to its end and hands on the content of its one file.
     *
     * @param archive The archive.
     * @param name The name its file must have, without a folder, or {@code null} for any.
     * @param most The most bytes the file may have.
     * @param content Takes the file's bytes.
     * @return What was read.
     * @throws OtherName When what it holds has another name.
     * @throws NotPlain When it holds no plain file.
     * @throws TooLarge When the file has more bytes than it may.
     * @throws EOFException When there is no archive at all.
     * @throws IOException When it is not one this reads, ends early or holds a second entry.
     */
    public static ArchivedFile read(
            final InputStream archive,
            final @Nullable String name,
            final long most,
            final OutputStream content)
            throws IOException {
        final PushbackInputStream in = new PushbackInputStream(archive);
        final int first = in.read();
        if (first < 0) {
            throw new EOFException("nothing was archived");
        }
        in.unread(first);
        try {
            return read(new TarReader(in, true), name, most, content);
        } catch (final ArchiveRefused ex) {
            throw new IOException(ex.getMessage(), ex);
        }
    }

    private static ArchivedFile read(
            final TarReader from,
            final @Nullable String name,
            final long most,
            final OutputStream content)
            throws IOException {
        final TarEntry entry = from.next();
        if (entry == null) {
            throw new NotPlain(Kind.OTHER);
        }
        if (name != null && !name.equals(lastName(entry))) {
            throw new OtherName();
        }
        switch (entry.kind()) {
            case FILE -> {}
            case FOLDER -> throw new NotPlain(Kind.FOLDER);
            case OTHER -> throw new NotPlain(from.pipe() ? Kind.PIPE : Kind.DEVICE);
            case LINK, HARD_LINK -> throw new NotPlain(Kind.OTHER);
        }
        if (entry.size() > most) {
            throw new TooLarge(entry.size());
        }
        final MessageDigest digest = hashing();
        final byte[] buffer = new byte[64 * 1024];
        long bytes = 0;
        int read;
        while ((read = from.read(buffer)) >= 0) {
            content.write(buffer, 0, read);
            digest.update(buffer, 0, read);
            bytes += read;
        }
        if (bytes != entry.size() || from.next() != null) {
            throw new IOException("the archive holds more than one file");
        }
        return new ArchivedFile(bytes, HexFormat.of().formatHex(digest.digest()));
    }

    /** The last name of an entry's path; the reader holds a name's bytes one to a character. */
    private static String lastName(final TarEntry entry) {
        final String path =
                new String(
                        entry.name().getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
        final int end = path.endsWith("/") ? path.length() - 1 : path.length();
        return path.substring(path.lastIndexOf('/', end - 1) + 1, end);
    }

    /**
     * Tells the same of a file that came another way.
     *
     * @param file A file of this machine.
     * @return Its size and hash.
     * @throws IOException When it cannot be read.
     */
    public static ArchivedFile of(final Path file) throws IOException {
        final MessageDigest digest = hashing();
        final byte[] buffer = new byte[64 * 1024];
        long bytes = 0;
        try (InputStream in = Files.newInputStream(file)) {
            int read;
            while ((read = in.read(buffer)) >= 0) {
                digest.update(buffer, 0, read);
                bytes += read;
            }
        }
        return new ArchivedFile(bytes, HexFormat.of().formatHex(digest.digest()));
    }

    private static MessageDigest hashing() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (final NoSuchAlgorithmException ex) {
            throw new IllegalStateException("every Java has SHA-256", ex);
        }
    }
}
