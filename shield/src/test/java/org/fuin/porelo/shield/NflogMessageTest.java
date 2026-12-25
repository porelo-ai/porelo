package org.fuin.porelo.shield;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link NflogMessage}.
 *
 * <p>The fixture is not synthetic. It is the raw output of a Linux kernel, captured from NFLOG
 * group 1 inside a real container network namespace while an agent's connections were being dropped
 * by the generated ruleset. A fixture written by hand would only prove that the parser agrees with
 * whoever wrote it. Its prefix attribute was rewritten when the product was renamed, with the
 * length and padding the kernel gives it; every other byte is as the kernel sent it.
 */
class NflogMessageTest {

    private List<byte[]> captured() throws IOException {
        return captured("/nflog/captured.hex");
    }

    private List<byte[]> captured(final String fixture) throws IOException {
        try (InputStream in = getClass().getResourceAsStream(fixture)) {
            assertThat(in).as("fixture " + fixture).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    .lines()
                    .filter(line -> !line.isBlank())
                    .map(line -> HexFormat.of().parseHex(line.strip()))
                    .toList();
        }
    }

    private List<BlockedConnection> parseAll() throws IOException {
        return captured().stream()
                .flatMap(datagram -> NflogMessage.parse(datagram, Instant.EPOCH).stream())
                .toList();
    }

    @Test
    void readsTheDestinationsTheKernelDropped() throws IOException {

        assertThat(parseAll())
                .extracting(BlockedConnection::describe)
                .contains("1.1.1.1:443", "9.9.9.9:80");
    }

    @Test
    void readsTheDestinationBehindTheEthernetHeaderOfAMessageFromAnInterface() throws IOException {
        // Captured the same way, from the rules on the task's interface: each packet begins with
        // the frame's own header there. In order: a router solicitation, a connection over IPv4, a
        // datagram over IPv4 and a connection over IPv6.
        assertThat(
                        captured("/nflog/captured-interface.hex").stream()
                                .flatMap(
                                        datagram ->
                                                NflogMessage.parse(datagram, Instant.EPOCH)
                                                        .stream())
                                .filter(BlockedConnection::worthRecording))
                .extracting(BlockedConnection::describe, BlockedConnection::protocol)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("1.1.1.1:443", BlockedConnection.TCP),
                        org.assertj.core.groups.Tuple.tuple("1.1.1.1:53", BlockedConnection.UDP),
                        org.assertj.core.groups.Tuple.tuple(
                                "2606:4700:4700:0:0:0:0:1111:443", BlockedConnection.TCP));
    }

    @Test
    void aFrameOfAnotherKindOrCutInItsHeaderNamesNoDestination() throws IOException {
        // The kind of the frame, in its thirteenth and fourteenth byte, says what follows: read
        // without it, a frame that only looks like IPv4 would be recorded as a connection.
        final byte[] connection = captured("/nflog/captured-interface.hex").get(1);
        final String hex = HexFormat.of().formatHex(connection);
        final String header = "52540098f2fe6a0bd9ac982a0800";
        assertThat(hex).contains(header + "45");

        assertThat(
                        NflogMessage.parse(
                                HexFormat.of()
                                        .parseHex(
                                                hex.replace(
                                                        header + "45",
                                                        "52540098f2fe6a0bd9ac982a8100" + "45")),
                                Instant.EPOCH))
                .as("a frame behind a VLAN tag")
                .isEmpty();
        // The length of the packet's attribute, cut to eight bytes of the frame.
        final byte[] cut = connection.clone();
        final int at = hex.indexOf(header + "45") / 2 - 4;
        java.nio.ByteBuffer.wrap(cut)
                .order(java.nio.ByteOrder.nativeOrder())
                .putShort(at, (short) 12);
        assertThat(NflogMessage.parse(cut, Instant.EPOCH)).as("a cut header").isEmpty();
    }

    @Test
    void readsTheLogPrefixTheRuleSet() throws IOException {

        // The prefix is how an event is attributed to a rule, and it arrives NUL-padded.
        assertThat(parseAll())
                .isNotEmpty()
                .allSatisfy(
                        event ->
                                assertThat(event.prefix()).isEqualTo(NftRuleset.DROP_PREFIX + " "));
    }

    @Test
    void readsSeveralMessagesFromOneDatagram() throws IOException {

        // The kernel batches events. A parser that stopped after the first would silently lose most
        // of them, and nothing downstream would notice.
        assertThat(
                        captured().stream()
                                .map(datagram -> NflogMessage.parse(datagram, Instant.EPOCH).size())
                                .max(Integer::compareTo))
                .contains(3);
    }

    @Test
    void readsBothAddressFamilies() throws IOException {

        final List<String> destinations =
                parseAll().stream().map(BlockedConnection::destination).toList();

        assertThat(destinations).anyMatch(address -> address.contains("."));
        assertThat(destinations).anyMatch(address -> address.contains(":"));
    }

    @Test
    void readsProtocolAndPortForTcp() throws IOException {

        assertThat(parseAll())
                .filteredOn(event -> "1.1.1.1".equals(event.destination()))
                .isNotEmpty()
                .allSatisfy(
                        event -> {
                            assertThat(event.protocol()).isEqualTo(BlockedConnection.TCP);
                            assertThat(event.port()).isEqualTo(443);
                        });
    }

    @Test
    void groupsRepeatsOfTheSameDestinationUnderOneKey() throws IOException {

        // An agent retrying produces one event per attempt. Prompting for each would make the
        // machine unusable, so the key is what the hub deduplicates on.
        assertThat(
                        parseAll().stream()
                                .filter(event -> "9.9.9.9".equals(event.destination()))
                                .map(BlockedConnection::key)
                                .distinct()
                                .toList())
                .containsExactly("tcp/9.9.9.9/80");
    }

    @Test
    void ignoresRatherThanGuessesAtSomethingItCannotRead() {

        assertThat(NflogMessage.parse(new byte[0], Instant.EPOCH)).isEmpty();
        assertThat(NflogMessage.parse(new byte[] {1, 2, 3}, Instant.EPOCH)).isEmpty();
        // A header claiming more bytes than arrived must not be believed.
        assertThat(
                        NflogMessage.parse(
                                HexFormat.of().parseHex("ff0000000004000000000000000000000a000001"),
                                Instant.EPOCH))
                .isEmpty();
    }

    @Test
    void keepsTheAgentsConnectionsAndDropsTheNamespaceNoise() throws IOException {

        // A container namespace produces router solicitations and multicast listener reports that
        // the default-deny chain drops too. An operator who learns to dismiss prompts is worse than
        // no prompts at all.
        final List<BlockedConnection> worth =
                parseAll().stream().filter(BlockedConnection::worthRecording).toList();

        assertThat(worth).isNotEmpty();
        assertThat(worth)
                .extracting(BlockedConnection::describe)
                .containsOnly("1.1.1.1:443", "9.9.9.9:80");
        assertThat(parseAll()).hasSizeGreaterThan(worth.size());
    }

    @Test
    void classifiesTheAddressesThatAreNamespaceNoise() {

        assertThat(recorded("224.0.0.251", BlockedConnection.UDP)).as("mDNS multicast").isFalse();
        assertThat(recorded("255.255.255.255", BlockedConnection.UDP)).as("broadcast").isFalse();
        assertThat(recorded("ff02:0:0:0:0:0:0:2", BlockedConnection.UDP))
                .as("IPv6 multicast")
                .isFalse();
        assertThat(recorded("fe80:0:0:0:0:0:0:1", BlockedConnection.TCP))
                .as("IPv6 link-local")
                .isFalse();

        assertThat(recorded("1.1.1.1", BlockedConnection.TCP)).as("a real destination").isTrue();
        assertThat(recorded("2606:4700:4700:0:0:0:0:1111", BlockedConnection.TCP))
                .as("a real IPv6 destination")
                .isTrue();
        assertThat(recorded("1.1.1.1", 58)).as("ICMPv6 is not a connection").isFalse();
    }

    @Test
    void passesOnADropToTheHostAsTheTaskReachesIt() {

        // Under pasta the host is a link-local address. A connection to another of its ports is
        // dropped, and the audit trail has to say so: it was missing while a drop to the host's VPN
        // address was there.
        assertThat(recorded("169.254.1.2", BlockedConnection.TCP))
                .as("a drop to another port of the host belongs in the audit trail")
                .isTrue();
    }

    @Test
    void neverAsksAboutTheHostOrALinkLocalAddress() {

        assertThat(BlockedConnection.neverAsked("192.0.2.5"))
                .as("the host's address as podman answered it")
                .accepts("192.0.2.5", " 192.0.2.5 ")
                .as("pasta's host and a cloud's metadata service")
                .accepts("169.254.1.2", "169.254.169.254")
                .as("an ordinary destination is still asked about")
                .rejects("1.1.1.1", "192.0.2.6");
        assertThat(BlockedConnection.neverAsked(null))
                .as("an unknown host still leaves link-local unasked")
                .accepts("169.254.1.2")
                .rejects("1.1.1.1");
    }

    private boolean recorded(String destination, int protocol) {
        return new BlockedConnection("p", protocol, destination, 443, Instant.EPOCH)
                .worthRecording();
    }

    @Test
    void rendersAnEventAsTheLineProtocol() {

        final BlockedConnection event =
                new BlockedConnection(
                        "porelo-drop ", BlockedConnection.TCP, "1.1.1.1", 443, Instant.EPOCH);

        assertThat(event.toJson())
                .contains("\"protocol\":\"tcp\"")
                .contains("\"destination\":\"1.1.1.1\"")
                .contains("\"port\":443");
    }

    @Test
    void readsTheSourcePortThatTellsARetryFromANewAttempt() throws IOException {

        assertThat(parseAll())
                .filteredOn(event -> event.protocol() == BlockedConnection.TCP)
                .isNotEmpty()
                .allSatisfy(event -> assertThat(event.sourcePort()).isPositive());
    }

    @Test
    void stampsAPacketWithTheKernelsTimeWhereTheLogCarriesOne() throws IOException {

        // The kernel batches logged packets, and the time a batch was read made a SYN and its retry
        // two drops at one instant (found on 2026-10-13). One captured message, with the kernel's
        // timestamp attribute added.
        final byte[] first = captured().get(0);
        final java.nio.ByteBuffer original =
                java.nio.ByteBuffer.wrap(first).order(java.nio.ByteOrder.nativeOrder());
        final int length = original.getInt(0);
        final java.nio.ByteBuffer stamped =
                java.nio.ByteBuffer.allocate(length + 20).order(java.nio.ByteOrder.nativeOrder());
        stamped.put(first, 0, length);
        stamped.putShort((short) 20).putShort((short) 3);
        stamped.order(java.nio.ByteOrder.BIG_ENDIAN).putLong(1_791_905_487L).putLong(250_000L);
        stamped.order(java.nio.ByteOrder.nativeOrder()).putInt(0, length + 20);

        assertThat(NflogMessage.parse(stamped.array(), Instant.EPOCH))
                .singleElement()
                .extracting(BlockedConnection::at)
                .isEqualTo(Instant.ofEpochSecond(1_791_905_487L, 250_000_000L));
        assertThat(NflogMessage.parse(first, Instant.EPOCH))
                .first()
                .extracting(BlockedConnection::at)
                .as("no timestamp in the log: the time it was read")
                .isEqualTo(Instant.EPOCH);
    }
}
