package org.fuin.porelo.app.messaging;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.UUID;

/**
 * A file Porelo writes for a task's agent into a directory its container mounts.
 *
 * <p>It is staged in that directory and renamed, so the agent never reads half of it. It is never
 * renamed in from outside: on an SELinux host it would keep the host's label, and the agent could
 * no longer read it.
 */
final class GuideFile {

    private GuideFile() {}

    /**
     * Writes a file the agent reads and only the host writes.
     *
     * @param mounted The mounted directory, the host's side of it.
     * @param file The file in it.
     * @param text What it holds.
     * @throws IOException Writing failed; nothing staged is left behind.
     */
    static void put(final Path mounted, final Path file, final String text) throws IOException {
        final Path staged = mounted.resolve(".guide" + UUID.randomUUID() + ".tmp");
        try {
            // The directory is the task's: the file is written as it is made, and its rights are
            // set on no link, so nothing put in its place there leads the host to another file.
            Files.writeString(
                    staged,
                    text,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE);
            Files.getFileAttributeView(
                            staged, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS)
                    .setPermissions(PosixFilePermissions.fromString("rw-r--r--"));
            Files.move(
                    staged,
                    file,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (final IOException | RuntimeException ex) {
            // Left behind, one more piled up at every write, and a mailbox could not be deleted.
            try {
                Files.deleteIfExists(staged);
            } catch (final IOException cleanup) {
                ex.addSuppressed(cleanup);
            }
            throw ex;
        }
    }
}
