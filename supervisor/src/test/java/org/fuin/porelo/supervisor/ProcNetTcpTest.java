package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import org.fuin.porelo.supervisor.PeerOwners.Owner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link ProcNetTcp}: the kernel's socket tables, read for the owner of a connection's
 * far end, with lines in the form a little-endian x86 kernel writes them.
 */
class ProcNetTcpTest {

    private static final String HEADING =
            "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid"
                    + "  timeout inode\n";

    /** The IPv4 table: a listener of root, and both ends of one connection on 127.0.0.1. */
    private static final String TCP =
            HEADING
                    + "   0: 3600007F:0035 00000000:0000 0A 00000000:00000000 00:00000000 00000000   989        0 16039 1 0000000000000000 100 0 0 10 5\n" // not-a-citation
                    + "   1: 0100007F:1F90 0100007F:B3A2 01 00000000:00000000 00:00000000 00000000  1000        0 52211 1 0000000000000000 20 4 30 10 -1\n" // not-a-citation
                    + "   2: 0100007F:B3A2 0100007F:1F90 01 00000000:00000000 00:00000000 00000000  1001        0 52210 1 0000000000000000 20 4 30 10 -1\n"; // not-a-citation

    /**
     * The IPv6 table: both ends of a connection on {@code ::1}, and the client of one to {@code
     * 127.0.0.1} that an IPv6 socket opened, written mapped.
     */
    private static final String TCP6 =
            "  sl  local_address                         remote_address                        st"
                    + " tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode\n"
                    + "   0: 00000000000000000000000001000000:1F90 00000000000000000000000001000000:EB96 01 00000000:00000000 00:00000000 00000000  1000        0 83961 1 0000000000000000 20 4 28 10 20\n" // not-a-citation
                    + "   1: 00000000000000000000000001000000:EB96 00000000000000000000000001000000:1F90 01 00000000:00000000 02:0000090B 00000000     0        0 83962 2 0000000000000000 20 4 28 10 20\n" // not-a-citation
                    + "   2: 0000000000000000FFFF00000100007F:C001 0000000000000000FFFF00000100007F:1F90 01 00000000:00000000 00:00000000 00000000  1002        0 83970 1 0000000000000000 20 4 28 10 20\n"; // not-a-citation

    /**
     * A client in time-wait toward port 8080: written as the kernel writes a socket no process
     * owns, uid 0 and inode 0.
     */
    private static final String TIME_WAIT =
            "   3: 0100007F:B3A4 0100007F:1F90 06 00000000:00000000 03:00001770 00000000     0        0 0 3 0000000000000000\n"; // not-a-citation

    @TempDir Path dir;

    private static InetSocketAddress at(String address, int port) {
        return new InetSocketAddress(InetAddress.ofLiteral(address), port);
    }

    private ProcNetTcp tables(String v4, String v6) throws IOException {
        return tables(v4, v6, new Semaphore(ProcNetTcp.LOOKUPS));
    }

    private ProcNetTcp tables(String v4, String v6, Semaphore lookups) throws IOException {
        final Path tcp = dir.resolve("tcp");
        final Path tcp6 = dir.resolve("tcp6");
        Files.writeString(tcp, v4);
        Files.writeString(tcp6, v6);
        return new ProcNetTcp(tcp, tcp6, ByteOrder.LITTLE_ENDIAN, lookups, ProcNetTcp.WAIT);
    }

    private static ProcNetTcp.Entry entry(
            InetSocketAddress local, InetSocketAddress remote, int state, long uid, long inode) {
        return new ProcNetTcp.Entry(local, remote, state, uid, inode);
    }

    @Test
    void readsTheIpv4TablesAddressesPortsStatesOwnersAndInodes() throws IOException {
        assertThat(ProcNetTcp.parse(TCP, ByteOrder.LITTLE_ENDIAN))
                .containsExactly(
                        entry(at("127.0.0.54", 53), at("0.0.0.0", 0), 0x0A, 989, 16_039),
                        entry(at("127.0.0.1", 8080), at("127.0.0.1", 45_986), 1, 1000, 52_211),
                        entry(at("127.0.0.1", 45_986), at("127.0.0.1", 8080), 1, 1001, 52_210));
    }

    @Test
    void readsTheIpv6TableAndAMappedIpv4AddressAsTheIpv4Address() throws IOException {
        assertThat(ProcNetTcp.parse(TCP6, ByteOrder.LITTLE_ENDIAN))
                .containsExactly(
                        entry(at("::1", 8080), at("::1", 60_310), 1, 1000, 83_961),
                        entry(at("::1", 60_310), at("::1", 8080), 1, 0, 83_962),
                        entry(at("127.0.0.1", 49_153), at("127.0.0.1", 8080), 1, 1002, 83_970));
    }

    @Test
    void readsAddressesInABigEndianMachinesOrder() throws IOException {
        final String table =
                HEADING
                        + "   0: 7F000001:1F90 7F000001:B3A2 01 00000000:00000000 00:00000000 00000000  1000        0 52211 1 0000000000000000 20 4 30 10 -1\n"; // not-a-citation
        assertThat(ProcNetTcp.parse(table, ByteOrder.BIG_ENDIAN))
                .containsExactly(
                        entry(at("127.0.0.1", 8080), at("127.0.0.1", 45_986), 1, 1000, 52_211));
    }

    @Test
    void findsTheOwnerOfTheSocketThatOpenedTheConnection() throws IOException {
        final ProcNetTcp tables = tables(TCP, TCP6);

        assertThat(tables.owners(at("127.0.0.1", 45_986), at("127.0.0.1", 8080)))
                .as("the client's line, not the accepted socket's own")
                .containsExactly(new Owner(1001, true));
        assertThat(tables.owners(at("::1", 60_310), at("::1", 8080)))
                .as("an IPv6 loopback client of root, which owns it")
                .containsExactly(new Owner(0, true));
        assertThat(tables.owners(at("127.0.0.1", 49_153), at("127.0.0.1", 8080)))
                .as("an IPv6 socket's client of 127.0.0.1, written mapped")
                .containsExactly(new Owner(1002, true));
        assertThat(tables.owners(at("127.0.0.1", 40_000), at("127.0.0.1", 8080)))
                .as("a client gone already")
                .isEmpty();
    }

    @Test
    void tellsEachOfSeveralPeersByItsOwnSocketsAlone() throws IOException {
        // Harm: a lookup of another account is taken for the task's that arrived beside it.
        final String twice =
                TCP
                        + "   3: 0100007F:B3A6 0100007F:1F90 01 00000000:00000000 00:00000000" // not-a-citation
                        + " 00000000  1000        0 52213 1 0000000000000000 20 4 30 10 -1\n"
                        + "   4: 0100007F:B3A6 0100007F:1F90 01 00000000:00000000 00:00000000" // not-a-citation
                        + " 00000000  1001        0 52214 1 0000000000000000 20 4 30 10 -1\n";
        final InetSocketAddress one = at("127.0.0.1", 45_986);
        final InetSocketAddress claimed = at("127.0.0.1", 45_990);
        final InetSocketAddress mapped = at("127.0.0.1", 49_153);
        final InetSocketAddress gone = at("127.0.0.1", 40_000);

        assertThat(
                        tables(twice, TCP6)
                                .owners(Set.of(one, claimed, mapped, gone), at("127.0.0.1", 8080)))
                .isEqualTo(
                        Map.of(
                                one, List.of(new Owner(1001, true)),
                                claimed, List.of(new Owner(1000, true), new Owner(1001, true)),
                                mapped, List.of(new Owner(1002, true))));
    }

    @Test
    void aClientInTimeWaitIsFoundWithoutAToldOwner() throws IOException {
        assertThat(ProcNetTcp.parse(HEADING + TIME_WAIT, ByteOrder.LITTLE_ENDIAN))
                .singleElement()
                .satisfies(entry -> assertThat(entry.told()).isFalse());
        assertThat(
                        tables(TCP + TIME_WAIT, TCP6)
                                .owners(at("127.0.0.1", 45_988), at("127.0.0.1", 8080)))
                .as("uid 0 of a socket no process owns is not root's")
                .containsExactly(new Owner(0, false));
    }

    @Test
    void aSocketWithInode0OrARequestRowIsNeverTold() {
        assertThat(entry(at("127.0.0.1", 1), at("127.0.0.1", 2), 1, 0, 0).told())
                .as("established, yet no process owns it")
                .isFalse();
        assertThat(entry(at("127.0.0.1", 1), at("127.0.0.1", 2), 0x0C, 0, 7).told())
                .as("a connection request not yet accepted")
                .isFalse();
        assertThat(entry(at("127.0.0.1", 1), at("127.0.0.1", 2), 1, 0, 7).told())
                .as("root's own socket")
                .isTrue();
    }

    @Test
    void findsEverySocketThatClaimsToBeTheFarEnd() throws IOException {
        final String twice =
                TCP
                        + "   3: 0100007F:B3A2 0100007F:1F90 01 00000000:00000000 00:00000000" // not-a-citation
                        + " 00000000  1000        0 52212 1 0000000000000000 20 4 30 10 -1\n";

        assertThat(tables(twice, TCP6).owners(at("127.0.0.1", 45_986), at("127.0.0.1", 8080)))
                .containsExactlyInAnyOrder(new Owner(1001, true), new Owner(1000, true));
    }

    @Test
    void countsALineReadTwiceAsOneSocket() throws IOException {
        // A table read while it changes can show a socket twice: the same inode is one socket.
        final String again =
                TCP
                        + "   3: 0100007F:B3A2 0100007F:1F90 01 00000000:00000000 00:00000000" // not-a-citation
                        + " 00000000  1001        0 52210 1 0000000000000000 20 4 30 10 -1\n";

        assertThat(tables(again, TCP6).owners(at("127.0.0.1", 45_986), at("127.0.0.1", 8080)))
                .containsExactly(new Owner(1001, true));
    }

    @Test
    void stopsReadingAtTheSecondSocketFound() throws IOException {
        // A line after the second match that would not read: never reached.
        final String table =
                TCP
                        + "   3: 0100007F:B3A2 0100007F:1F90 01 00000000:00000000 00:00000000" // not-a-citation
                        + " 00000000  1000        0 52212 1 0000000000000000 20 4 30 10 -1\n"
                        + "   4: 0100007F:B3A2 0100007F:1F90 01 broken\n"; // not-a-citation

        assertThat(
                        tables(table, "not read either")
                                .owners(at("127.0.0.1", 45_986), at("127.0.0.1", 8080)))
                .hasSize(2);
    }

    @Test
    void parsesOnlyLinesWhoseFarPortIsTheListeners() throws IOException {
        assertThat(
                        ProcNetTcp.farPortIs(
                                "   2: 0100007F:B3A2 0100007F:1F90 01 x",
                                ":1F90")) // not-a-citation
                .isTrue();
        assertThat(
                        ProcNetTcp.farPortIs(
                                "   2: 0100007F:B3A2 0100007F:1f90 01 x",
                                ":1F90")) // not-a-citation
                .as("hex in either case")
                .isTrue();
        assertThat(
                        ProcNetTcp.farPortIs(
                                "   1: 0100007F:1F90 0100007F:B3A2 01 x",
                                ":1F90")) // not-a-citation
                .as("the listener's port as the own port is not the far port")
                .isFalse();
        assertThatThrownBy(() -> ProcNetTcp.farPortIs("   1: 0100007F:1F90", ":1F90"))
                .as("a line without a far address")
                .isInstanceOf(IOException.class);

        // A line toward another port is not parsed, so it may be anything past its third field.
        final String other =
                TCP + "   3: 0100007F:B3A6 0100007F:1F91 01 not parsed\n"; // not-a-citation
        assertThat(tables(other, TCP6).owners(at("127.0.0.1", 45_986), at("127.0.0.1", 8080)))
                .containsExactly(new Owner(1001, true));
    }

    @Test
    void refusesALookupThatCannotStartWithinItsWait() throws Exception {
        final Semaphore lookups = new Semaphore(1);
        final ProcNetTcp tables = tables(TCP, TCP6, lookups);
        lookups.acquire();

        assertThatThrownBy(() -> tables.owners(at("127.0.0.1", 45_986), at("127.0.0.1", 8080)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("Too many lookups");

        lookups.release();
        assertThat(tables.owners(at("127.0.0.1", 45_986), at("127.0.0.1", 8080)))
                .as("its turn is given back after each lookup")
                .containsExactly(new Owner(1001, true));
        assertThat(lookups.availablePermits()).isEqualTo(1);
    }

    @Test
    void failsOnALineThatDoesNotRead() {
        final String broken =
                TCP
                        + "   3: 0100007F:B3A2 0100007F 01 00000000:00000000 00:00000000 00000000\n"; // not-a-citation

        assertThatThrownBy(() -> ProcNetTcp.parse(broken, ByteOrder.LITTLE_ENDIAN))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("does not read");
        assertThatThrownBy(
                        () ->
                                ProcNetTcp.parse(
                                        TCP.replace("  1001  ", "  x1001 "),
                                        ByteOrder.LITTLE_ENDIAN))
                .as("a uid that is no number")
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> ProcNetTcp.parse("", ByteOrder.LITTLE_ENDIAN))
                .as("an empty table, not even its heading")
                .isInstanceOf(IOException.class);
    }

    @Test
    void failsOnAMatchingLineThatDoesNotRead() throws IOException {
        final String broken = TCP.replace("  1001  ", "  x1001 ");

        assertThatThrownBy(
                        () ->
                                tables(broken, TCP6)
                                        .owners(at("127.0.0.1", 45_986), at("127.0.0.1", 8080)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("does not read");
    }

    @Test
    void failsWhenTheIpv4TableCannotBeRead() throws IOException {
        final Path tcp6 = dir.resolve("tcp6");
        Files.writeString(tcp6, TCP6);
        final ProcNetTcp tables =
                new ProcNetTcp(
                        dir.resolve("missing"),
                        tcp6,
                        ByteOrder.LITTLE_ENDIAN,
                        new Semaphore(ProcNetTcp.LOOKUPS),
                        Duration.ofMillis(250));

        assertThatThrownBy(() -> tables.owners(at("127.0.0.1", 45_986), at("127.0.0.1", 8080)))
                .isInstanceOf(NoSuchFileException.class);
    }

    @Test
    void aMissingIpv6TableHoldsNoIpv6PeerButFailsForOne() throws IOException {
        final Path tcp = dir.resolve("tcp");
        Files.writeString(tcp, TCP);
        final ProcNetTcp tables =
                new ProcNetTcp(
                        tcp,
                        dir.resolve("missing"),
                        ByteOrder.LITTLE_ENDIAN,
                        new Semaphore(ProcNetTcp.LOOKUPS),
                        Duration.ofMillis(250));

        assertThat(tables.owners(at("127.0.0.1", 45_986), at("127.0.0.1", 8080)))
                .as("a kernel without IPv6 has no IPv6 socket an IPv4 peer could hold")
                .containsExactly(new Owner(1001, true));
        assertThatThrownBy(() -> tables.owners(at("::1", 60_310), at("::1", 8080)))
                .as("an IPv6 peer without the IPv6 table cannot be told by")
                .isInstanceOf(NoSuchFileException.class);
    }

    @Test
    void failsWhenTheIpv6TableIsUnreadable() throws IOException {
        final Path tcp = dir.resolve("tcp");
        Files.writeString(tcp, TCP);
        // A directory where the table should be: there, but not readable as a table.
        final Path tcp6 = Files.createDirectory(dir.resolve("tcp6"));
        final ProcNetTcp tables =
                new ProcNetTcp(
                        tcp,
                        tcp6,
                        ByteOrder.LITTLE_ENDIAN,
                        new Semaphore(ProcNetTcp.LOOKUPS),
                        Duration.ofMillis(250));

        assertThatThrownBy(() -> tables.owners(at("127.0.0.1", 45_986), at("127.0.0.1", 8080)))
                .isInstanceOf(IOException.class);
    }
}
