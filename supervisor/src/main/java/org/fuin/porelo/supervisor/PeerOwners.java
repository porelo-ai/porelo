package org.fuin.porelo.supervisor;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;

/**
 * Tells which accounts own the far end of a TCP connection made on this machine.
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
     * accepted. It may stop once it found two, since two already cannot be told by.
     *
     * @param peer The accepted connection's far address.
     * @param local The accepted connection's own address.
     * @return The owner of each such socket, in no particular order; none when none is found.
     * @throws IOException If the socket tables cannot be read, hold a line they cannot be told by,
     *     or cannot be looked up now.
     */
    List<Owner> owners(InetSocketAddress peer, InetSocketAddress local) throws IOException;
}
