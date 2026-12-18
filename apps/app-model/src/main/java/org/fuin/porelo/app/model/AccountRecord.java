package org.fuin.porelo.app.model;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.fuin.porelo.app.base.FileLocks;
import org.fuin.porelo.wire.Directories;
import org.fuin.porelo.wire.Json;

/**
 * A file of this account's alone, changed under a lock and replaced whole: a reader sees the file
 * before a change or after it, never a half of one.
 */
final class AccountRecord {

    private static final Set<PosixFilePermission> FOLDER =
            PosixFilePermissions.fromString("rwx------");

    private static final Set<PosixFilePermission> FILE =
            PosixFilePermissions.fromString("rw-------");

    private AccountRecord() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Runs a change while no other process changes the file.
     *
     * @param <T> What it answers.
     * @param file The file, in a folder of its own.
     * @param body The change.
     * @return What it answered.
     * @throws IOException If the file's folder or its lock cannot be made.
     */
    static <T> T changing(final Path file, final FileLocks.Locked<T> body) throws IOException {
        final Path lock = file.resolveSibling("." + stem(file) + ".lock");
        ownFolder(Objects.requireNonNull(file.getParent(), "the record has a folder"));
        own(lock);
        return FileLocks.holding(lock, body);
    }

    /**
     * Replaces the file.
     *
     * @param file The file; {@link #changing} holds its lock.
     * @param content What it holds from now on.
     * @throws IOException If it cannot be written; it is then as it was.
     */
    static void write(final Path file, final Map<String, Object> content) throws IOException {
        final Path staged =
                Files.createTempFile(
                        file.getParent(),
                        "." + stem(file) + ".",
                        ".new",
                        PosixFilePermissions.asFileAttribute(FILE));
        try {
            Files.writeString(staged, Json.write(content) + "\n", StandardCharsets.UTF_8);
            Files.move(
                    staged,
                    file,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    private static String stem(final Path file) {
        return file.getFileName().toString().replaceFirst("\\.json$", "");
    }

    /** Makes the record's folder the account's alone, whatever the umask and whoever made it. */
    private static void ownFolder(final Path folder) throws IOException {
        Directories.create(folder.getParent());
        final FileAttribute<Set<PosixFilePermission>> alone =
                PosixFilePermissions.asFileAttribute(FOLDER);
        try {
            Files.createDirectory(folder, alone);
        } catch (final FileAlreadyExistsException ex) {
            // Made before.
        }
        Files.setPosixFilePermissions(folder, FOLDER);
    }

    private static void own(final Path lock) throws IOException {
        try {
            Files.createFile(lock, PosixFilePermissions.asFileAttribute(FILE));
        } catch (final FileAlreadyExistsException ex) {
            // Made before.
        }
        Files.setPosixFilePermissions(lock, FILE);
    }
}
