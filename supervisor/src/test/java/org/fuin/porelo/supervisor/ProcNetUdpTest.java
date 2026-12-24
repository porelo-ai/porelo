package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import org.fuin.porelo.supervisor.PeerOwners.Owner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Harm where it is wrong: another account asks which names a task may reach, or the task's own
 * lookups stay without an answer.
 */
class ProcNetUdpTest {

    private static final String HEADING =
            "   sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid"
                    + "  timeout inode ref pointer drops\n";

    private static final InetSocketAddress RECEIVER = at("127.0.0.1", 5300);

    private static final String EVERY = "00000000";

    private static final String LOOPBACK = "0100007F";

    private static final String EVERY6 = "00000000000000000000000000000000";

    @TempDir Path dir;

    private static InetSocketAddress at(final String address, final int port) {
        return new InetSocketAddress(InetAddress.ofLiteral(address), port);
    }

    private static String line(final String local, final String remote, final int uid) {
        return "  7: "
                + local
                + " "
                + remote
                + " 07 00000000:00000000 00:00000000 00000000  "
                + uid
                + "        0 "
                + (4000 + uid)
                + " 2 0000000000000000 0\n";
    }

    private ProcNetUdp tables(final String v4, final String v6) throws Exception {
        return new ProcNetUdp(
                new ProcNetTcp(
                        Files.writeString(dir.resolve("udp"), HEADING + v4),
                        Files.writeString(dir.resolve("udp6"), HEADING + v6),
                        ByteOrder.LITTLE_ENDIAN,
                        new Semaphore(ProcNetTcp.LOOKUPS),
                        ProcNetTcp.WAIT));
    }

    @Test
    void aSenderIsFoundConnectedOrNotAndOnOneAddressOrEvery() throws Exception {
        // 5300 is 14B4, 45986 is B3A2.
        final InetSocketAddress sender = at("127.0.0.1", 45_986);

        for (final String local : new String[] {LOOPBACK, EVERY}) {
            for (final String remote : new String[] {LOOPBACK + ":14B4", EVERY + ":0000"}) {
                assertThat(tables(line(local + ":B3A2", remote, 1000), "").owners(sender, RECEIVER))
                        .as("%s to %s", local, remote)
                        .containsExactly(new Owner(1000, true));
            }
        }
        assertThat(
                        tables("", line(EVERY6 + ":B3A2", EVERY6 + ":0000", 1000))
                                .owners(sender, RECEIVER))
                .as("an IPv6 socket on every address")
                .containsExactly(new Owner(1000, true));
    }

    @Test
    void aSocketThatCannotHaveSentItIsNotTheSender() throws Exception {
        final String others =
                line(LOOPBACK + ":B3A3", EVERY + ":0000", 1)
                        + line("0200007F:B3A2", EVERY + ":0000", 2)
                        + line(LOOPBACK + ":B3A2", LOOPBACK + ":14B5", 3)
                        + line(LOOPBACK + ":B3A2", "0200007F:14B4", 4)
                        + line(LOOPBACK + ":14B4", EVERY + ":0000", 5);

        assertThat(tables(others, "").owners(at("127.0.0.1", 45_986), RECEIVER)).isEmpty();
    }

    @Test
    void twoSocketsThatCanBothHaveSentItAreBothFound() throws Exception {
        final String both =
                line(LOOPBACK + ":B3A2", EVERY + ":0000", 1000)
                        + line(EVERY + ":B3A2", EVERY + ":0000", 1001);

        assertThat(tables(both, "").owners(at("127.0.0.1", 45_986), RECEIVER)).hasSize(2);
    }

    @Test
    void severalSendersAreEachFoundInOneReading() throws Exception {
        final InetSocketAddress one = at("127.0.0.1", 45_986);
        final InetSocketAddress two = at("127.0.0.1", 45_987);
        final InetSocketAddress gone = at("127.0.0.1", 45_988);

        assertThat(
                        tables(
                                        line(LOOPBACK + ":B3A2", EVERY + ":0000", 1000)
                                                + line(EVERY + ":B3A3", EVERY + ":0000", 1001),
                                        line(EVERY6 + ":B3A3", EVERY6 + ":0000", 1002))
                                .owners(Set.of(one, two, gone), RECEIVER))
                .isEqualTo(
                        Map.of(
                                one,
                                List.of(new Owner(1000, true)),
                                two,
                                List.of(new Owner(1001, true), new Owner(1002, true))));
    }

    @Test
    void theTablesOfThisMachineNameTheOwnerOfARealSocket() throws Exception {
        final long own = SameAccount.effectiveUid(Files.readString(Path.of("/proc/self/status")));
        try (DatagramSocket receiver = new DatagramSocket(RECEIVER_ANY);
                DatagramSocket every = new DatagramSocket();
                DatagramSocket connected = new DatagramSocket(RECEIVER_ANY)) {
            final InetSocketAddress to = (InetSocketAddress) receiver.getLocalSocketAddress();
            connected.connect(to);

            for (final int port : new int[] {every.getLocalPort(), connected.getLocalPort()}) {
                assertThat(new ProcNetUdp().owners(at("127.0.0.1", port), to))
                        .containsExactly(new Owner(own, true));
            }
        }
    }

    private static final InetSocketAddress RECEIVER_ANY = at("127.0.0.1", 0);
}
