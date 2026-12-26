package org.fuin.porelo.containers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests a connection that comes as two sockets, one for each direction. Harm: the end of a long
 * answer is lost, or a build waits for one that never comes.
 */
class TwoDirectionsTest {

    private static final String API = "api:1";

    private static final String PING = "GET /_ping HTTP/1.1\r\n\r\n";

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

    private static String rest(final Socket socket) throws IOException {
        return new String(socket.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
    }

    private static void silent(final Socket down) throws IOException {
        down.setSoTimeout(700);
        assertThatThrownBy(() -> down.getInputStream().read())
                .as("neither a byte nor an end")
                .isInstanceOf(SocketTimeoutException.class);
        down.setSoTimeout(20_000);
    }

    /** Runs the same at once and gives back each one's result. */
    private static <T> List<T> together(final int times, final Callable<T> each) throws Exception {
        try (ExecutorService threads = Executors.newFixedThreadPool(times)) {
            final List<Future<T>> running = new ArrayList<>();
            for (int i = 0; i < times; i++) {
                running.add(threads.submit(each));
            }
            final List<T> done = new ArrayList<>();
            for (final Future<T> one : running) {
                done.add(one.get(100, TimeUnit.SECONDS));
            }
            return done;
        }
    }

    @Test
    void aCallIsAnsweredWhicheverHalfComesFirst() throws Exception {
        for (final List<String> order : List.of(List.of("down", "up"), List.of("up", "down"))) {
            final String key = server.key();
            try (Socket first = server.half(order.getFirst(), key, API);
                    Socket second = server.half(order.getLast(), key, "api:2375")) {
                final Socket up = order.getFirst().equals("up") ? first : second;
                final Socket down = up == first ? second : first;
                TestServer.send(up, PING);

                assertThat(TestServer.read(down).text()).as(order.toString()).isEqualTo("OK");
                assertThat(rest(up)).as("on the client's own direction").isEmpty();
            }
        }
    }

    @Test
    void aHundredLongAnswersOfAPortArriveWholeAfterTheClientsEnd() throws Exception {
        final String id = withPort();
        final byte[] answer = new byte[3 << 20];
        for (int i = 0; i < answer.length; i++) {
            answer[i] = (byte) (i * 31 + (i >> 11));
        }

        final List<Boolean> whole =
                together(
                        100,
                        () -> {
                            try (TestServer.Pair pair = server.pair(id + ":5432")) {
                                TestServer.send(pair.up, "query");
                                pair.end();
                                // Any of the programs: each gets the same and answers the same.
                                final FakeEngine.Pipes far = far();
                                final byte[] got = far.got.readAllBytes();
                                final Thread sends =
                                        Thread.ofPlatform()
                                                .daemon(true)
                                                .start(
                                                        () -> {
                                                            try {
                                                                far.sends.write(answer);
                                                                far.sends.close();
                                                            } catch (IOException ex) {
                                                                // Seen as an answer cut short.
                                                            }
                                                        });
                                final byte[] read = pair.down.getInputStream().readAllBytes();
                                sends.join();
                                return got.length == 5 && Arrays.equals(read, answer);
                            }
                        });

        assertThat(whole).hasSize(100).containsOnly(true);
    }

    @Test
    void longOutputsOfACommandArriveWholeAfterTheClientsEnd() throws Exception {
        final String id = server.started(TestServer.CREATE);
        server.engine.printed = "0123456789abcdef".repeat(3 << 16);

        final List<Integer> lengths =
                together(
                        ContainerServer.REQUESTS / 2,
                        () -> {
                            final String exec =
                                    (String)
                                            server.call(
                                                            "POST",
                                                            "/containers/" + id + "/exec",
                                                            "{\"Tty\":true,\"Cmd\":[\"x\"]}")
                                                    .at("Id");
                            try (TestServer.Pair pair = server.pair(API)) {
                                TestServer.send(
                                        pair.up,
                                        TestServer.request(
                                                "POST", "/exec/" + exec + "/start", "{}"));
                                pair.end();
                                return TestServer.read(pair.down).body().length;
                            }
                        });

        assertThat(lengths).containsOnly(3 << 20);
    }

    @Test
    void theClientsEndNeverEndsNorShortensAnAnswerThatIsStillToCome() throws Exception {
        try (TestServer.Pair pair = server.pair(withPort() + ":5432")) {
            final FakeEngine.Pipes far = far();
            pair.end();
            assertThat(far.got.read()).as("the end is handed on").isEqualTo(-1);

            silent(pair.down);

            far.sends.write("late".getBytes(StandardCharsets.US_ASCII));
            far.sends.close();
            assertThat(rest(pair.down)).isEqualTo("late");
        }
    }

    @Test
    void theClientsEndNeitherEndsAFollowedLogNorAWait() throws Exception {
        final String id = server.started(TestServer.CREATE);
        try (TestServer.Pair log = server.pair(API);
                TestServer.Pair wait = server.pair(API)) {
            TestServer.send(
                    log.up, "GET /containers/" + id + "/logs?stdout=1&follow=1 HTTP/1.1\r\n\r\n");
            log.end();
            TestServer.send(wait.up, "POST /containers/" + id + "/wait HTTP/1.1\r\n\r\n");
            wait.end();
            TestServer.head(log.down.getInputStream());

            silent(log.down);
            silent(wait.down);

            server.post("/containers/" + id + "/kill");
            assertThat(log.down.getInputStream().read()).isEqualTo(-1);
            assertThat(TestServer.read(wait.down).at("StatusCode")).isEqualTo(137L);
        }
    }

    // Harm: builds that were ended keep every place, and the next one is refused.
    @Test
    void aClientThatLeavesGivesItsPlaceBackThoughNothingIsWritten() throws Exception {
        final String id = server.started(TestServer.CREATE);
        final List<TestServer.Pair> pairs = new ArrayList<>();
        for (int i = 0; i < ContainerServer.REQUESTS; i++) {
            final TestServer.Pair pair = server.pair(API);
            pairs.add(pair);
            TestServer.send(
                    pair.up,
                    i % 2 == 0
                            ? "POST /containers/" + id + "/wait HTTP/1.1\r\n\r\n"
                            : "GET /containers/" + id + "/logs?stdout=1&follow=1 HTTP/1.1\r\n\r\n");
        }
        awaitPing(503);

        for (final TestServer.Pair each : pairs) {
            each.close();
        }

        awaitPing(200);
        assertThat(server.engine.containers.get(id).running()).isTrue();
    }

    private void awaitPing(final int status) throws Exception {
        final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        int seen;
        do {
            seen = server.get("/_ping").status();
        } while (seen != status && System.nanoTime() < end);
        assertThat(seen).isEqualTo(status);
    }

    @Test
    void aClientThatLeavesEndsTheProgramThatCarriedForIt() throws Exception {
        final TestServer.Pair pair = server.pair(withPort() + ":5432");
        final FakeEngine.Pipes far = far();

        pair.close();

        assertThat(far.closed.await(20, TimeUnit.SECONDS)).isTrue();
    }

    private void answers(final Socket up, final Socket down) throws IOException {
        TestServer.send(up, PING);
        assertThat(TestServer.read(down).text()).isEqualTo("OK");
    }

    @Test
    void theSameHalfTwiceIsClosedAndTheFirstStillFindsItsOther() throws Exception {
        for (final String direction : List.of("up", "down")) {
            final String key = server.key();
            try (Socket first = server.half(direction, key, API);
                    Socket again = server.half(direction, key, API)) {
                assertThat(again.getInputStream().read()).as(direction).isEqualTo(-1);
                try (Socket other = server.half(direction.equals("up") ? "down" : "up", key, API)) {
                    answers(
                            direction.equals("up") ? first : other,
                            direction.equals("up") ? other : first);
                }
            }
        }
    }

    // Harm: an answer of one container goes to who asked another.
    @Test
    void aHalfForAnotherTargetIsClosedAndTheFirstStillFindsItsOther() throws Exception {
        final String id = withPort();
        final String key = server.key();
        try (Socket down = server.half("down", key, API);
                Socket container = server.half("up", key, id + ":5432")) {
            assertThat(container.getInputStream().read()).isEqualTo(-1);
            assertThat(server.engine.ways).isEmpty();
            try (Socket up = server.half("up", key, API)) {
                answers(up, down);
            }
        }
    }

    @Test
    void theSamePairTwiceIsClosedWhileTheFirstIsAtWork() throws Exception {
        final String target = withPort() + ":5432";
        final String key = server.key();
        try (Socket down = server.half("down", key, target);
                Socket up = server.half("up", key, target)) {
            final FakeEngine.Pipes far = far();
            for (final String direction : List.of("down", "up")) {
                try (Socket again = server.half(direction, key, target)) {
                    assertThat(again.getInputStream().read()).as(direction).isEqualTo(-1);
                }
            }
            TestServer.send(up, "x");
            assertThat(far.got.read()).as("the first one").isEqualTo('x');
            far.sends.close();
            assertThat(rest(down)).isEmpty();
        }
    }

    @Test
    void aHalfThatStaysAloneIsClosed(@TempDir final Path other) throws Exception {
        try (TestServer hasty =
                        new TestServer(other, (peers, here) -> peers, Duration.ofMillis(300));
                Socket down = hasty.half("down", hasty.key(), API);
                Socket up = hasty.half("up", hasty.key(), API)) {
            assertThat(down.getInputStream().read()).isEqualTo(-1);
            assertThat(up.getInputStream().read()).isEqualTo(-1);
        }
    }

    @Test
    void halvesThatWaitAreBoundedAndTakeNoPlaceOfACall() throws Exception {
        final List<Socket> waiting = new ArrayList<>();
        try {
            final String first = server.key();
            waiting.add(server.half("down", first, API));
            for (int i = 1; i < Halves.MOST; i++) {
                waiting.add(server.half("down", server.key(), API));
            }

            try (Socket more = server.half("down", server.key(), API)) {
                assertThat(more.getInputStream().read()).isEqualTo(-1);
            }
            assertThat(server.get("/_ping").status()).isEqualTo(200);
            try (Socket up = server.half("up", first, API)) {
                answers(up, waiting.getFirst());
            }
        } finally {
            for (final Socket each : waiting) {
                each.close();
            }
        }
    }

    // Harm: another account's bytes become the second half of the person's connection.
    @Test
    void eachHalfIsAskedWhoseItIs(@TempDir final Path other) throws Exception {
        final AtomicBoolean own = new AtomicBoolean(true);
        try (TestServer checked =
                        new TestServer(
                                other,
                                (peers, here) -> own.get() ? peers : Set.of(),
                                Duration.ofSeconds(20));
                Socket down = checked.half("down", "1.1", API)) {
            own.set(false);
            try (Socket up = checked.connect()) {
                // Well before the time a request may take, which would end it too.
                up.setSoTimeout(5_000);
                assertThat(up.getInputStream().read()).as("closed unread").isEqualTo(-1);
            }
            own.set(true);
            try (Socket up = checked.half("up", "1.1", API)) {
                answers(up, down);
            }
        }
    }

    @Test
    void aSocketThatWaitsForItsOtherHalfIsClosedWithTheServer() throws Exception {
        try (Socket down = server.half("down", server.key(), API)) {
            server.close();

            assertThat(down.getInputStream().read()).isEqualTo(-1);
        }
    }
}
