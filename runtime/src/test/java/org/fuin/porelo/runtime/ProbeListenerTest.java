package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.BindException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;

/**
 * The probe's listener against real sockets on this host's loopback: it counts what arrives once it
 * is shown up, and its own socket is closed once it is.
 */
class ProbeListenerTest {

    private static final Duration PATIENCE = Duration.ofSeconds(2);

    @Test
    void aConnectionAfterItIsShownUpArrivesAndIsCounted() throws Exception {
        try (ProbeListener listener = ProbeListener.open("127.0.0.1", Set.of())) {
            assertThat(listener.shownUp(PATIENCE)).as("its own connection shows it up").isTrue();
            assertThat(listener.arrivals()).as("its own connection is not an arrival").isEmpty();

            connect(listener.port());

            awaitArrival(listener);
            assertThat(listener.arrivals()).hasSize(1).first().asString().contains("127.0.0.1");
        }
    }

    @Test
    void aListenerBoundToEveryInterfaceShowsItselfUpOnTheLoopback() throws Exception {
        try (ProbeListener listener = ProbeListener.open("0.0.0.0", Set.of())) {
            assertThat(listener.shownUp(PATIENCE)).isTrue();
        }
    }

    @Test
    void anAvoidedPortIsNeverTaken() throws Exception {
        final int taken;
        try (ProbeListener first = ProbeListener.open("127.0.0.1", Set.of())) {
            taken = first.port();
        }
        // The same port is likely to be drawn again right after its release; avoided, it is not
        // handed out whatever the system draws.
        for (int round = 0; round < 5; round++) {
            try (ProbeListener listener = ProbeListener.open("127.0.0.1", Set.of(taken))) {
                assertThat(listener.port()).isNotEqualTo(taken);
            }
        }
    }

    @Test
    void anAddressThatIsNoLiteralIsRefusedWithoutAskingAResolver() {
        assertThatThrownBy(() -> ProbeListener.open("localhost", Set.of()))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("no address literal");
    }

    @Test
    void afterCloseItsSocketIsClosed() throws Exception {
        final ProbeListener listener = ProbeListener.open("127.0.0.1", Set.of());
        try {
            assertThat(listener.shownUp(PATIENCE)).isTrue();
            assertThat(listener.isClosed()).as("open while it listens").isFalse();
        } finally {
            listener.close();
        }

        assertThat(listener.isClosed()).isTrue();
    }

    @Test
    void aFreedPortTakenByAnotherSocketMisleadsAConnectButNotTheClosedListener() throws Exception {
        // On a loaded host another process may bind the port a closed listener freed: a connect
        // to it then reaches that process, though the listener's own socket is closed.
        final Freed freed = strangerOnAPortAListenerFreed();
        final ProbeListener listener = freed.listener();
        try (ServerSocket stranger = freed.stranger()) {
            assertThatThrownBy(
                            () ->
                                    assertThatThrownBy(() -> connect(listener.port()))
                                            .isInstanceOf(ConnectException.class))
                    .as("a check by connecting takes the stranger for the listener")
                    .isInstanceOf(AssertionError.class);
            assertThat(listener.isClosed()).as("its own socket still tells").isTrue();
        }
    }

    @Test
    void aClosedListenerIsNotShownUp() throws Exception {
        final ProbeListener listener = ProbeListener.open("127.0.0.1", Set.of());
        listener.close();

        assertThat(listener.shownUp(Duration.ofMillis(300))).isFalse();
    }

    @Test
    void afterAnInterruptItsSocketIsStillClosed() throws Exception {
        final ProbeListener listener;
        Thread.currentThread().interrupt();
        try {
            listener = ProbeListener.open("127.0.0.1", Set.of());
            listener.close();
        } finally {
            // The close kept the interrupt for whoever asked; taken back so the test runs on.
            assertThat(Thread.interrupted()).as("the interrupt is kept").isTrue();
        }

        assertThat(listener.isClosed()).isTrue();
    }

    private static void connect(final int port) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 1000);
        }
    }

    /** Waits, within a bound, until the listener saw a connection arrive. */
    private static void awaitArrival(final ProbeListener listener) {
        final long until = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (listener.arrivals().isEmpty()) {
            if (System.nanoTime() - until > 0) {
                throw new AssertionError("the listener saw no connection arrive within 10 s");
            }
            LockSupport.parkNanos(Duration.ofMillis(5).toNanos());
        }
    }

    /**
     * Opens, shows up and closes a listener and binds the port it freed, again when another process
     * took that port first.
     */
    private static Freed strangerOnAPortAListenerFreed() throws IOException {
        BindException taken = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            final ProbeListener listener = ProbeListener.open("127.0.0.1", Set.of());
            assertThat(listener.shownUp(PATIENCE)).isTrue();
            listener.close();
            final ServerSocket stranger = new ServerSocket();
            try {
                stranger.setReuseAddress(true);
                stranger.bind(new InetSocketAddress("127.0.0.1", listener.port()));
                return new Freed(listener, stranger);
            } catch (BindException ex) {
                stranger.close();
                taken = ex;
            }
        }
        throw new AssertionError(
                "a socket could not bind the port a listener freed on 127.0.0.1 in 3 attempts",
                taken);
    }

    /** A closed listener and the socket that bound the port it freed. */
    private record Freed(ProbeListener listener, ServerSocket stranger) {}
}
