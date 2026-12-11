package org.fuin.porelo.wire.varlink;

import java.io.IOException;
import java.nio.channels.SocketChannel;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * The same-user rule as a {@link CallerSource}: a connection whose kernel credentials show the
 * server's own user is the {@link Caller.Owner}, every other one is {@link Caller.Unknown}.
 *
 * <p>Bound to the connection: the credentials are read once, when it is accepted.
 *
 * @param reader Reads a connection's kernel credentials.
 * @param owner The account that owns the server, resolved once when the server's program starts.
 */
public record PeerCallerSource(VarlinkServer.PeerReader reader, Caller.Owner owner)
        implements CallerSource {

    /**
     * Checks the parts.
     *
     * @param reader Reads a connection's kernel credentials.
     * @param owner The account that owns the server.
     */
    public PeerCallerSource {
        Objects.requireNonNull(reader, "reader");
        Objects.requireNonNull(owner, "owner");
    }

    @Override
    public Caller of(final SocketChannel channel, final @Nullable Map<String, Object> call)
            throws IOException {
        final VarlinkServer.Peer peer = reader.read(channel);
        if (peer.sameUser()) {
            return owner;
        }
        return new Caller.Unknown("The connection is not of the server's own user");
    }
}
