package org.fuin.porelo.wire;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Set;

/** A record a hook leaves in a task's state directory: lines, whole or not there. */
final class StateRecord {

    private StateRecord() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Writes one, for this account alone, in place of an earlier one.
     *
     * @param state The task's state directory.
     * @param file The record's file name.
     * @param lines Its lines.
     * @throws IOException If it cannot be written.
     */
    static void write(final Path state, final String file, final List<String> lines)
            throws IOException {
        final Path staged = state.resolve("." + file + ".tmp");
        Files.deleteIfExists(staged);
        // Written by a hook, under whatever umask the container runtime has; this says its own.
        try (var channel =
                Files.newByteChannel(
                        staged,
                        Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE),
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rw-------")))) {
            final ByteBuffer text =
                    ByteBuffer.wrap(
                            (String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8));
            while (text.hasRemaining()) {
                channel.write(text);
            }
        }
        Files.move(
                staged,
                state.resolve(file),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE);
    }
}
