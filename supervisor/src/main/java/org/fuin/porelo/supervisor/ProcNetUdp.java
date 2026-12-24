package org.fuin.porelo.supervisor;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The kernel's tables of UDP sockets, {@code /proc/net/udp} and {@code /proc/net/udp6}, read as
 * {@link ProcNetTcp} reads those of TCP, for the owner of the socket a datagram was sent from.
 *
 * <p>Such a socket need not be connected, nor bound to one address: it is one that has the sender's
 * port, on the sender's address or on every one, and that is connected to the receiver or to
 * nothing.
 *
 * <p>The kernel hands a table out in pieces and finds each next one by counting, so a socket can be
 * passed over when one before it is closed meanwhile. A sender that is not found is therefore
 * looked for again, {@link #READINGS} times in all.
 */
public final class ProcNetUdp implements PeerOwners {

    /** How often the tables are read for a sender that is not found. */
    static final int READINGS = 3;

    private final ProcNetTcp tables;

    /** Reads this process's network namespace's tables. */
    public ProcNetUdp() {
        this(ProcNetTcp.udp());
    }

    /** Constructor with the reader of the tables, for a test. */
    ProcNetUdp(ProcNetTcp tables) {
        this.tables = tables;
    }

    @Override
    public List<Owner> owners(InetSocketAddress peer, InetSocketAddress local) throws IOException {
        return owners(Set.of(peer), local).getOrDefault(peer, List.of());
    }

    @Override
    public Map<InetSocketAddress, List<Owner>> owners(
            Set<InetSocketAddress> peers, InetSocketAddress local) throws IOException {
        final Map<InetSocketAddress, List<Owner>> found = new HashMap<>();
        final Set<InetSocketAddress> missing = new HashSet<>(peers);
        for (int i = 0; i < READINGS && !missing.isEmpty(); i++) {
            found.putAll(tables.senders(missing, local));
            missing.removeAll(found.keySet());
        }
        return found;
    }
}
