package org.fuin.porelo.app.export;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/** Reads and replaces one of the export's files, which only the account can read. */
final class ExportFile {

    private ExportFile() {}

    /**
     * What makes something of a file's content; any exception says that the content is not what
     * Porelo writes.
     */
    @FunctionalInterface
    interface Reading<T> {
        T of(Map<?, ?> content);
    }

    /**
     * Reads the file.
     *
     * @param <T> What it is read as.
     * @param file The file.
     * @param missing What a file that is not there means.
     * @param reading What makes something of it.
     * @return What it holds.
     * @throws IOException It cannot be read, or holds something else than Porelo writes.
     */
    static <T> T read(final Path file, final T missing, final Reading<T> reading)
            throws IOException {
        final String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (final NoSuchFileException ex) {
            return missing;
        } catch (final IOException ex) {
            throw new IOException(file + " cannot be read: " + ex, ex);
        }
        try {
            if (Json.parseExact(text) instanceof Map<?, ?> content) {
                return reading.of(content);
            }
        } catch (final RuntimeException ex) {
            throw new IOException(file + " does not hold what Porelo writes there", ex);
        }
        throw new IOException(file + " does not hold what Porelo writes there");
    }

    /** Replaces the file as a whole. */
    static void write(final Path file, final Map<String, ?> content) throws IOException {
        final Path directory = Directories.create(file.toAbsolutePath().getParent());
        final Path fresh =
                Files.createTempFile(
                        directory,
                        "." + file.getFileName(),
                        ".new",
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rw-------")));
        try {
            try (FileChannel channel = FileChannel.open(fresh, StandardOpenOption.WRITE)) {
                final ByteBuffer bytes =
                        ByteBuffer.wrap(
                                (Json.write(content) + "\n").getBytes(StandardCharsets.UTF_8));
                while (bytes.hasRemaining()) {
                    channel.write(bytes);
                }
                // An empty file after a power cut would stop every destination.
                channel.force(true);
            }
            Files.move(fresh, file, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(fresh);
        }
    }

    /** A text that must be there. */
    static String text(final Map<?, ?> from, final String member) {
        if (from.get(member) instanceof String text) {
            return text;
        }
        throw new IllegalArgumentException("no text: " + member);
    }

    /** A whole number, zero or more, that must be there. */
    static long number(final Map<?, ?> from, final String member) {
        if (from.get(member) instanceof Long number && number >= 0) {
            return number;
        }
        throw new IllegalArgumentException("no number: " + member);
    }

    /** An object, or {@code null} when it is not there. */
    static @Nullable Map<?, ?> object(final Map<?, ?> from, final String member) {
        final Object value = from.get(member);
        if (value == null || value instanceof Map<?, ?>) {
            return (Map<?, ?>) value;
        }
        throw new IllegalArgumentException("no object: " + member);
    }

    /** A line's place, which must be there. */
    static ExportMark mark(final Map<?, ?> from) {
        return new ExportMark(number(from, "number"), text(from, "hash"));
    }
}
