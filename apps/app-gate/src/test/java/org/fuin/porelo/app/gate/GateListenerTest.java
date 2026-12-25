package org.fuin.porelo.app.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.supervisor.HeldPorts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Harm where it is wrong: a push or a fetch is cut or changed on its way, or a gate that ended goes
 * on handing the task's token to a port that is somebody else's by then.
 */
@Timeout(60)
class GateListenerTest {

    private static final InetAddress LOOPBACK = InetAddress.ofLiteral("127.0.0.1");

    private final PrintWriter err = new PrintWriter(new StringWriter());

    @Test
    void aLargePushAndItsAnswerPassUnchangedThoughOneSideIsDoneFirst() throws Exception {
        final byte[] push = new byte[24 * 1024 * 1024];
        new Random(1).nextBytes(push);
        try (HeldPorts held = new HeldPorts();
                ServerSocket server = new ServerSocket(0, 8, LOOPBACK);
                GateListener listener = GateListener.open(address(0), server.getLocalPort(), err)) {
            assertThat(held.take(List.of(listener.port()), List.of())).isEmpty();
            listener.start();
            final CompletableFuture<Void> serving =
                    CompletableFuture.runAsync(
                            () -> {
                                try (Socket taken = server.accept()) {
                                    // The whole push first, whose end only the half close says.
                                    final byte[] got = taken.getInputStream().readAllBytes();
                                    taken.getOutputStream().write(got);
                                } catch (IOException ex) {
                                    throw new java.io.UncheckedIOException(ex);
                                }
                            });

            try (Socket client = new Socket(LOOPBACK, listener.port())) {
                client.getOutputStream().write(push);
                client.shutdownOutput();
                assertThat(client.getInputStream().readAllBytes()).isEqualTo(push);
            }
            serving.get(30, TimeUnit.SECONDS);
        }
    }

    @Test
    void closedItCarriesNothingMoreThoughItsServerStillListens() throws Exception {
        try (HeldPorts held = new HeldPorts();
                ServerSocket server = new ServerSocket(0, 8, LOOPBACK)) {
            final GateListener listener = GateListener.open(address(0), server.getLocalPort(), err);
            assertThat(held.take(List.of(listener.port()), List.of())).isEmpty();
            listener.start();
            try (Socket open = new Socket(LOOPBACK, listener.port());
                    Socket carried = server.accept()) {
                listener.close();

                assertThat(carried.getInputStream().read()).as("the open one ends").isEqualTo(-1);
                assertThatThrownBy(() -> new Socket(LOOPBACK, listener.port()).close())
                        .isInstanceOf(ConnectException.class);
                assertThat(listener.endedWithin(Duration.ofSeconds(10))).isTrue();
            }
        }
    }

    @Test
    void aPortAnotherProgramHasIsRefused() throws Exception {
        try (ServerSocket other = new ServerSocket(0, 1, LOOPBACK)) {
            assertThatThrownBy(() -> GateListener.open(address(other.getLocalPort()), 1, err))
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("Cannot listen on");
        }
    }

    private static InetSocketAddress address(final int port) {
        return new InetSocketAddress(LOOPBACK, port);
    }
}
