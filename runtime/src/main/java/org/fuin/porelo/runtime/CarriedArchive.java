package org.fuin.porelo.runtime;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import org.fuin.porelo.core.archive.TarEntry;
import org.fuin.porelo.core.archive.TarWriter;

/**
 * Writes a file or a folder of this machine as the archive that root unpacks in a task, all of it
 * below one name.
 *
 * <p>Its rights are not this machine's: the agent is another user than root, whose files they
 * become, so each folder and program is {@code 0755} and every other file {@code 0644}.
 */
final class CarriedArchive {

    /** The one name everything in the archive is or lies below. */
    static final String NAME = "new";

    private static final int OPEN = 0755;

    private static final int PLAIN = 0644;

    private CarriedArchive() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Writes the archive and ends the stream.
     *
     * @param source The file or folder; no link in it is followed, and it is no link itself.
     * @param out Where the archive goes.
     * @throws IOException When something in it cannot be read, is neither file, folder nor link, or
     *     changed while it was read, or the stream takes no more.
     */
    static void write(final Path source, final OutputStream out) throws IOException {
        if (Files.isSymbolicLink(source)) {
            throw new IOException("what is to be carried is a link");
        }
        final int above = raw(source).length();
        try (out) {
            final TarWriter archive = new TarWriter(out);
            Files.walkFileTree(
                    source,
                    new SimpleFileVisitor<>() {

                        private void put(
                                final Path path,
                                final TarEntry.Kind kind,
                                final int mode,
                                final BasicFileAttributes attributes,
                                final String target)
                                throws IOException {
                            archive.put(
                                    new TarEntry(
                                            NAME + raw(path).substring(above),
                                            kind,
                                            mode,
                                            0,
                                            0,
                                            kind == TarEntry.Kind.FILE ? attributes.size() : 0,
                                            Math.max(0, attributes.lastModifiedTime().toMillis())
                                                    / 1000,
                                            target));
                        }

                        @Override
                        public FileVisitResult preVisitDirectory(
                                final Path folder, final BasicFileAttributes attributes)
                                throws IOException {
                            put(folder, TarEntry.Kind.FOLDER, OPEN, attributes, "");
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFile(
                                final Path file, final BasicFileAttributes attributes)
                                throws IOException {
                            if (attributes.isSymbolicLink()) {
                                put(file, TarEntry.Kind.LINK, OPEN, attributes, target(file));
                            } else if (attributes.isRegularFile()) {
                                final boolean program =
                                        Files.getPosixFilePermissions(
                                                        file, LinkOption.NOFOLLOW_LINKS)
                                                .contains(PosixFilePermission.OWNER_EXECUTE);
                                put(
                                        file,
                                        TarEntry.Kind.FILE,
                                        program ? OPEN : PLAIN,
                                        attributes,
                                        "");
                                content(file, attributes.size(), archive);
                            } else {
                                throw new IOException(
                                        "what is to be carried holds a device, a pipe or a socket");
                            }
                            return FileVisitResult.CONTINUE;
                        }
                    });
            archive.end();
        }
    }

    private static void content(final Path file, final long size, final TarWriter archive)
            throws IOException {
        final byte[] buffer = new byte[64 * 1024];
        long left = size;
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            while (left > 0) {
                final int read = in.read(buffer, 0, (int) Math.min(buffer.length, left));
                if (read < 0) {
                    throw new IOException("a file to be carried became shorter while it was read");
                }
                archive.write(buffer, read);
                left -= read;
            }
        }
    }

    private static String target(final Path link) throws IOException {
        final Path target = Files.readSymbolicLink(link);
        return target.isAbsolute() ? raw(target) : raw(Path.of("/").resolve(target)).substring(1);
    }

    /**
     * Returns an absolute path's own bytes, one character for each, as an archive holds a name. The
     * path as text would lose what this machine's language setting has no character for; its URI
     * names every byte.
     */
    private static String raw(final Path path) {
        final String named = path.toUri().getRawPath();
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream(named.length());
        for (int at = 0; at < named.length(); at++) {
            if (named.charAt(at) == '%') {
                bytes.write(Integer.parseInt(named.substring(at + 1, at + 3), 16));
                at += 2;
            } else {
                bytes.write(named.charAt(at));
            }
        }
        final String name = bytes.toString(StandardCharsets.ISO_8859_1);
        // A folder's URI ends in a slash.
        return name.length() > 1 && name.endsWith("/")
                ? name.substring(0, name.length() - 1)
                : name;
    }
}
