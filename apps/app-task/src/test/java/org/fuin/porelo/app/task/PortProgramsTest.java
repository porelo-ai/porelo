package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.channels.ServerSocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.runtime.ContainerException;
import org.fuin.porelo.runtime.Containerfile;
import org.fuin.porelo.supervisor.PortRelay;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link PortPrograms} behind a real relay, with a program of this machine in place of
 * the runtime's client. Harm: a connection that ends leaves a program behind for each page a person
 * looks at, or an answer is cut because the question had ended.
 */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class PortProgramsTest {

    private static final LimitFactors LIMITS = LimitFactors.DEFAULT;

    @TempDir Path dir;

    private final List<Process> started = new CopyOnWriteArrayList<>();

    @AfterEach
    void nothingIsLeftOfTheTest() {
        started.forEach(Process::destroyForcibly);
    }

    private PortPrograms.Start program(final String script) {
        return () -> {
            final Process program = new ProcessBuilder("/bin/sh", "-c", script).start();
            started.add(program);
            return program;
        };
    }

    private PortPrograms programs(final String script) {
        return new PortPrograms(program(script), () -> true, LIMITS);
    }

    /** One forward on one listener that admits everybody. */
    private static PortRelay relay(final PortRelay.FarSide far) throws IOException {
        final ServerSocketChannel host = ServerSocketChannel.open();
        host.bind(new InetSocketAddress(InetAddress.ofLiteral("127.0.0.1"), 0));
        final PortRelay relay = PortRelay.sharing(List.of(host), far, client -> true).getFirst();
        Thread.ofPlatform().daemon(true).start(relay);
        return relay;
    }

    private static Socket connect(final PortRelay relay) throws IOException {
        final Socket client = new Socket();
        client.connect(relay.address(), 5_000);
        client.setSoTimeout(10_000);
        return client;
    }

    private static void say(final Socket client, final String what) throws IOException {
        client.getOutputStream().write(what.getBytes(StandardCharsets.US_ASCII));
    }

    private void awaitStarted() throws InterruptedException {
        final long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (started.isEmpty() && System.nanoTime() < until) {
            Thread.sleep(10);
        }
        assertThat(started).as("a program for the connection").hasSize(1);
    }

    @Test
    void theClientsEndReachesTheProgramAndItsLateAnswerStillArrives() throws Exception {
        try (PortPrograms programs = programs("read -r asked; cat; sleep 1; echo \"late $asked\"");
                PortRelay relay = relay(programs);
                Socket client = connect(relay)) {
            say(client, "marker\n");
            client.shutdownOutput();

            assertThat(client.getInputStream().readAllBytes())
                    .asString()
                    .isEqualTo("late marker\n");
            assertThat(started.getFirst().waitFor(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    // Harm: clients that keep answered connections open use up the places, and a page stops
    // loading.
    @Test
    void answeredConnectionsThatClientsKeepOpenLeaveRoomForMore() throws Exception {
        final List<Socket> kept = new ArrayList<>();
        try (PortPrograms programs = programs("echo answer");
                PortRelay relay = relay(programs)) {
            for (int i = 0; i < 80; i++) {
                final Socket client = connect(relay);
                kept.add(client);
                assertThat(client.getInputStream().readAllBytes())
                        .as("connection %s", i)
                        .asString()
                        .isEqualTo("answer\n");
            }
        } finally {
            for (final Socket client : kept) {
                client.close();
            }
        }
    }

    @Test
    void aClosedClientEndsItsProgram() throws Exception {
        try (PortPrograms programs = programs("exec cat");
                PortRelay relay = relay(programs)) {
            final Socket client = connect(relay);
            say(client, "x");
            assertThat(client.getInputStream().read()).isEqualTo('x');

            client.close();

            assertThat(started.getFirst().waitFor(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void theForwardsCloseEndsAProgramThatTakesNoEndAndItsConnection() throws Exception {
        final PortPrograms programs = programs("exec sleep 300");
        try (PortRelay relay = relay(programs);
                Socket client = connect(relay)) {
            awaitStarted();

            programs.close();

            assertThat(started.getFirst().isAlive()).as("ended once the close returned").isFalse();
            assertThat(client.getInputStream().read()).isEqualTo(-1);
        }
    }

    @Test
    void aProgramWhoseStartIsUnderWayAsTheForwardClosesIsEndedToo() throws Exception {
        final CountDownLatch starting = new CountDownLatch(1);
        final CountDownLatch go = new CountDownLatch(1);
        final PortPrograms.Start slow =
                () -> {
                    starting.countDown();
                    try {
                        go.await();
                    } catch (final InterruptedException ex) {
                        throw new IOException(ex);
                    }
                    return program("exec sleep 300").start();
                };
        final PortPrograms programs = new PortPrograms(slow, () -> true, LIMITS);
        final Thread opens =
                Thread.ofPlatform()
                        .start(
                                () -> {
                                    try {
                                        programs.open();
                                    } catch (final IOException ex) {
                                        // Not started is as good as ended.
                                    }
                                });
        assertThat(starting.await(10, TimeUnit.SECONDS)).isTrue();
        final Thread closes = Thread.ofPlatform().start(programs::close);
        closes.join(300);

        go.countDown();
        closes.join(10_000);

        assertThat(closes.isAlive()).isFalse();
        assertThat(started).as("the start went through").hasSize(1);
        assertThat(started.getFirst().isAlive()).as("and was ended by the close").isFalse();
        opens.join(10_000);
    }

    @Test
    void nothingIsStartedOnceTheForwardClosedOrTheRunEnded() {
        final PortPrograms closed = programs("exec sleep 300");
        closed.close();
        final PortPrograms ended = new PortPrograms(program("exec sleep 300"), () -> false, LIMITS);

        assertThatThrownBy(closed::open).isInstanceOf(IOException.class);
        assertThatThrownBy(ended::open).isInstanceOf(IOException.class);
        assertThat(started).isEmpty();
    }

    @Test
    void aStartTheRuntimeRefusesIsAConnectionThatCannotBeOpened() {
        final PortPrograms refused =
                new PortPrograms(
                        () -> {
                            throw new ContainerException("marker");
                        },
                        () -> true,
                        LIMITS);

        assertThatThrownBy(refused::open)
                .isInstanceOf(IOException.class)
                .hasRootCauseMessage("marker");
    }

    // Harm: something of the host or of the agent's making becomes part of a command in the task.
    @Test
    void theCommandIsFixedAndThePortItsOnlyValue() {
        final List<String> one = PortPrograms.carrying(8080, LIMITS);
        final List<String> other = PortPrograms.carrying(1, LIMITS);

        assertThat(one).hasSize(5).startsWith("/bin/sh", "-c").endsWith("sh", "8080");
        assertThat(one.subList(0, 4)).isEqualTo(other.subList(0, 4));
        assertThat(one.get(2))
                .contains(Containerfile.SOCAT + " -t 600 ")
                .contains("TCP4:127.0.0.1:$1", "TCP6:[::1]:$1")
                .doesNotContain("localhost", "8080", "nsenter");
    }

    @Test
    void theProgramConnectsToTheLoopbackAddressTheServerListensOn() throws Exception {
        try (ServerSocket four = new ServerSocket(0, 1, InetAddress.ofLiteral("127.0.0.1"));
                ServerSocket six = new ServerSocket(0, 1, InetAddress.ofLiteral("::1"))) {
            assertThat(connectsTo(four.getLocalPort()))
                    .isEqualTo("TCP4:127.0.0.1:" + four.getLocalPort());
            assertThat(connectsTo(six.getLocalPort()))
                    .isEqualTo("TCP6:[::1]:" + six.getLocalPort());
        }
        // Nothing listens at port 1: the first address is asked, and refuses.
        assertThat(connectsTo(1)).isEqualTo("TCP4:127.0.0.1:1");
    }

    /** Runs the real script with a stand-in for socat that says where it would connect to. */
    private String connectsTo(final int port) throws Exception {
        final Path socat = dir.resolve("socat");
        if (!Files.exists(socat)) {
            Files.writeString(
                    socat, "#!/bin/sh\nif [ \"$1\" = -u ]; then exec cat; fi\necho \"$4\"\n");
            Files.setPosixFilePermissions(socat, PosixFilePermissions.fromString("rwx------"));
        }
        final List<String> command = new ArrayList<>(PortPrograms.carrying(port, LIMITS));
        command.set(2, command.get(2).replace(Containerfile.SOCAT, socat.toString()));
        final Process process = new ProcessBuilder(command).start();
        started.add(process);
        return new String(process.getInputStream().readAllBytes(), StandardCharsets.US_ASCII)
                .strip();
    }
}
