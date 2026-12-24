package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Harm where it is wrong: a task reaches what listens on this host by a name it was allowed. */
class HostAddressesTest {

    private static final List<HostAddresses.Own> OWN =
            List.of(
                    HostAddresses.Own.of(InetAddress.ofLiteral("198.51.100.7")),
                    HostAddresses.Own.of(InetAddress.ofLiteral("2001:db8::7")),
                    HostAddresses.Own.of(InetAddress.ofLiteral("198.51.100.255")),
                    new HostAddresses.Own(InetAddress.ofLiteral("10.77.4.1"), 22),
                    new HostAddresses.Own(InetAddress.ofLiteral("2001:db8:7::1"), 64));

    @ParameterizedTest
    @ValueSource(
            strings = {
                "127.0.0.1",
                "127.8.9.1",
                "::1",
                "169.254.169.254",
                "169.254.1.2",
                "fe80::1",
                "0.0.0.0",
                "0.1.2.3",
                "::",
                "224.0.0.1",
                "239.1.1.1",
                "ff02::1",
                "255.255.255.255",
                "198.51.100.7",
                "198.51.100.255",
                "2001:db8::7",
                "::ffff:127.0.0.1",
                "::127.0.0.1",
                "64:ff9b::127.0.0.1",
                "64:ff9b::169.254.169.254",
                "::198.51.100.7",
                "64:ff9b::198.51.100.7",
                "10.77.4.1",
                "10.77.7.254",
                "64:ff9b::10.77.5.5",
                "2001:db8:7::ffff"
            })
    void anAddressThatLeadsBackToThisHostIsRefused(final String address) {
        assertThat(HostAddresses.refusal(InetAddress.ofLiteral(address), OWN)).isNotNull();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "203.0.113.5",
                "10.0.0.8",
                "10.77.3.255",
                "10.77.8.0",
                "2001:db8:7:1::1",
                "192.168.1.9",
                "172.16.0.1",
                "2001:db8::8",
                "fd00::1",
                "64:ff9b::203.0.113.5"
            })
    void anyOtherIsNotAPrivateOneIncluded(final String address) {
        assertThat(HostAddresses.refusal(InetAddress.ofLiteral(address), OWN)).isNull();
    }

    @Test
    void thisHostsOwnAddressesAreReadWithTheWholeNetworkOfLoopback() throws Exception {
        assertThat(HostAddresses.own())
                .contains(
                        HostAddresses.Own.of(InetAddress.ofLiteral("127.0.0.1")),
                        new HostAddresses.Own(InetAddress.ofLiteral("127.0.0.1"), 8));
    }
}
