package org.fuin.porelo.containers;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Tests what is taken off a connection as a request, and what is carried over one. */
class ContainerServerTest {

    private static final String CREATE = "/v1.44/containers/create";

    @TempDir private Path directory;

    private TestServer server;

    @BeforeEach
    void serve() throws Exception {
        server = new TestServer(directory);
    }

    @AfterEach
    void end() {
        server.close();
    }

    // Harm: another account of the machine starts and enters the task's containers.
    @Test
    void aConnectionOfAnotherAccountIsClosedUnread(@TempDir final Path other) throws Exception {
        try (TestServer closed =
                        new TestServer(other, (peers, here) -> Set.of(), Duration.ofSeconds(20));
                Socket socket = closed.connect()) {
            // Well before the time a request may take, which would end it too.
            socket.setSoTimeout(5_000);
            assertThat(socket.getInputStream().read())
                    .as("ended before anything was sent")
                    .isEqualTo(-1);
        }
    }

    // Harm: the body one reader checks is not the one another reads.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "Content-Length: 23\r\nContent-Length: 23\r\n",
                "Content-Length: 23\r\nContent-Length: 5\r\n",
                "Content-Length: 23\r\nTransfer-Encoding: chunked\r\n",
                "Transfer-Encoding: chunked\r\nTransfer-Encoding: chunked\r\n",
                "Transfer-Encoding: gzip, chunked\r\n",
                "Content-Length: +23\r\n",
                "Content-Length : 23\r\n",
                "X: a\r\n Content-Length: 23\r\n"
            })
    void aBodyWhoseEndIsSaidInTwoWaysIsRefused(final String framing) throws Exception {
        final var answer =
                server.raw(
                        "POST " + CREATE + " HTTP/1.1\r\n" + framing + "\r\n" + TestServer.CREATE);

        assertThat(answer.status()).isEqualTo(400);
        assertThat(server.engine.containers).isEmpty();
    }

    // Harm: half a request starts something its other half would have forbidden.
    @Test
    void aBodyThatEndsEarlyMakesNothing() throws Exception {
        try (Socket socket = server.connect()) {
            TestServer.send(
                    socket,
                    "POST "
                            + CREATE
                            + " HTTP/1.1\r\nContent-Length: 40\r\n\r\n"
                            + TestServer.CREATE);
            socket.shutdownOutput();

            assertThat(TestServer.read(socket).status()).isEqualTo(400);
        }
        assertThat(server.engine.containers).isEmpty();
    }

    @Test
    void aBodyInChunksIsRead() throws Exception {
        final var answer =
                server.raw(
                        "POST "
                                + CREATE
                                + " HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n"
                                + Integer.toHexString(TestServer.CREATE.length())
                                + "\r\n"
                                + TestServer.CREATE
                                + "\r\n0\r\n\r\n");

        assertThat(answer.status()).as(answer.text()).isEqualTo(201);
    }

    // Harm: a request hidden behind another one is carried out.
    @Test
    void aSecondRequestOnAConnectionIsNeverCarriedOut() throws Exception {
        final String create = TestServer.request("POST", CREATE, TestServer.CREATE);

        final var answer = server.raw(create + create);

        assertThat(answer.status()).isEqualTo(201);
        assertThat(answer.text()).as("one answer").doesNotContain("HTTP/1.1");
        assertThat(server.engine.containers).hasSize(1);
    }

    // Harm: what a program behind an exec sends back is taken as a call of the build.
    @Test
    void whatFollowsAnExecsStreamIsNoRequest() throws Exception {
        final String id = server.started(TestServer.CREATE);
        final String exec =
                (String)
                        server.call(
                                        "POST",
                                        "/v1.44/containers/" + id + "/exec",
                                        "{\"AttachStdout\":true,\"Cmd\":[\"echo\",\"hello\"]}")
                                .at("Id");
        server.engine.printed = "hello\n";

        final var answer =
                server.raw(
                        "POST /v1.44/exec/"
                                + exec
                                + "/start HTTP/1.1\r\nConnection: Upgrade\r\nUpgrade: tcp\r\n"
                                + "Content-Length: 2\r\n\r\n{}"
                                + TestServer.request("POST", CREATE, TestServer.CREATE));

        assertThat(answer.status()).isEqualTo(101);
        assertThat(answer.body())
                .as("one frame of standard output")
                .isEqualTo("\1\0\0\0\0\0\0\6hello\n".getBytes(StandardCharsets.ISO_8859_1));
        assertThat(server.engine.containers).hasSize(1);
    }

    // Harm: a body without end takes the machine's memory.
    @Test
    void aBodyPastItsBoundIsRefused() throws Exception {
        final var answer =
                server.raw("POST " + CREATE + " HTTP/1.1\r\nContent-Length: 1048577\r\n\r\n" + "x");

        assertThat(answer.status()).isEqualTo(413);
    }

    // Harm: connections that never ask keep every place, and the build hangs.
    @Test
    void aRequestThatDoesNotArriveInTimeEndsItsConnection(@TempDir final Path other)
            throws Exception {
        try (TestServer hasty =
                        new TestServer(other, (peers, here) -> peers, Duration.ofMillis(300));
                Socket head = hasty.connect();
                Socket body = hasty.connect()) {
            TestServer.send(head, "GET /_ping HTTP/1.1\r\nHost: ");
            TestServer.send(body, "POST " + CREATE + " HTTP/1.1\r\nContent-Length: 9\r\n\r\n{");

            assertThat(TestServer.head(head.getInputStream())).doesNotContain("200");
            assertThat(TestServer.head(body.getInputStream())).doesNotContain("201");
        }
    }

    // Harm: streams without number take this host's threads and processes.
    @Test
    void oneCallMoreThanTheBoundIsRefused() throws Exception {
        final String id = server.started(TestServer.CREATE);
        final List<Socket> following = new ArrayList<>();
        try {
            for (int i = 0; i < ContainerServer.REQUESTS; i++) {
                final Socket socket = server.connect();
                following.add(socket);
                TestServer.send(
                        socket,
                        "GET /containers/" + id + "/logs?stdout=1&follow=1 HTTP/1.1\r\n\r\n");
                assertThat(TestServer.head(socket.getInputStream())).contains("200");
            }

            assertThat(server.get("/_ping").status()).isEqualTo(503);
        } finally {
            for (final Socket each : following) {
                each.close();
            }
        }
    }

    private String withPort() throws Exception {
        return server.started(
                "{\"Image\":\"postgres:16\",\"HostConfig\":{\"PortBindings\":"
                        + "{\"5432/tcp\":[{}]}}}");
    }

    private FakeEngine.Pipes far() throws Exception {
        final FakeEngine.Pipes far = server.engine.ways.poll(20, TimeUnit.SECONDS);
        assertThat(far).as("the program in the container").isNotNull();
        return far;
    }

    // Harm: a client that ends its side first, as many do, gets half an answer.
    @Test
    void theClientsEndReachesTheProgramAndItsLastAnswerComesBackWhole() throws Exception {
        try (TestServer.Pair task = server.pair(withPort() + ":5432")) {
            final FakeEngine.Pipes far = far();
            TestServer.send(task.up, "first ");
            TestServer.send(task.up, "second");
            task.end();
            assertThat(far.got.readAllBytes())
                    .isEqualTo("first second".getBytes(StandardCharsets.US_ASCII));

            final byte[] last = new byte[1 << 20];
            Arrays.fill(last, (byte) 'x');
            far.sends.write(last);
            far.sends.close();

            assertThat(task.down.getInputStream().readAllBytes()).isEqualTo(last);
            assertThat(far.closed.await(20, TimeUnit.SECONDS)).isTrue();
        }
    }

    // Harm: a connection the database ended stays open, and a pool goes on using it.
    @Test
    void aProgramThatEndsClosesTheWay() throws Exception {
        try (TestServer.Pair task = server.pair(withPort() + ":5432")) {
            final FakeEngine.Pipes far = far();
            far.sends.write("bye".getBytes(StandardCharsets.US_ASCII));
            far.sends.close();

            assertThat(
                            new String(
                                    task.down.getInputStream().readAllBytes(),
                                    StandardCharsets.US_ASCII))
                    .isEqualTo("bye");
            assertThat(far.closed.await(20, TimeUnit.SECONDS))
                    .as("though the client never ended its side")
                    .isTrue();
        }
    }

    // Harm: each connection is a process on this host, and a build opens them without number.
    @Test
    void theWaysAreBoundedAndClosingTheServerEndsTheirPrograms() throws Exception {
        final String id = withPort();
        final List<TestServer.Pair> tasks = new ArrayList<>();
        final List<FakeEngine.Pipes> programs = new ArrayList<>();
        try {
            for (int i = 0; i < ContainerServer.WAYS; i++) {
                tasks.add(server.pair(id + ":5432"));
                programs.add(far());
            }

            try (TestServer.Pair more = server.pair(id + ":5432")) {
                assertThat(more.down.getInputStream().read()).isEqualTo(-1);
            }
            assertThat(server.engine.ways).as("one more program").isEmpty();
            assertThat(server.get("/_ping").status())
                    .as("calls have places of their own")
                    .isEqualTo(200);

            server.close();

            for (final FakeEngine.Pipes each : programs) {
                assertThat(each.closed.await(20, TimeUnit.SECONDS)).isTrue();
            }
        } finally {
            for (final TestServer.Pair each : tasks) {
                each.close();
            }
        }
    }

    // Harm: the port becomes a way to anything on this host.
    @Test
    void aWayLeadsToNoOtherContainerAndNoOtherPort() throws Exception {
        final String own = withPort();
        final String foreign = server.engine.foreign(TestServer.OTHER_TASK);

        for (final String target : List.of(foreign + ":5432", own + ":5433")) {
            try (TestServer.Pair pair = server.pair(target)) {
                assertThat(pair.down.getInputStream().read()).as(target).isEqualTo(-1);
            }
        }
        for (final String named :
                List.of(
                        own + ":5432",
                        "down.1.2." + own.substring(0, 12) + ":5432",
                        "down.1.2.127.0.0.1:5432",
                        "down.1.2." + own + ":5432/x",
                        "down.1." + own + ":5432",
                        "side.1.2." + own + ":5432",
                        "down.1.2.api")) {
            assertThat(server.raw("CONNECT " + named + " HTTP/1.0\r\n\r\n").status())
                    .as(named)
                    .isEqualTo(400);
        }
        assertThat(server.engine.ways).isEmpty();
    }

    // Harm: a container made while the task is taken down is left behind.
    @Test
    void closingWaitsForAContainerThatIsBeingMade() throws Exception {
        server.engine.holdCreate = new CountDownLatch(1);
        final Thread build =
                Thread.ofPlatform()
                        .daemon(true)
                        .start(
                                () -> {
                                    try {
                                        server.call("POST", CREATE, TestServer.CREATE);
                                    } catch (IOException ex) {
                                        // The server ends the connection.
                                    }
                                });
        server.engine.creating.await();
        final Thread closing = Thread.ofPlatform().daemon(true).start(server::close);

        closing.join(500);
        assertThat(closing.isAlive()).as("still waiting for the create").isTrue();
        server.engine.holdCreate.countDown();
        closing.join(10_000);

        assertThat(closing.isAlive()).isFalse();
        assertThat(new ContainerCleanup(server.engine).clean(TestServer.TASK).nothing()).isTrue();
        assertThat(server.engine.containers).as("what the build made last").isEmpty();
        build.join(10_000);
    }
}
