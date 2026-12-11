package org.fuin.porelo.shield;

import java.net.InetAddress;
import java.util.Objects;

/**
 * Where a task may or may not connect: a protocol, one literal address and a port.
 *
 * <p>The address is parsed when the destination is made, never resolved: a range would open all of
 * it, and a firewall reads a {@code ;} in its arguments as its next command. One literal address is
 * the only thing a destination ever widens by.
 *
 * @param protocol The protocol.
 * @param address One IPv4 or IPv6 address, as it was given without surrounding blanks.
 * @param port The port, or {@link #EVERY_OPEN_PORT} for each port the task's rules open to an
 *     allowed address.
 */
public record Destination(Protocol protocol, String address, int port) {

    /** The port of a destination that stands for each port the task's rules open. */
    public static final int EVERY_OPEN_PORT = 0;

    private static final int MAX_PORT = 65_535;

    /** A connection's protocol. */
    public enum Protocol {
        /** TCP. */
        TCP,
        /** UDP. */
        UDP
    }

    /**
     * Refuses anything but one literal address and a port.
     *
     * @throws IllegalArgumentException If the address is not exactly one IPv4 or IPv6 address, or
     *     the port is outside 0 to 65535.
     */
    public Destination {
        Objects.requireNonNull(protocol, "protocol");
        address = literal(address);
        if (port < EVERY_OPEN_PORT || port > MAX_PORT) {
            throw new IllegalArgumentException("port " + port + " is not a port");
        }
    }

    /**
     * Returns a TCP destination on each port the task's rules open: what a clearance and a grant
     * name, since neither can name a port.
     *
     * @param address One IPv4 or IPv6 address.
     * @return The destination.
     */
    public static Destination host(final String address) {
        return new Destination(Protocol.TCP, address, EVERY_OPEN_PORT);
    }

    /**
     * Tells whether the address is an IPv6 one.
     *
     * @return {@code true} for IPv6.
     */
    public boolean v6() {
        return address.contains(":");
    }

    private static String literal(final String address) {
        final String stripped = Objects.requireNonNull(address, "address").strip();
        try {
            InetAddress.ofLiteral(stripped);
            return stripped;
        } catch (final IllegalArgumentException ex) {
            throw new IllegalArgumentException(
                    "'"
                            + address
                            + "' is not one address; only a single IPv4 or IPv6"
                            + " address can be allowed or withdrawn",
                    ex);
        }
    }
}
