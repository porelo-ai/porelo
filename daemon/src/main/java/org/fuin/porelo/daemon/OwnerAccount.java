package org.fuin.porelo.daemon;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import org.fuin.porelo.wire.varlink.Caller;
import org.fuin.porelo.wire.varlink.VarlinkServer;

/**
 * The account the daemon runs as, named once at its start as a server without a source names it: by
 * the owner of its socket's directory, which must be this uid's.
 *
 * <p>The name is the system's own answer for the uid, asked through the C library and so through
 * every account source the machine has configured. When it has none, the system names the uid by
 * its number, and a daemon that cannot name its owner does not start.
 */
final class OwnerAccount {

    private OwnerAccount() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Names the owner from the socket's directory, or the nearest directory above it that exists
     * when the server has not made it yet.
     *
     * @param socket The daemon's socket.
     * @param uid This process's uid.
     * @return The owner.
     * @throws IOException If that directory is a link or not this uid's, or the system has no login
     *     for it.
     */
    static Caller.Owner of(final Path socket, final long uid) throws IOException {
        // Not followed, as the server's own check of its directory is not: a link stops here.
        final LinkOption here = LinkOption.NOFOLLOW_LINKS;
        Path directory = VarlinkServer.directoryOf(socket);
        while (!Files.exists(directory, here)) {
            final Path above = directory.getParent();
            if (above == null) {
                throw new IOException("No directory on the way to " + socket + " exists");
            }
            directory = above;
        }
        if (Files.isSymbolicLink(directory)) {
            throw new IOException(
                    "The directory " + directory + " of the daemon's socket is a link");
        }
        if (!Files.isDirectory(directory, here)) {
            throw new IOException(
                    "The directory " + directory + " of the daemon's socket is no directory");
        }
        final long owner =
                Integer.toUnsignedLong(
                        ((Number) Files.getAttribute(directory, "unix:uid", here)).intValue());
        if (owner != uid) {
            throw new IOException(
                    "The directory " + directory + " of the daemon's socket is not this uid's");
        }
        return named(Files.getOwner(directory, here).getName(), uid);
    }

    /**
     * Takes the system's name for a uid as its login.
     *
     * @param name What the system named the uid.
     * @param uid The uid.
     * @return The owner.
     * @throws IOException If the system named it by its number: it holds no login for it.
     */
    static Caller.Owner named(final String name, final long uid) throws IOException {
        if (name.isBlank() || name.equals(Long.toString(uid))) {
            throw new IOException("The system holds no login for uid " + uid);
        }
        return new Caller.Owner(name);
    }
}
