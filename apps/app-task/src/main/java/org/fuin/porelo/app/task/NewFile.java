package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Set;

/**
 * Makes a file on this machine that is there whole or not at all, and never takes the place of
 * another.
 */
final class NewFile {

    private static final SecureRandom RANDOM = new SecureRandom();

    /** Writes the content. */
    @FunctionalInterface
    interface Content {
        void to(OutputStream out) throws IOException;
    }

    private NewFile() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Makes it, readable for this account alone.
     *
     * @param file The file, in a folder that is there.
     * @param bytes How large its content has to be.
     * @param sha256 The hash its content has to have, lower-case hex.
     * @param content Writes the content.
     * @throws FileAlreadyExistsException When something is there already.
     * @throws IOException When it cannot be made; nothing of it is left then.
     */
    static void make(final Path file, final long bytes, final String sha256, final Content content)
            throws IOException {
        final byte[] drawn = new byte[8];
        RANDOM.nextBytes(drawn);
        final Path part =
                file.resolveSibling(".porelo-" + HexFormat.of().formatHex(drawn) + ".part");
        final MessageDigest digest = sha256();
        // Made here or refused, so what is removed below is this one's own.
        final FileChannel channel =
                FileChannel.open(
                        part,
                        Set.of(
                                StandardOpenOption.CREATE_NEW,
                                StandardOpenOption.WRITE,
                                LinkOption.NOFOLLOW_LINKS),
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rw-------")));
        try {
            try (channel;
                    OutputStream out =
                            new DigestOutputStream(Channels.newOutputStream(channel), digest)) {
                content.to(out);
                channel.force(true);
                if (channel.size() != bytes
                        || !HexFormat.of().formatHex(digest.digest()).equals(sha256)) {
                    throw new IOException("what was written is not what came out of the task");
                }
            }
            publish(part, file);
        } finally {
            Files.deleteIfExists(part);
        }
    }

    /** A second name for the file, which a rename would give also where something is already. */
    private static void publish(final Path part, final Path file) throws IOException {
        try {
            Files.createLink(file, part);
        } catch (final FileAlreadyExistsException ex) {
            throw ex;
        } catch (final FileSystemException | UnsupportedOperationException ex) {
            throw new IOException(
                    "it cannot be put at "
                            + file
                            + " without the risk of replacing a file, as a file system without"
                            + " hard links cannot; name a folder on another one: "
                            + ex.getMessage(),
                    ex);
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (final NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
