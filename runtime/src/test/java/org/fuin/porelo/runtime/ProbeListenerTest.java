package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The probe's listener against real sockets on this host's loopback: it counts what arrives once it
 * is shown up, and its port refuses a connection once it is closed.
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
    void afterCloseThePortRefusesAConnection() throws Exception {
        final int port;
        try (ProbeListener listener = ProbeListener.open("127.0.0.1", Set.of())) {
            assertThat(listener.shownUp(PATIENCE)).isTrue();
            port = listener.port();
        }

        assertThatThrownBy(() -> connect(port)).isInstanceOf(ConnectException.class);
    }

    @Test
    void aClosedListenerIsNotShownUp() throws Exception {
        final ProbeListener listener = ProbeListener.open("127.0.0.1", Set.of());
        listener.close();

        assertThat(listener.shownUp(Duration.ofMillis(300))).isFalse();
    }

    @Test
    void afterAnInterruptThePortStillRefusesOnceItIsClosed() throws Exception {
        final int port;
        Thread.currentThread().interrupt();
        try (ProbeListener listener = ProbeListener.open("127.0.0.1", Set.of())) {
            port = listener.port();
        } finally {
            // The close kept the interrupt for whoever asked; taken back so the test runs on.
            assertThat(Thread.interrupted()).as("the interrupt is kept").isTrue();
        }

        assertThatThrownBy(() -> connect(port)).isInstanceOf(ConnectException.class);
    }

    private static void connect(final int port) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 1000);
        }
    }

    private static void awaitArrival(final ProbeListener listener) throws InterruptedException {
        final long until = System.nanoTime() + PATIENCE.toNanos();
        while (listener.arrivals().isEmpty() && System.nanoTime() < until) {
            Thread.sleep(10);
        }
    }
}
