package org.fuin.porelo.build.api;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.fuin.porelo.wire.HostSystem;

/**
 * The bound of a socket's whole path, checked before an adapter is started: the system refuses a
 * longer one in words that name neither the path nor what to do.
 */
final class SocketLength {

    private SocketLength() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Refuses a path that is too long for a socket.
     *
     * @param socket The path.
     * @throws BuildReaderException When it is, naming the path and its length.
     */
    static void require(final Path socket) {
        require(socket, HostSystem.current());
    }

    /** Takes the system, for a test. */
    static void require(final Path socket, final HostSystem system) {
        final int length = socket.toString().getBytes(StandardCharsets.UTF_8).length;
        if (length > most(system)) {
            throw new BuildReaderException(
                    "The path of the adapter's socket has "
                            + length
                            + " bytes and the system takes at most "
                            + most(system)
                            + ": "
                            + socket
                            + ". Name a shorter folder for temporary files in "
                            + (system == HostSystem.WINDOWS ? "TEMP" : "TMPDIR")
                            + ".");
        }
    }

    /** What Java takes: less than the system's own field for it holds. */
    static int most(final HostSystem system) {
        return system == HostSystem.MACOS ? 102 : 106;
    }
}
