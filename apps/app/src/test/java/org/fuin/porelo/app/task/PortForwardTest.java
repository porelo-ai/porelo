package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assumptions.assumeThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.StandardProtocolFamily;
import java.nio.channels.ServerSocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link PortForward}: the host's half of a task's forwarded port listens on {@code
 * 127.0.0.1} and {@code ::1} and never on the wildcard address, refuses a port below 1024 or one
 * already taken by name, says what a page from it can do before it says where it is, and journals
 * both ends.
 */
class PortForwardTest {

    @TempDir Path dir;

    private static boolean ipv6() {
        try {
            return java.net.NetworkInterface.getByInetAddress(InetAddress.ofLiteral("::1")) != null;
        } catch (IOException ex) {
            return false;
        }
    }

    @Test
    void listensOnBothLoopbackAddressesAndNeverOnTheWildcard() throws Exception {
        assumeThat(ipv6()).as("this machine has IPv6 loopback").isTrue();
        try (PortForward.Listeners listeners = PortForward.listen(0, () -> true)) {
            assertThat(listeners.addresses())
                    .allSatisfy(
                            address -> {
                                assertThat(address.getAddress().isAnyLocalAddress())
                                        .as("%s is not the wildcard", address)
                                        .isFalse();
                                assertThat(address.getAddress().isLoopbackAddress())
                                        .as("%s is loopback", address)
                                        .isTrue();
                                assertThat(address.getPort()).isEqualTo(listeners.port());
                            })
                    .extracting(address -> address.getAddress().getHostAddress())
                    .containsExactly("127.0.0.1", "0:0:0:0:0:0:0:1");
        }
    }

    @Test
    void listensOnIpv4LoopbackAloneWhereTheMachineHasNoIpv6Loopback() throws Exception {
        try (PortForward.Listeners listeners = PortForward.listen(0, () -> false)) {
            assertThat(listeners.addresses())
                    .extracting(address -> address.getAddress().getHostAddress())
                    .containsExactly("127.0.0.1");
        }
    }

    @Test
    void refusesAPortBelow1024ByName() {
        assertThatThrownBy(() -> PortForward.listen(80, () -> true))
                .isInstanceOf(PortForward.Refused.class)
                .hasMessageContaining("local port 80 is below 1024");
        assertThatThrownBy(() -> PortForward.checkLocalPort(70000))
                .isInstanceOf(PortForward.Refused.class)
                .hasMessageContaining("local port 70000 is not a port");
    }

    @Test
    void takesATasksPortBelow1024ButNotOneThatIsNoPort() throws Exception {
        PortForward.checkTaskPort(80);
        assertThatThrownBy(() -> PortForward.checkTaskPort(0))
                .isInstanceOf(PortForward.Refused.class)
                .hasMessageContaining("the task's port 0 is not a port");
    }

    @Test
    void refusesAPortTakenOnIpv4LoopbackByName() throws Exception {
        try (ServerSocketChannel taken = ServerSocketChannel.open(StandardProtocolFamily.INET)) {
            taken.bind(new InetSocketAddress(InetAddress.ofLiteral("127.0.0.1"), 0));
            final int port = ((InetSocketAddress) taken.getLocalAddress()).getPort();

            assertThatThrownBy(() -> PortForward.listen(port, () -> true))
                    .isInstanceOf(PortForward.Refused.class)
                    .hasMessageContaining("local port " + port + " is taken on 127.0.0.1");
        }
    }

    @Test
    void refusesAPortTakenOnIpv6LoopbackAndGivesTheIpv4OneBack() throws Exception {
        assumeThat(ipv6()).as("this machine has IPv6 loopback").isTrue();
        try (ServerSocketChannel taken = ServerSocketChannel.open(StandardProtocolFamily.INET6)) {
            taken.bind(new InetSocketAddress(InetAddress.ofLiteral("::1"), 0));
            final int port = ((InetSocketAddress) taken.getLocalAddress()).getPort();

            assertThatThrownBy(() -> PortForward.listen(port, () -> true))
                    .isInstanceOf(PortForward.Refused.class)
                    .hasMessageContaining("local port " + port + " is taken on ::1");
            // Half a forward is not left behind: the IPv4 port is free again.
            try (ServerSocketChannel again =
                    ServerSocketChannel.open(StandardProtocolFamily.INET)) {
                again.bind(new InetSocketAddress(InetAddress.ofLiteral("127.0.0.1"), port));
            }
        }
    }

    @Test
    void saysWhatAPageCanDoBeforeItSaysTheAddress() {
        final StringWriter said = new StringWriter();
        PortForward.announce(
                new PrintWriter(said),
                "porelo-accept_web",
                8080,
                List.of(
                        new InetSocketAddress(InetAddress.ofLiteral("127.0.0.1"), 8080),
                        new InetSocketAddress(InetAddress.ofLiteral("::1"), 8080)),
                dir.resolve("ports.log"));
        final String text = said.toString();

        assertThat(text)
                .contains("runs the agent's code in your browser")
                .contains("with your network and past the task's egress policy")
                .contains(
                        "http://127.0.0.1:8080 and http://[::1]:8080 -> port 8080 in"
                                + " porelo-accept_web");
        assertThat(text.indexOf(PortForward.WARNING))
                .as("the warning comes first")
                .isZero()
                .isLessThan(text.indexOf("http://"));
    }

    @Test
    void journalsWhoOpenedItAndBothEnds() throws IOException {
        final Path journal = dir.resolve("state").resolve("ports.log");
        final List<InetSocketAddress> ends =
                List.of(
                        new InetSocketAddress(InetAddress.ofLiteral("127.0.0.1"), 18080),
                        new InetSocketAddress(InetAddress.ofLiteral("::1"), 18080));

        PortForward.journal(
                journal, PortForward.line("opened", "porelo-accept_web", 8080, ends, "task port"));
        PortForward.journal(
                journal, PortForward.line("closed", "porelo-accept_web", 8080, ends, "signal"));

        assertThat(Files.readAllLines(journal))
                .hasSize(2)
                .satisfiesExactly(
                        opened ->
                                assertThat(opened)
                                        .contains(" opened ")
                                        .contains(" user=" + System.getProperty("user.name") + " ")
                                        .contains(" task=porelo-accept_web ")
                                        .contains(" task-port=8080 ")
                                        .contains(" local=127.0.0.1:18080,[::1]:18080 ")
                                        .contains(
                                                " "
                                                        + PortForward.identity(
                                                                ProcessHandle.current())
                                                        + " via=task port"),
                        closed -> assertThat(closed).contains(" closed ").endsWith(" via=signal"));
    }

    @Test
    void namesTheHostsHalfByItsIdAndStartTime() {
        assertThat(PortForward.identity(ProcessHandle.current()))
                .matches("pid=" + ProcessHandle.current().pid() + " started=[0-9a-f-]{36}/\\d+");
    }

    @Test
    void createsTheJournalOwnerOnly() throws IOException {
        final Path journal = dir.resolve("state").resolve("ports.log");

        PortForward.journal(journal, "marker");

        assertThat(
                        java.nio.file.attribute.PosixFilePermissions.toString(
                                Files.getPosixFilePermissions(journal)))
                .isEqualTo("rw-------");
    }

    @Test
    void refusesAJournalThatIsALink() throws IOException {
        final Path elsewhere = Files.writeString(dir.resolve("elsewhere.txt"), "marker");
        final Path journal = Files.createDirectories(dir.resolve("state")).resolve("ports.log");
        Files.createSymbolicLink(journal, elsewhere);

        assertThatThrownBy(() -> PortForward.journal(journal, "opened"))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> PortForward.unclosed(journal, "porelo-accept_web", 8080))
                .isInstanceOf(IOException.class);
        assertThat(elsewhere).hasContent("marker");
    }

    private static final List<InetSocketAddress> ENDS =
            List.of(new InetSocketAddress(InetAddress.ofLiteral("127.0.0.1"), 18080));

    /** A clock the test moves by hand. */
    private static final class Clock implements java.util.function.Supplier<java.time.Instant> {

        private java.time.Instant now = java.time.Instant.parse("2026-01-01T10:00:00Z");

        @Override
        public java.time.Instant get() {
            return now;
        }
    }

    @Test
    void journalsARefusedPeerByItsUidAndNothingItSent() throws IOException {
        final Path journal = dir.resolve("state").resolve("ports.log");
        final PortForward.Refusals refusals =
                new PortForward.Refusals(
                        journal, "porelo-accept_web", 8080, ENDS, new Clock(), ex -> {});

        refusals.accept("1001");

        assertThat(Files.readAllLines(journal))
                .singleElement()
                .satisfies(
                        line ->
                                assertThat(line)
                                        .startsWith("2026-01-01T10:00:00Z refused ")
                                        .contains(" task=porelo-accept_web ")
                                        .contains(" task-port=8080 ")
                                        .contains(" local=127.0.0.1:18080 ")
                                        .endsWith(" peer=1001 unjournaled=0"));
        assertThat(PortForward.unclosed(journal, "porelo-accept_web", 8080))
                .as("a refusal is no forward opened")
                .isEmpty();
    }

    @Test
    void journalsOneLinePerPeerAndMinuteAndCountsTheRest() throws IOException {
        final Path journal = dir.resolve("state").resolve("ports.log");
        final Clock clock = new Clock();
        final PortForward.Refusals refusals =
                new PortForward.Refusals(journal, "porelo-accept_web", 8080, ENDS, clock, ex -> {});

        for (int each = 0; each < 1_000; each++) {
            refusals.accept("1001");
        }
        refusals.accept("unknown");
        clock.now = clock.now.plusSeconds(60);
        refusals.accept("1001");

        assertThat(Files.readAllLines(journal))
                .satisfiesExactly(
                        first -> assertThat(first).endsWith(" peer=1001 unjournaled=0"),
                        other -> assertThat(other).endsWith(" peer=unknown unjournaled=999"),
                        next ->
                                assertThat(next)
                                        .startsWith("2026-01-01T10:01:00Z")
                                        .endsWith(" peer=1001 unjournaled=0"));
    }

    @Test
    void journalsAtMostSoManyLinesAMinuteWhateverThePeers() throws IOException {
        final Path journal = dir.resolve("state").resolve("ports.log");
        final PortForward.Refusals refusals =
                new PortForward.Refusals(
                        journal, "porelo-accept_web", 8080, ENDS, new Clock(), ex -> {});

        for (int uid = 100_000; uid < 165_536; uid++) {
            refusals.accept(String.valueOf(uid));
        }

        assertThat(Files.readAllLines(journal))
                .as("a flood from many uids, as one account's own user namespace holds")
                .hasSize(PortForward.Refusals.LINES_PER_MINUTE);
    }

    @Test
    void saysWhenARefusalCannotBeJournaled() throws IOException {
        final Path elsewhere = Files.writeString(dir.resolve("elsewhere.txt"), "marker");
        final Path journal = Files.createDirectories(dir.resolve("state")).resolve("ports.log");
        Files.createSymbolicLink(journal, elsewhere);
        final List<IOException> failed = new java.util.ArrayList<>();
        final PortForward.Refusals refusals =
                new PortForward.Refusals(
                        journal, "porelo-accept_web", 8080, ENDS, new Clock(), failed::add);

        refusals.accept("1001");

        assertThat(failed).hasSize(1);
        assertThat(elsewhere).hasContent("marker");
    }

    @Test
    void theCloseCarriesTheRefusalsNotJournaledWhenTheFloodStops() throws IOException {
        final Path journal = dir.resolve("state").resolve("ports.log");
        final PortForward.Refusals refusals =
                new PortForward.Refusals(
                        journal, "porelo-accept_web", 8080, ENDS, new Clock(), ex -> {});
        for (int each = 0; each < 5; each++) {
            refusals.accept("1001");
        }

        PortForward.journal(
                journal,
                PortForward.closedLine(
                        "porelo-accept_web", 8080, ENDS, refusals.drain(), "signal"));

        assertThat(Files.readAllLines(journal))
                .satisfiesExactly(
                        refused -> assertThat(refused).endsWith(" peer=1001 unjournaled=0"),
                        closed ->
                                assertThat(closed)
                                        .contains(" closed ")
                                        .contains(" task=porelo-accept_web ")
                                        .endsWith(" unjournaled=4 via=signal"));
        assertThat(refusals.drain()).as("counted once").isZero();
    }

    @Test
    void aCloseWithItsCountStillClosesTheOpenedForward() throws IOException {
        final Path journal = dir.resolve("state").resolve("ports.log");
        PortForward.journal(
                journal, PortForward.line("opened", "porelo-accept_web", 8080, ENDS, "task port"));
        PortForward.journal(
                journal, PortForward.closedLine("porelo-accept_web", 8080, ENDS, 3, "signal"));

        assertThat(PortForward.unclosed(journal, "porelo-accept_web", 8080)).isEmpty();
    }
}
