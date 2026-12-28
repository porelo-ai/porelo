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
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.GitHttpServer;
import org.fuin.porelo.gate.TaskToken;
import org.fuin.porelo.supervisor.HeldPorts;
import org.fuin.porelo.supervisor.PeerOwners;
import org.fuin.porelo.supervisor.ProcNetTcp;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Harm where it is wrong: a push or a fetch is cut or changed on its way, or a gate that ended goes
 * on handing the task's token to a port that is somebody else's by then.
 */
@Timeout(60)
class GateListenerTest {

    private static final InetAddress LOOPBACK = InetAddress.ofLiteral("127.0.0.1");

    private final StringWriter said = new StringWriter();

    private final PrintWriter err = new PrintWriter(said);

    private final GateCallers callers = GateCallers.of(LimitFactors.DEFAULT, err);

    private final TaskToken token = TaskToken.mint();

    private final AtomicInteger signed = new AtomicInteger();

    @Test
    void aLargePushAndItsAnswerPassUnchangedThoughOneSideIsDoneFirst() throws Exception {
        final byte[] push = new byte[24 * 1024 * 1024];
        new Random(1).nextBytes(push);
        try (HeldPorts held = new HeldPorts();
                ServerSocket server = new ServerSocket(0, 8, LOOPBACK);
                GateListener listener =
                        GateListener.open(address(0), server.getLocalPort(), callers)) {
            assertThat(held.take(List.of(listener.port()))).isEmpty();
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
            final GateListener listener =
                    GateListener.open(address(0), server.getLocalPort(), callers);
            assertThat(held.take(List.of(listener.port()))).isEmpty();
            listener.start();
            try (Socket open = new Socket(LOOPBACK, listener.port());
                    Socket carried = server.accept()) {
                listener.close();

                assertThat(carried.getInputStream().read()).as("the open one ends").isEqualTo(-1);
                // Until its thread leaves accept, the system still takes a connection there.
                assertThat(listener.endedWithin(Duration.ofSeconds(10))).isTrue();
                assertThatThrownBy(() -> new Socket(LOOPBACK, listener.port()).close())
                        .isInstanceOf(ConnectException.class);
            }
        }
    }

    @Test
    void aPortAnotherProgramHasIsRefused() throws Exception {
        try (ServerSocket other = new ServerSocket(0, 1, LOOPBACK)) {
            assertThatThrownBy(() -> GateListener.open(address(other.getLocalPort()), 1, callers))
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("Cannot listen on");
        }
    }

    @Test
    void manyRequestsAtOnceAreAllCarriedAndServedThoughOneLookupAtATimeIsAnswered()
            throws Exception {
        // Harm: of the pushes and signatures a task asks for together, some are refused as another
        // account's.
        final int many = 40;
        final PeerOwners tables = new ProcNetTcp();
        final Semaphore reader = new Semaphore(1);
        final CountDownLatch second = new CountDownLatch(1);
        final GateCallers slow =
                GateCallers.of(
                        (peer, local) -> {
                            if (!reader.tryAcquire()) {
                                second.countDown();
                                throw new IOException("too many lookups at once");
                            }
                            try {
                                // Time for a second one to come in beside it.
                                second.await(10, TimeUnit.MILLISECONDS);
                                return tables.owners(peer, local);
                            } catch (final InterruptedException ex) {
                                Thread.currentThread().interrupt();
                                throw new IOException(ex);
                            } finally {
                                reader.release();
                            }
                        },
                        LimitFactors.DEFAULT,
                        err);
        try (GitHttpServer server = server(slow);
                GateListener listener = GateListener.open(address(0), server.port(), slow)) {
            server.start();
            listener.start();
            final List<CompletableFuture<String>> asked = new ArrayList<>();
            try (ExecutorService threads = Executors.newFixedThreadPool(many)) {
                for (int i = 0; i < many; i++) {
                    asked.add(CompletableFuture.supplyAsync(() -> sign(listener.port()), threads));
                }
            }

            // Beyond the gate's places a request is answered 503, which is let in too.
            assertThat(asked)
                    .allSatisfy(each -> assertThat(each.get()).containsAnyOf(" 200 ", " 503 "));
            assertThat(signed.get()).as("served").isPositive();
        }
        assertThat(said.toString()).as("refusals").isEmpty();
    }

    @Test
    void anotherAccountWithTheRightTokenIsRefusedAtBothPorts() throws Exception {
        // Harm: a program of another account signs as the task, or pushes in its name.
        final GateCallers others =
                GateCallers.of(
                        (peer, local) -> List.of(new PeerOwners.Owner(4711, true)),
                        LimitFactors.DEFAULT,
                        err);
        try (GitHttpServer server = server(others);
                GateListener listener = GateListener.open(address(0), server.port(), others)) {
            server.start();
            listener.start();

            assertThat(sign(listener.port())).as("at the task's port").isEmpty();
            assertThat(sign(server.port())).as("at the port behind it").isEmpty();
        }
        assertThat(signed).hasValue(0);
        assertThat(said.toString().lines())
                .hasSize(2)
                .containsOnly("porelo: refused a connection of another account, uid 4711");
    }

    private GitHttpServer server(final GateCallers admitting) {
        return new GitHttpServer(
                        address(0),
                        admitting,
                        Path.of("no-mirror"),
                        token,
                        (arguments, input) -> new byte[0])
                .signing(
                        payload -> {
                            signed.incrementAndGet();
                            return "signature";
                        });
    }

    /** Asks for a signature with the task's token; returns the answer, empty for a closed one. */
    private String sign(final int port) {
        try (Socket client = new Socket(LOOPBACK, port)) {
            client.setSoTimeout(30_000);
            client.getOutputStream()
                    .write(
                            ("POST /porelo/sign HTTP/1.1\r\nHost: gate\r\nConnection: close\r\n"
                                            + "Content-Length: 1\r\nAuthorization: "
                                            + token.basicAuthorization()
                                            + "\r\n\r\nx")
                                    .getBytes(StandardCharsets.US_ASCII));
            return new String(client.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        } catch (final SocketTimeoutException ex) {
            return "nothing in time";
        } catch (final SocketException ex) {
            // Closed unread, which the kernel answers with a reset.
            return "";
        } catch (final IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    private static InetSocketAddress address(final int port) {
        return new InetSocketAddress(LOOPBACK, port);
    }
}
