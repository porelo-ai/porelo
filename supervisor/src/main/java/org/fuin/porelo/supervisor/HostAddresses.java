package org.fuin.porelo.supervisor;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Judges the addresses a name has: the proxy runs in this host's network, so an address that leads
 * back to this host would open to a task what only this host may reach.
 *
 * <p>Compared as raw bytes, once an IPv4 address written as an IPv6 one is unwrapped.
 */
final class HostAddresses {

    /** {@code 64:ff9b::/96}, behind which a gateway reaches the IPv4 address in the last bytes. */
    private static final byte[] NAT64 = {0, 0x64, (byte) 0xff, (byte) 0x9b, 0, 0, 0, 0, 0, 0, 0, 0};

    private static final byte[] MAPPED = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xff, (byte) 0xff};

    private static final byte[] COMPATIBLE = new byte[12];

    private HostAddresses() {}

    /**
     * Addresses that lead back to this host.
     *
     * @param address One of them.
     * @param bits How many of its first bits they share.
     */
    record Own(InetAddress address, int bits) {

        /** That address alone. */
        static Own of(InetAddress address) {
            return new Own(address, address.getAddress().length * 8);
        }

        private boolean holds(byte[] raw) {
            final byte[] own = address.getAddress();
            if (own.length != raw.length) {
                return false;
            }
            for (int i = 0; i < bits; i++) {
                if (((own[i / 8] ^ raw[i / 8]) >> 7 - i % 8 & 1) != 0) {
                    return false;
                }
            }
            return true;
        }
    }

    /**
     * Returns every address of this host as it is now, with the broadcast address of each network
     * it is in. Of an address on a loopback interface the whole network is this host's, as the
     * system treats it.
     *
     * @return The addresses.
     * @throws IOException If they cannot be read.
     */
    static Set<Own> own() throws IOException {
        final Set<Own> own = new HashSet<>();
        for (final NetworkInterface each : NetworkInterface.networkInterfaces().toList()) {
            each.inetAddresses().map(Own::of).forEach(own::add);
            final boolean loopback = each.isLoopback();
            for (final InterfaceAddress network : each.getInterfaceAddresses()) {
                if (network == null) {
                    continue;
                }
                if (loopback) {
                    own.add(new Own(network.getAddress(), network.getNetworkPrefixLength()));
                }
                if (network.getBroadcast() != null) {
                    own.add(Own.of(network.getBroadcast()));
                }
            }
        }
        return own;
    }

    /**
     * Says why the proxy does not connect to an address.
     *
     * @param address The address.
     * @param own This host's own addresses.
     * @return Why, or {@code null} when it may.
     */
    static @Nullable String refusal(InetAddress address, Collection<Own> own) {
        final byte[] sent = address.getAddress();
        final byte[] raw = unwrapped(sent);
        final String special = raw.length == 4 ? v4(raw) : v6(raw);
        if (special != null) {
            return special;
        }
        return own.stream()
                        .anyMatch(
                                each ->
                                        each.holds(raw)
                                                || each.holds(sent)
                                                || Arrays.equals(
                                                        unwrapped(each.address().getAddress()),
                                                        raw))
                ? "an address of this host"
                : null;
    }

    private static @Nullable String v4(byte[] raw) {
        final int first = raw[0] & 0xff;
        if (first == 127) {
            return "a loopback address";
        }
        if (first == 169 && (raw[1] & 0xff) == 254) {
            return "a link-local address";
        }
        if (first == 0) {
            return "an unspecified address";
        }
        if (first >= 224 && first < 240) {
            return "a multicast address";
        }
        return raw[0] == -1 && raw[1] == -1 && raw[2] == -1 && raw[3] == -1
                ? "a broadcast address"
                : null;
    }

    private static @Nullable String v6(byte[] raw) {
        if ((raw[0] & 0xff) == 0xff) {
            return "a multicast address";
        }
        if ((raw[0] & 0xff) == 0xfe && (raw[1] & 0xc0) == 0x80) {
            return "a link-local address";
        }
        for (int i = 0; i < 15; i++) {
            if (raw[i] != 0) {
                return null;
            }
        }
        return raw[15] == 1 ? "a loopback address" : raw[15] == 0 ? "an unspecified address" : null;
    }

    /** The IPv4 address an IPv6 one holds, or the address as it is. */
    private static byte[] unwrapped(byte[] raw) {
        if (raw.length != 16 || v6(raw) != null) {
            return raw;
        }
        final byte[] prefix = Arrays.copyOf(raw, 12);
        return Arrays.equals(prefix, MAPPED)
                        || Arrays.equals(prefix, COMPATIBLE)
                        || Arrays.equals(prefix, NAT64)
                ? Arrays.copyOfRange(raw, 12, 16)
                : raw;
    }
}
