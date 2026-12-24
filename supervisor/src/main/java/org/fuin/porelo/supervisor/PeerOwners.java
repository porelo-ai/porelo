package org.fuin.porelo.supervisor;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Tells which accounts own the far end of a TCP connection made on this machine, or the socket a
 * datagram was sent from.
 *
 * <p>Read through this interface so that a test can stand in for the kernel's socket tables.
 */
@FunctionalInterface
public interface PeerOwners {

    /**
     * The owner of one socket found.
     *
     * @param uid The uid the table names for it.
     * @param told Whether that uid is the socket's owner at all: a socket the kernel keeps without
     *     an owning process (one in time-wait, or a connection request not yet accepted) is named
     *     with uid 0, which tells nothing.
     */
    record Owner(long uid, boolean told) {}

    /**
     * Returns the owner of every distinct socket of this machine whose own address is {@code peer}
     * and whose far address is {@code local}: the socket that opened the connection a listener
     * accepted, or that sent the datagram. It may stop once it found two, since two already cannot
     * be told by.
     *
     * @param peer The accepted connection's far address.
     * @param local The accepted connection's own address.
     * @return The owner of each such socket, in no particular order; none when none is found.
     * @throws IOException If the socket tables cannot be read, hold a line they cannot be told by,
     *     or cannot be looked up now.
     */
    List<Owner> owners(InetSocketAddress peer, InetSocketAddress local) throws IOException;

    /**
     * Returns the owners for several peers of one receiver, looked up after this was called.
     *
     * @param peers The far addresses.
     * @param local The receiver's own address.
     * @return The owners by peer; a peer no socket was found for has none, or no entry.
     * @throws IOException As for one, and then none of them is told.
     */
    default Map<InetSocketAddress, List<Owner>> owners(
            Set<InetSocketAddress> peers, InetSocketAddress local) throws IOException {
        final Map<InetSocketAddress, List<Owner>> found = new HashMap<>();
        for (final InetSocketAddress peer : peers) {
            found.put(peer, owners(peer, local));
        }
        return found;
    }
}
