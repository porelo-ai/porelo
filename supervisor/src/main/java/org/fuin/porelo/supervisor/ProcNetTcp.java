package org.fuin.porelo.supervisor;

import java.io.BufferedReader;
import java.io.IOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * The kernel's tables of TCP sockets, {@code /proc/net/tcp} and {@code /proc/net/tcp6}, read for
 * the owner of a connection's far end.
 *
 * <p>Each line names one socket of this network namespace: its own address, its far address, its
 * state, the uid that owns it and its inode. For a connection on loopback both ends are sockets of
 * this machine, so the socket that opened the connection a listener accepted is the line whose own
 * address is the accepted connection's far address, and whose far address is the accepted
 * connection's own.
 *
 * <p>An address is written as the kernel holds it in memory, one 32-bit word at a time in the
 * machine's byte order; a port is written as a number. An IPv4 address an IPv6 socket holds is
 * written mapped ({@code ::ffff:127.0.0.1}) in the IPv6 table, and is read as the IPv4 address, so
 * a client that opened an IPv6 socket to {@code 127.0.0.1} is found too.
 *
 * <p><strong>Bounded.</strong> Another account can make the tables large with sockets of its own,
 * so they are read a line at a time, and only a line whose far port is the listener's is parsed;
 * the read stops at the second distinct socket found, since two cannot be told by. At most {@link
 * #LOOKUPS} lookups run at once; one that cannot start within {@link #WAIT} fails.
 *
 * <p><strong>Owners that tell nothing.</strong> A socket without an owning process, one in
 * time-wait or a request not yet accepted, is written with uid 0 and inode 0: it is found as a
 * socket whose owner is not told, never as root's. A table read while it changes can show one
 * socket twice; lines with the same inode are one socket.
 *
 * <p>Fails closed: a table that cannot be read, or a line that does not read as a socket, is an
 * error rather than a table without that line. Only a missing IPv6 table reads as empty when both
 * addresses are IPv4, since a kernel without IPv6 has no IPv6 socket a peer could hold.
 */
public final class ProcNetTcp implements PeerOwners {

    /** How many lookups run at once, across every relay that shares this reader. */
    static final int LOOKUPS = 2;

    /** How long a lookup waits for its turn before it fails. */
    static final Duration WAIT = Duration.ofMillis(250);

    /** How many fields a socket's line has at least, up to its inode. */
    private static final int FIELDS = 10;

    /** The far port of a socket that is connected to nothing, as a line ends its far address. */
    private static final String NOT_CONNECTED = ":0000";

    /** The field of the state. */
    private static final int STATE = 3;

    /** The field of the uid. */
    private static final int UID = 7;

    /** The field of the inode. */
    private static final int INODE = 9;

    /** The state of a socket in time-wait, which no process owns. */
    private static final int TIME_WAIT = 0x06;

    /** The state of a connection request not yet accepted, which no process owns. */
    private static final int NEW_SYN_RECV = 0x0C;

    private final Path v4;

    private final Path v6;

    private final ByteOrder order;

    private final Semaphore lookups;

    private final Duration wait;

    /** Reads this process's network namespace's tables, in this machine's byte order. */
    public ProcNetTcp() {
        this(
                Path.of("/proc/net/tcp"),
                Path.of("/proc/net/tcp6"),
                ByteOrder.nativeOrder(),
                new Semaphore(LOOKUPS),
                WAIT);
    }

    /**
     * Constructor.
     *
     * @param v4 The IPv4 table.
     * @param v6 The IPv6 table.
     * @param order The byte order the tables' addresses are written in.
     * @param lookups The turns of lookups running at once.
     * @param wait How long a lookup waits for its turn.
     */
    ProcNetTcp(Path v4, Path v6, ByteOrder order, Semaphore lookups, Duration wait) {
        this.v4 = v4;
        this.v6 = v6;
        this.order = order;
        this.lookups = lookups;
        this.wait = wait;
    }

    /** Returns a reader of the tables of UDP sockets, for {@link ProcNetUdp}. */
    static ProcNetTcp udp() {
        return new ProcNetTcp(
                Path.of("/proc/net/udp"),
                Path.of("/proc/net/udp6"),
                ByteOrder.nativeOrder(),
                new Semaphore(LOOKUPS),
                WAIT);
    }

    /**
     * One socket of a table.
     *
     * @param local Its own address.
     * @param remote Its far address.
     * @param state Its state, as the kernel numbers it.
     * @param uid The uid the table names.
     * @param inode Its inode; 0 for a socket no process owns.
     */
    record Entry(
            InetSocketAddress local, InetSocketAddress remote, int state, long uid, long inode) {

        /**
         * Returns whether the uid names the socket's owner: a socket no process owns is written
         * with uid 0.
         *
         * @return {@code false} for inode 0, time-wait and a request not yet accepted.
         */
        boolean told() {
            return inode != 0 && state != TIME_WAIT && state != NEW_SYN_RECV;
        }
    }

    @Override
    public List<Owner> owners(InetSocketAddress peer, InetSocketAddress local) throws IOException {
        return found(Set.of(peer), local, false).getOrDefault(peer, List.of());
    }

    /**
     * Returns the owners of the sockets datagrams can have been sent from, in one reading of tables
     * of UDP sockets: one on every address counts beside one on the sender's, and one connected to
     * nothing beside one connected to the receiver.
     *
     * @param senders Where the datagrams came from.
     * @param receiver The address they were received at.
     * @return The owners by sender, without an entry for a sender that was not found.
     * @throws IOException As {@link #owners(InetSocketAddress, InetSocketAddress)}.
     */
    Map<InetSocketAddress, List<Owner>> senders(
            Set<InetSocketAddress> senders, InetSocketAddress receiver) throws IOException {
        return found(senders, receiver, true);
    }

    private Map<InetSocketAddress, List<Owner>> found(
            Set<InetSocketAddress> peers, InetSocketAddress local, boolean datagrams)
            throws IOException {
        try {
            if (!lookups.tryAcquire(wait.toMillis(), TimeUnit.MILLISECONDS)) {
                throw new IOException(
                        "Too many lookups of a connection's owner at once; this one is refused");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while waiting to look up a connection's owner", ex);
        }
        try {
            final Search search = new Search(peers, local, datagrams);
            scan(v4, search);
            if (!search.full()) {
                try {
                    scan(v6, search);
                } catch (NoSuchFileException ex) {
                    if (normal(local.getAddress()) instanceof Inet6Address
                            || peers.stream()
                                    .anyMatch(
                                            peer ->
                                                    normal(peer.getAddress())
                                                            instanceof Inet6Address)) {
                        throw ex;
                    }
                    // No IPv6 in this kernel, so no IPv6 socket holds an IPv4 peer either.
                }
            }
            return search.owners();
        } finally {
            lookups.release();
        }
    }

    /** What one reading looks for, and what it found so far. */
    private static final class Search {

        private final InetSocketAddress local;

        private final boolean datagrams;

        /** The far port of a line that can be one looked for. */
        private final String farPort;

        private final Map<Integer, Map<InetSocketAddress, Found>> byPort = new HashMap<>();

        /** How many are not found twice yet. */
        private int left;

        Search(Set<InetSocketAddress> peers, InetSocketAddress local, boolean datagrams) {
            this.local = local;
            this.datagrams = datagrams;
            this.farPort = ":" + String.format("%04X", local.getPort());
            this.left = peers.size();
            for (final InetSocketAddress peer : peers) {
                byPort.computeIfAbsent(peer.getPort(), port -> new HashMap<>())
                        .put(peer, new Found());
            }
        }

        boolean wants(String line) throws IOException {
            return farPortIs(line, farPort) || datagrams && farPortIs(line, NOT_CONNECTED);
        }

        void look(Entry entry) {
            final InetSocketAddress remote = entry.remote();
            if (!same(remote, local)
                    && !(datagrams
                            && remote.getPort() == 0
                            && remote.getAddress().isAnyLocalAddress())) {
                return;
            }
            byPort.getOrDefault(entry.local().getPort(), Map.of())
                    .forEach(
                            (peer, found) -> {
                                if (!found.full()
                                        && (same(entry.local(), peer)
                                                || datagrams && onEvery(entry.local(), peer))) {
                                    found.add(entry);
                                    left -= found.full() ? 1 : 0;
                                }
                            });
        }

        /** Whether no further line can change what is told. */
        boolean full() {
            return left == 0;
        }

        Map<InetSocketAddress, List<Owner>> owners() {
            final Map<InetSocketAddress, List<Owner>> owners = new HashMap<>();
            for (final Map<InetSocketAddress, Found> each : byPort.values()) {
                each.forEach(
                        (peer, found) -> {
                            if (!found.owners().isEmpty()) {
                                owners.put(peer, found.owners());
                            }
                        });
            }
            return owners;
        }
    }

    /** The distinct sockets found so far. */
    private static final class Found {

        /** Sockets with an inode, by it: a line read twice is one socket. */
        private final Map<Long, Entry> byInode = new LinkedHashMap<>();

        /** Sockets without one, each its own. */
        private final List<Entry> withoutInode = new ArrayList<>();

        void add(Entry entry) {
            if (entry.inode() == 0) {
                withoutInode.add(entry);
            } else {
                byInode.putIfAbsent(entry.inode(), entry);
            }
        }

        boolean full() {
            return byInode.size() + withoutInode.size() >= 2;
        }

        List<Owner> owners() {
            final List<Owner> owners = new ArrayList<>();
            for (final Entry entry : byInode.values()) {
                owners.add(new Owner(entry.uid(), entry.told()));
            }
            for (final Entry entry : withoutInode) {
                owners.add(new Owner(entry.uid(), false));
            }
            return List.copyOf(owners);
        }
    }

    /** Reads one table a line at a time, until every one looked for was found twice. */
    private void scan(Path table, Search search) throws IOException {
        try (BufferedReader in = Files.newBufferedReader(table, StandardCharsets.US_ASCII)) {
            final String heading = in.readLine();
            if (heading == null || !heading.strip().startsWith("sl")) {
                throw new IOException("A socket table that does not begin with its heading");
            }
            String line;
            while (!search.full() && (line = in.readLine()) != null) {
                if (!line.isBlank() && search.wants(line)) {
                    search.look(row(line, order));
                }
            }
        }
    }

    /**
     * Returns whether a line's far address ends in the given port, without parsing the line.
     *
     * @param line The line.
     * @param farPort {@code :} and the port as four hex digits.
     * @return Whether its third field ends in it.
     * @throws IOException If the line has no third field.
     */
    static boolean farPortIs(String line, String farPort) throws IOException {
        int at = 0;
        int start = 0;
        int end = 0;
        for (int field = 0; field <= 2; field++) {
            while (at < line.length() && Character.isWhitespace(line.charAt(at))) {
                at++;
            }
            start = at;
            while (at < line.length() && !Character.isWhitespace(line.charAt(at))) {
                at++;
            }
            end = at;
            if (start == end) {
                throw new IOException("A socket table's line that does not read: " + line.strip());
            }
        }
        return end - start >= farPort.length()
                && line.regionMatches(true, end - farPort.length(), farPort, 0, farPort.length());
    }

    /**
     * Reads a whole table, for the tests of a line's reading.
     *
     * @param table The table's text, its heading line first.
     * @param order The byte order its addresses are written in.
     * @return Its sockets, in its order.
     * @throws IOException If a line does not read as a socket.
     */
    static List<Entry> parse(String table, ByteOrder order) throws IOException {
        final List<Entry> entries = new ArrayList<>();
        boolean heading = true;
        for (final String line : table.split("\n")) {
            if (line.isBlank()) {
                continue;
            }
            if (heading) {
                heading = false;
                if (!line.strip().startsWith("sl")) {
                    throw new IOException("A socket table that does not begin with its heading");
                }
                continue;
            }
            entries.add(row(line, order));
        }
        if (heading) {
            throw new IOException("A socket table without its heading");
        }
        return List.copyOf(entries);
    }

    /** Reads one line of a table. */
    private static Entry row(String line, ByteOrder order) throws IOException {
        final String trimmed = line.strip();
        final String[] fields = trimmed.split("\\s+");
        if (fields.length < FIELDS || !fields[0].endsWith(":")) {
            throw new IOException("A socket table's line that does not read: " + trimmed);
        }
        try {
            final long uid = Long.parseLong(fields[UID]);
            final long inode = Long.parseLong(fields[INODE]);
            if (uid < 0 || inode < 0 || fields[STATE].length() != 2) {
                throw new NumberFormatException("negative uid or inode, or no state");
            }
            return new Entry(
                    address(fields[1], order),
                    address(fields[2], order),
                    Integer.parseInt(fields[STATE], 16),
                    uid,
                    inode);
        } catch (NumberFormatException ex) {
            throw new IOException("A socket table's line that does not read: " + trimmed, ex);
        }
    }

    /** Reads {@code <hex address>:<hex port>}, the address one 32-bit word at a time. */
    private static InetSocketAddress address(String field, ByteOrder order) {
        final int colon = field.indexOf(':');
        if (colon < 0 || field.indexOf(':', colon + 1) >= 0) {
            throw new NumberFormatException("no single ':' in " + field);
        }
        final String hex = field.substring(0, colon);
        final String port = field.substring(colon + 1);
        if ((hex.length() != 8 && hex.length() != 32) || port.length() != 4) {
            throw new NumberFormatException("not an address and port: " + field);
        }
        final ByteBuffer bytes = ByteBuffer.allocate(hex.length() / 2).order(order);
        for (int word = 0; word < hex.length(); word += 8) {
            bytes.putInt(Integer.parseUnsignedInt(hex.substring(word, word + 8), 16));
        }
        try {
            // An IPv4-mapped IPv6 address comes back as the IPv4 address.
            return new InetSocketAddress(
                    InetAddress.getByAddress(bytes.array()), Integer.parseInt(port, 16));
        } catch (java.net.UnknownHostException ex) {
            throw new NumberFormatException("not an address: " + field);
        }
    }

    private static boolean same(InetSocketAddress one, InetSocketAddress other) {
        return one.getPort() == other.getPort()
                && Arrays.equals(
                        normal(one.getAddress()).getAddress(),
                        normal(other.getAddress()).getAddress());
    }

    /** Returns whether a socket is on every address, the other's among them, and has its port. */
    private static boolean onEvery(InetSocketAddress socket, InetSocketAddress other) {
        return socket.getPort() == other.getPort()
                && socket.getAddress().isAnyLocalAddress()
                && (socket.getAddress() instanceof Inet6Address
                        || !(normal(other.getAddress()) instanceof Inet6Address));
    }

    /** Returns an IPv4-mapped IPv6 address as the IPv4 address it maps, any other as it is. */
    private static InetAddress normal(InetAddress address) {
        final byte[] bytes = address.getAddress();
        if (bytes.length == 16) {
            try {
                return InetAddress.getByAddress(bytes);
            } catch (java.net.UnknownHostException ex) {
                return address;
            }
        }
        return address;
    }
}
