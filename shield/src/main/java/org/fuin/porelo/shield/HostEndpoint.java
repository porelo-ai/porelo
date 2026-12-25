package org.fuin.porelo.shield;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * One address and port of this host a task may reach, in every security class. It is written into
 * the task's firewall rules, so nothing but a literal address and a real port is taken.
 *
 * @param name What waits there, for a person; no rule holds it.
 * @param address The address the task reaches it at, one IPv4 or IPv6 literal.
 * @param port Its port, from 1 to 65535.
 * @param protocol TCP or UDP.
 */
public record HostEndpoint(String name, String address, int port, Destination.Protocol protocol) {

    private static final int MAX_PORT = 65_535;

    /** Four numbers, or colons with hexadecimal digits: no zone, bracket, range or blank. */
    private static final Pattern LITERAL =
            Pattern.compile("[0-9]{1,3}(\\.[0-9]{1,3}){3}|[0-9A-Fa-f:.]*:[0-9A-Fa-f:.]*");

    /**
     * Refuses anything but one literal address and one port.
     *
     * @throws IllegalArgumentException If the address is no IPv4 or IPv6 literal, or the port is
     *     outside 1 to 65535.
     */
    public HostEndpoint {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(protocol, "protocol");
        literal(address);
        if (port < 1 || port > MAX_PORT) {
            throw new IllegalArgumentException("port " + port + " is not a port");
        }
    }

    /**
     * Returns the rule that lets the task reach this endpoint.
     *
     * @return One line of the ruleset's chain.
     */
    String rule() {
        return family(address)
                + " daddr "
                + address
                + " "
                + protocol.name().toLowerCase(Locale.ROOT)
                + " dport "
                + port
                + " accept";
    }

    /** The word nft matches an address of this kind behind. */
    static String family(final String address) {
        return address.contains(":") ? "ip6" : "ip";
    }

    /**
     * Refuses anything but one address, since it is written into rules as it stands.
     *
     * @param address The address.
     * @return The same address.
     * @throws IllegalArgumentException If it is no IPv4 or IPv6 literal, or an IPv4 address written
     *     as an IPv6 one, whose rule would match nothing.
     */
    static String literal(final String address) {
        Objects.requireNonNull(address, "address");
        try {
            // An IPv4 address written as an IPv6 one is read as IPv4: a packet to it is one, which
            // an ip6 rule never matches.
            if (LITERAL.matcher(address).matches()
                    && InetAddress.ofLiteral(address) instanceof Inet4Address
                            != address.contains(":")) {
                return address;
            }
        } catch (final IllegalArgumentException ex) {
            // Refused below, in the same words.
        }
        throw new IllegalArgumentException(
                "'" + address + "' is not one IPv4 or IPv6 address, so no rule can name it");
    }
}
