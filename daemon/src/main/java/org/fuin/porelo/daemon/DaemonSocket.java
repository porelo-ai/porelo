package org.fuin.porelo.daemon;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import org.fuin.porelo.app.base.HostVaultOwner;
import org.fuin.porelo.contracts.http.HttpServer;

/**
 * The person's socket: serves the daemon's contracts, and with it end the readings its calls kept
 * and the host vault it owns.
 */
public final class DaemonSocket implements Runnable, AutoCloseable {

    private final HttpServer server;

    private final ReadingSweep sweep;

    private final HostVaultOwner owner;

    private DaemonSocket(
            final HttpServer server, final ReadingSweep sweep, final HostVaultOwner owner) {
        this.server = server;
        this.sweep = sweep;
        this.owner = owner;
    }

    /**
     * Creates the socket; {@link #run()} serves it.
     *
     * @param settings How it is served.
     * @param sweep Releases the readings its calls keep.
     * @param owner The host vault its calls open.
     * @return It.
     * @throws UncheckedIOException If the socket cannot be created.
     */
    static DaemonSocket bind(
            final HttpServer.Settings settings,
            final ReadingSweep sweep,
            final HostVaultOwner owner) {
        try {
            return new DaemonSocket(HttpServer.bind(settings), sweep, owner);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex.getMessage(), ex);
        }
    }

    /**
     * Returns where the socket lies.
     *
     * @return Its path.
     */
    public Path socket() {
        return server.socket();
    }

    /** Serves the socket until it is closed. */
    @Override
    public void run() {
        server.run();
    }

    @Override
    public void close() {
        try {
            server.close();
        } finally {
            try {
                sweep.close();
            } finally {
                owner.close();
            }
        }
    }
}
