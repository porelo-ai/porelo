package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link SameAccount} with a stand-in for the kernel's socket tables: only the account
 * the check was made for is carried, and every other answer closes the connection before anything
 * reaches the task.
 */
class SameAccountTest {

    private static final long OWN = 1000;

    @TempDir java.nio.file.Path dir;

    private static PeerOwners.Owner told(long uid) {
        return new PeerOwners.Owner(uid, true);
    }

    /** A server standing in for the task's port: it counts each connection it takes. */
    private static ServerSocketChannel task(CountDownLatch taken) throws IOException {
        final ServerSocketChannel server = ServerSocketChannel.open();
        server.bind(new InetSocketAddress(InetAddress.ofLiteral("127.0.0.1"), 0));
        final List<SocketChannel> held = new CopyOnWriteArrayList<>();
        Thread.ofVirtual()
                .start(
                        () -> {
                            try (server) {
                                while (true) {
                                    held.add(server.accept());
                                    taken.countDown();
                                }
                            } catch (IOException ex) {
                                // Closed with the test.
                            }
                        });
        return server;
    }

    private static ServerSocketChannel hostListener() throws IOException {
        final ServerSocketChannel host = ServerSocketChannel.open();
        host.bind(new InetSocketAddress(InetAddress.ofLiteral("127.0.0.1"), 0));
        return host;
    }

    /** What happened to one connection through a relay with the check. */
    private record Outcome(boolean closed, boolean reachedTheTask, List<String> refused) {}

    private static Outcome connectThrough(PeerOwners owners) throws Exception {
        final CountDownLatch taken = new CountDownLatch(1);
        final List<String> refused = new CopyOnWriteArrayList<>();
        try (ServerSocketChannel task = task(taken);
                PortRelay outside =
                        new PortRelay(
                                hostListener(),
                                List.of(task.getLocalAddress()),
                                new SameAccount(OWN, owners, refused::add));
                java.net.Socket client = new java.net.Socket()) {
            Thread.ofVirtual().start(outside);
            client.connect(outside.address(), 5_000);
            client.setSoTimeout(1_000);
            client.getOutputStream()
                    .write("marker\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            boolean closed;
            try {
                closed = client.getInputStream().read() == -1;
            } catch (java.net.SocketTimeoutException ex) {
                // Still carried, waiting for an answer the task's stand-in never gives.
                closed = false;
            } catch (java.net.SocketException ex) {
                // Closed with the line unread, which the kernel answers with a reset.
                closed = true;
            }
            final boolean reached = taken.await(closed ? 500 : 5_000, TimeUnit.MILLISECONDS);
            return new Outcome(closed, reached, List.copyOf(refused));
        }
    }

    @Test
    void carriesTheConnectionOfTheOwnAccount() throws Exception {
        final Outcome outcome = connectThrough((peer, local) -> List.of(told(OWN)));

        assertThat(outcome.closed()).isFalse();
        assertThat(outcome.reachedTheTask()).isTrue();
        assertThat(outcome.refused()).isEmpty();
    }

    @Test
    void closesTheConnectionOfAnotherAccountAndNamesIt() throws Exception {
        final Outcome outcome = connectThrough((peer, local) -> List.of(told(1001)));

        assertThat(outcome.closed()).isTrue();
        assertThat(outcome.reachedTheTask()).as("nothing reached the task").isFalse();
        assertThat(outcome.refused()).containsExactly("1001");
    }

    @Test
    void closesAConnectionWhoseOwnerIsNotFound() throws Exception {
        final Outcome outcome = connectThrough((peer, local) -> List.of());

        assertThat(outcome.closed()).isTrue();
        assertThat(outcome.reachedTheTask()).isFalse();
        assertThat(outcome.refused()).containsExactly(SameAccount.UNKNOWN);
    }

    @Test
    void closesAConnectionTwoSocketsClaimEvenWhenOneIsTheOwnAccount() throws Exception {
        final Outcome outcome = connectThrough((peer, local) -> List.of(told(OWN), told(1001)));

        assertThat(outcome.closed()).isTrue();
        assertThat(outcome.reachedTheTask()).isFalse();
        assertThat(outcome.refused()).containsExactly(SameAccount.UNKNOWN);
    }

    @Test
    void closesEveryConnectionWhenTheTablesCannotBeRead() throws Exception {
        final Outcome outcome =
                connectThrough(
                        (peer, local) -> {
                            throw new IOException("marker");
                        });

        assertThat(outcome.closed()).isTrue();
        assertThat(outcome.reachedTheTask()).isFalse();
        assertThat(outcome.refused()).containsExactly(SameAccount.UNKNOWN);
    }

    @Test
    void looksUpTheConnectionsFarEndAgainstItsOwnEnd() throws Exception {
        final List<InetSocketAddress> asked = new CopyOnWriteArrayList<>();
        try (ServerSocketChannel host = hostListener();
                SocketChannel client = SocketChannel.open(host.getLocalAddress());
                SocketChannel accepted = host.accept()) {
            final SameAccount check =
                    new SameAccount(
                            OWN,
                            (peer, local) -> {
                                asked.add(peer);
                                asked.add(local);
                                return List.of(told(OWN));
                            },
                            peer -> {});

            assertThat(check.admits(accepted)).isTrue();
            assertThat(asked)
                    .containsExactly(
                            (InetSocketAddress) client.getLocalAddress(),
                            (InetSocketAddress) host.getLocalAddress());
        }
    }

    @Test
    void refusesEvenWhenTellingTheRefusalFails() throws Exception {
        try (ServerSocketChannel host = hostListener();
                SocketChannel client = SocketChannel.open(host.getLocalAddress());
                SocketChannel accepted = host.accept()) {
            final SameAccount check =
                    new SameAccount(
                            OWN,
                            (peer, local) -> List.of(told(1001)),
                            peer -> {
                                throw new IllegalStateException("marker");
                            });

            assertThat(check.admits(accepted)).isFalse();
        }
    }

    @Test
    void readsTheEffectiveUidOfAProcessStatus() throws IOException {
        final String status =
                """
                Name:\tjava
                Umask:\t0077
                State:\tS (sleeping)
                Tgid:\t4242
                Uid:\t1000\t1001\t1002\t1003
                Gid:\t1000\t1000\t1000\t1000
                """;

        assertThat(SameAccount.effectiveUid(status)).isEqualTo(1001);
        assertThatThrownBy(() -> SameAccount.effectiveUid("Name:\tjava\n"))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> SameAccount.effectiveUid("Uid:\t1000\n"))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> SameAccount.effectiveUid("Uid:\t1000\tx\t1000\t1000\n"))
                .isInstanceOf(IOException.class);
    }

    @Test
    void closesAConnectionWhoseOnlySocketNoProcessOwns() throws Exception {
        // A client that wrote and closed at once is in time-wait: uid 0, never root's, and never
        // the own account's even when that is the uid written.
        final Outcome outcome =
                connectThrough((peer, local) -> List.of(new PeerOwners.Owner(OWN, false)));

        assertThat(outcome.closed()).isTrue();
        assertThat(outcome.reachedTheTask()).isFalse();
        assertThat(outcome.refused()).containsExactly(SameAccount.UNKNOWN);
    }

    private java.nio.file.Path file(String name, String text) throws IOException {
        return java.nio.file.Files.writeString(dir.resolve(name), text);
    }

    private static String status(long effective) {
        return "Name:\tjava\nUid:\t"
                + effective
                + "\t"
                + effective
                + "\t"
                + effective
                + "\t"
                + effective
                + "\n";
    }

    @Test
    void admitsTheAccountAProcessStatusNames() throws IOException {
        final SameAccount check =
                SameAccount.of(
                        file("status", status(OWN)),
                        file("overflowuid", "65534\n"),
                        (peer, local) -> List.of(told(OWN)),
                        peer -> {});
        try (ServerSocketChannel host = hostListener();
                SocketChannel client = SocketChannel.open(host.getLocalAddress());
                SocketChannel accepted = host.accept()) {
            assertThat(check.admits(accepted)).isTrue();
        }
    }

    @Test
    void refusesToRunAsRootWhoseUidASocketWithoutOwnerCarries() throws IOException {
        assertThatThrownBy(
                        () ->
                                SameAccount.of(
                                        file("status", status(0)),
                                        file("overflowuid", "65534\n"),
                                        (peer, local) -> List.of(),
                                        peer -> {}))
                .isInstanceOf(SupervisorException.class)
                .hasMessageContaining("root");
    }

    @Test
    void refusesToRunAsTheOverflowUid() throws IOException {
        assertThatThrownBy(
                        () ->
                                SameAccount.of(
                                        file("status", status(65_534)),
                                        file("overflowuid", "65534\n"),
                                        (peer, local) -> List.of(),
                                        peer -> {}))
                .isInstanceOf(SupervisorException.class)
                .hasMessageContaining("overflow uid 65534");
    }

    @Test
    void refusesWhenTheOverflowUidCannotBeRead() throws IOException {
        final java.nio.file.Path status = file("status", status(OWN));

        assertThatThrownBy(
                        () ->
                                SameAccount.of(
                                        status,
                                        dir.resolve("missing"),
                                        (peer, local) -> List.of(),
                                        peer -> {}))
                .isInstanceOf(SupervisorException.class)
                .hasMessageContaining("overflow uid");
        assertThatThrownBy(
                        () ->
                                SameAccount.of(
                                        status,
                                        file("overflowuid", "marker\n"),
                                        (peer, local) -> List.of(),
                                        peer -> {}))
                .as("one that is no number")
                .isInstanceOf(SupervisorException.class);
    }

    /** Harm: every lookup of a task goes unanswered, and nothing says why. */
    @Test
    void sendersThatCannotBeLookedUpAreRefusedAndToldOnceUntilALookupWorks() {
        final List<String> refused = new CopyOnWriteArrayList<>();
        final boolean[] reads = {false};
        final SameAccount check =
                new SameAccount(
                        OWN,
                        (peer, local) -> {
                            if (!reads[0]) {
                                throw new IOException("no table");
                            }
                            return List.of(told(OWN));
                        },
                        refused::add);
        final InetSocketAddress here =
                new InetSocketAddress(InetAddress.ofLiteral("127.0.0.1"), 53);
        final java.util.Set<InetSocketAddress> sender =
                java.util.Set.of(new InetSocketAddress(InetAddress.ofLiteral("127.0.0.1"), 4000));

        assertThat(check.admitted(sender, here)).isEmpty();
        assertThat(check.admitted(sender, here)).isEmpty();
        assertThat(refused)
                .filteredOn(SameAccount.UNREAD::equals)
                .as("told once, not for every datagram")
                .hasSize(1);
        reads[0] = true;
        assertThat(check.admitted(sender, here)).isEqualTo(sender);
        reads[0] = false;
        assertThat(check.admitted(sender, here)).isEmpty();
        assertThat(refused).filteredOn(SameAccount.UNREAD::equals).hasSize(2);
    }
}
