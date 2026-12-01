package org.fuin.porelo.supervisor;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/**
 * Admits a connection to a port on loopback only when the account that opened it is the one this
 * check was made for: the account that runs the forward.
 *
 * <p>A listener on loopback is reached by every account of the machine, so the owner of the
 * connection's far end is looked up in the kernel's socket tables. Fails closed: another uid, no
 * socket found, more than one, one no process owns, an address that is not an IP one, or tables
 * that cannot be read all refuse the connection, and each refusal is told to a listener with the
 * peer's uid, or {@code unknown} where it cannot be told by.
 */
public final class SameAccount implements PortRelay.Admission {

    /** How a refused peer is named whose owner cannot be told. */
    public static final String UNKNOWN = "unknown";

    private final long uid;

    private final PeerOwners owners;

    private final Consumer<String> refused;

    /**
     * Constructor.
     *
     * @param uid The only account admitted.
     * @param owners Where the owner of a connection's far end is looked up.
     * @param refused Told the peer's uid, or {@link #UNKNOWN}, of each refused connection; never
     *     anything the peer sent.
     */
    public SameAccount(long uid, PeerOwners owners, Consumer<String> refused) {
        this.uid = uid;
        this.owners = owners;
        this.refused = refused;
    }

    /**
     * Admits only the account that runs this process, looked up in this machine's socket tables.
     *
     * @param refused Told the peer of each refused connection.
     * @return The check.
     * @throws SupervisorException If this process's own account cannot be read, or is one the
     *     socket tables cannot tell from a socket without an owner: root or the overflow uid.
     */
    public static SameAccount ofThisProcess(Consumer<String> refused) {
        return of(
                Path.of("/proc/self/status"),
                Path.of("/proc/sys/kernel/overflowuid"),
                new ProcNetTcp(),
                refused);
    }

    /**
     * Admits only the account a process status names.
     *
     * <p>Refused for root and for the overflow uid: the socket tables write uid 0 for a socket no
     * process owns, and the overflow uid for an owner outside this user namespace, so neither
     * account can be told from sockets that are not its own.
     *
     * @param status The process's status file.
     * @param overflowuid The file that holds the overflow uid.
     * @param owners Where the owner of a connection's far end is looked up.
     * @param refused Told the peer of each refused connection.
     * @return The check.
     * @throws SupervisorException If either file cannot be read, or the account is root or the
     *     overflow uid.
     */
    static SameAccount of(
            Path status, Path overflowuid, PeerOwners owners, Consumer<String> refused) {
        final long uid;
        try {
            uid = effectiveUid(Files.readString(status, StandardCharsets.US_ASCII));
        } catch (IOException ex) {
            throw new SupervisorException(
                    "Could not read this process's own account from " + status, ex);
        }
        final long overflow;
        try {
            overflow =
                    Long.parseLong(
                            Files.readString(overflowuid, StandardCharsets.US_ASCII).strip());
        } catch (IOException | NumberFormatException ex) {
            throw new SupervisorException(
                    "Could not read the overflow uid from " + overflowuid, ex);
        }
        if (uid == 0) {
            throw new SupervisorException(
                    "This process runs as root, uid 0, which the socket tables also write for a"
                            + " socket no process owns");
        }
        if (uid == overflow) {
            throw new SupervisorException(
                    "This process runs as the overflow uid "
                            + overflow
                            + ", which the socket tables also write for an owner outside this"
                            + " user namespace");
        }
        return new SameAccount(uid, owners, refused);
    }

    /**
     * Reads the effective uid from a process's status.
     *
     * @param status The text of {@code /proc/<pid>/status}.
     * @return The effective uid, the second number of its {@code Uid:} line.
     * @throws IOException If there is no such line, or it does not read.
     */
    static long effectiveUid(String status) throws IOException {
        for (final String line : status.split("\n")) {
            if (line.startsWith("Uid:")) {
                final String[] ids = line.substring("Uid:".length()).strip().split("\\s+");
                try {
                    if (ids.length >= 2) {
                        final long effective = Long.parseLong(ids[1]);
                        if (effective >= 0) {
                            return effective;
                        }
                    }
                } catch (NumberFormatException ex) {
                    throw new IOException("A status whose Uid line does not read: " + line, ex);
                }
                throw new IOException("A status whose Uid line does not read: " + line);
            }
        }
        throw new IOException("A status without a Uid line");
    }

    @Override
    public boolean admits(SocketChannel client) {
        final String peer = peer(client);
        if (peer.equals(String.valueOf(uid))) {
            return true;
        }
        try {
            refused.accept(peer);
        } catch (RuntimeException ex) {
            // The connection is refused either way; a refusal that is not told is not let through.
        }
        return false;
    }

    /** Returns the uid of the connection's far end, or {@link #UNKNOWN}. */
    private String peer(SocketChannel client) {
        try {
            final SocketAddress local = client.getLocalAddress();
            final SocketAddress remote = client.getRemoteAddress();
            if (!(local instanceof InetSocketAddress own)
                    || !(remote instanceof InetSocketAddress far)) {
                return UNKNOWN;
            }
            final List<PeerOwners.Owner> found = owners.owners(far, own);
            // None, two that both claim to be the far end, or one no process owns: none of them
            // can be told by.
            return found.size() == 1 && found.getFirst().told()
                    ? String.valueOf(found.getFirst().uid())
                    : UNKNOWN;
        } catch (IOException | RuntimeException ex) {
            return UNKNOWN;
        }
    }
}
