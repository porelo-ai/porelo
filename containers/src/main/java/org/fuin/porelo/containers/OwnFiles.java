package org.fuin.porelo.containers;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;

/** Files and folders this account alone may read, whole on the disk or not there. */
final class OwnFiles {

    /** The ending of a file that is still being written. */
    static final String STAGED = ".tmp";

    private static final int LARGEST = 4 << 20;

    private static final Set<PosixFilePermission> OTHERS =
            PosixFilePermissions.fromString("---rwxrwx");

    private OwnFiles() {
        throw new UnsupportedOperationException("Utility class");
    }

    private static FileAttribute<Set<PosixFilePermission>> mode(final String mode) {
        return PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(mode));
    }

    /** Makes a folder that is not there yet. */
    static void folder(final Path folder) throws IOException {
        Files.createDirectory(folder, mode("rwx------"));
    }

    /** Refuses a folder that is missing, a link, or open to others. */
    static void requireFolder(final Path folder) throws IOException {
        if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("The folder " + folder + " is missing");
        }
        requireOwn(folder);
    }

    private static void requireOwn(final Path path) throws IOException {
        for (final PosixFilePermission each :
                Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS)) {
            if (OTHERS.contains(each)) {
                throw new IOException(path + " is open to other accounts");
            }
        }
    }

    /** Writes a new file, and fails where one of the name is there already. */
    static void create(final Path file, final byte[] content) throws IOException {
        try (FileChannel channel =
                FileChannel.open(
                        file,
                        Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE),
                        mode("rw-------"))) {
            final ByteBuffer bytes = ByteBuffer.wrap(content);
            while (bytes.hasRemaining()) {
                channel.write(bytes);
            }
            channel.force(true);
        }
    }

    /** Puts a file in place of an earlier one, whole. */
    static void replace(final Path file, final byte[] content) throws IOException {
        final Path staged = file.resolveSibling(file.getFileName() + STAGED);
        Files.deleteIfExists(staged);
        create(staged, content);
        Files.move(
                staged, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /** Reads a file of this account's alone. */
    static byte[] read(final Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("The file " + file + " is missing");
        }
        requireOwn(file);
        try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            final byte[] content = in.readNBytes(LARGEST + 1);
            if (content.length > LARGEST) {
                throw new IOException(file + " is too large");
            }
            return content;
        }
    }
}
