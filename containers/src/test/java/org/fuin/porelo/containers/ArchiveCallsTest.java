package org.fuin.porelo.containers;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.core.archive.Archive;
import org.fuin.porelo.core.archive.TarEntry;
import org.fuin.porelo.core.archive.TarReader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The three calls that copy files, over the whole server and with this machine's own tar. */
class ArchiveCallsTest {

    private static final String V = "/v1.44";

    @TempDir private Path directory;

    private Path inside;

    private TestServer server;

    private final List<LocalTools.Local> begun = new CopyOnWriteArrayList<>();

    @BeforeEach
    void serve() throws Exception {
        inside = Files.createDirectory(directory.resolve("inside"));
        server = new TestServer(directory);
        server.engine.programs =
                (id, command) -> {
                    final LocalTools.Local local = LocalTools.Local.of(command);
                    begun.add(local);
                    return local;
                };
    }

    @AfterEach
    void end() {
        server.close();
        begun.forEach(LocalTools.Local::close);
    }

    private static final byte[] SCRIPT = new Archive().file("/init.sql", "marker").ended();

    private TestServer.Answer put(final String id, final String framing, final byte[] body)
            throws IOException {
        try (Socket socket = server.connect()) {
            TestServer.send(
                    socket,
                    "PUT "
                            + V
                            + "/containers/"
                            + id
                            + "/archive?noOverwriteDirNonDir=true&copyUIDGID=false&path="
                            + inside
                            + " HTTP/1.1\r\nHost: localhost\r\n"
                            + framing
                            + "\r\n\r\n");
            socket.getOutputStream().write(body);
            socket.getOutputStream().flush();
            return TestServer.read(socket);
        }
    }

    private TestServer.Answer put(final String id) throws IOException {
        return put(id, "Content-Length: " + SCRIPT.length, SCRIPT);
    }

    private Path go(final String id) {
        return server.records.waiting(server.records.find(id).waiting()).resolve("go");
    }

    // Harm: PostgreSQL starts without the script that makes its tables, or runs before its start.
    @Test
    void aFileIsCopiedBeforeTheStartAndTheContainerIsStillNotStarted() throws Exception {
        final String id =
                server.created(
                        "{\"Image\":\"postgres:16\",\"HostConfig\":{\"PortBindings\":"
                                + "{\"5432/tcp\":[{\"HostPort\":\"\"}]}}}");
        final Engine.Creation creation = server.engine.containers.get(id).creation;
        assertThat(creation.entrypoint().getLast()).isEqualTo("sh");
        assertThat(creation.command()).containsExactly("docker-entrypoint.sh", "postgres");

        assertThat(put(id).status()).isEqualTo(200);

        assertThat(inside.resolve("init.sql")).hasContent("marker");
        assertThat(go(id)).doesNotExist();
        final var before = server.get(V + "/containers/" + id + "/json");
        assertThat(before.at("State", "Status")).isEqualTo("created");
        assertThat(before.at("State", "Running")).isEqualTo(false);
        assertThat(before.at("Config", "Entrypoint")).isEqualTo(List.of("docker-entrypoint.sh"));
        assertThat(server.get(V + "/containers/json").json()).isEqualTo(List.of());
        assertThat(
                        server.call("POST", V + "/containers/" + id + "/exec", "{\"Cmd\":[\"id\"]}")
                                .status())
                .isEqualTo(409);

        assertThat(put(id).status()).as("a second copy").isEqualTo(200);
        assertThat(server.post(V + "/containers/" + id + "/start").status()).isEqualTo(204);

        assertThat(go(id)).exists();
        assertThat(server.get(V + "/containers/" + id + "/json").at("State", "Running"))
                .isEqualTo(true);
        assertThat(server.engine.asked.stream().filter(("start " + id)::equals))
                .as("podman started it")
                .hasSize(1);
        assertThat(server.post(V + "/containers/" + id + "/start").status()).isEqualTo(304);
    }

    @Test
    void aContainerThatWaitsIsRemovedLikeOneThatWasNeverStarted() throws Exception {
        final String id = server.created(TestServer.CREATE);
        assertThat(put(id).status()).isEqualTo(200);

        assertThat(server.call("DELETE", V + "/containers/" + id, "").status()).isEqualTo(204);

        assertThat(server.engine.containers).isEmpty();
        assertThat(server.folder).isEmptyDirectory();
    }

    @Test
    void aBodyInChunksIsReadAndOneThatBreaksOffIsNoSuccess() throws Exception {
        final String id = server.started(TestServer.CREATE);
        final ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.writeBytes((Integer.toHexString(SCRIPT.length) + "\r\n").getBytes());
        body.writeBytes(SCRIPT);
        body.writeBytes("\r\n0\r\n\r\n".getBytes());

        assertThat(put(id, "Transfer-Encoding: chunked", body.toByteArray()).status())
                .isEqualTo(200);
        assertThat(inside.resolve("init.sql")).hasContent("marker");
        try (Socket socket = server.connect()) {
            TestServer.send(
                    socket,
                    "PUT "
                            + V
                            + "/containers/"
                            + id
                            + "/archive?path="
                            + inside
                            + " HTTP/1.1\r\nHost: x\r\nContent-Length: 9999\r\n\r\n");
            socket.getOutputStream().write(SCRIPT);
            socket.shutdownOutput();
            assertThat(TestServer.read(socket).status()).isEqualTo(400);
        }
    }

    @Test
    void anotherOwnerThanRootIsNotServed() throws Exception {
        final String id = server.started(TestServer.CREATE);

        final var answer =
                server.call("PUT", V + "/containers/" + id + "/archive?copyUIDGID=1&path=/", "");

        assertThat(answer.status()).isEqualTo(400);
        assertThat(answer.text()).contains("copyUIDGID");
        assertThat(begun).isEmpty();
    }

    @Test
    void aFileIsReadBackWithWhatDockerSaysOfIt() throws Exception {
        final String id = server.started(TestServer.CREATE);
        final Path file = Files.writeString(inside.resolve("result"), "marker");
        final String target = V + "/containers/" + id + "/archive?path=" + file;

        final var answer = server.get(target);

        assertThat(answer.status()).isEqualTo(200);
        assertThat(answer.head()).contains("Content-Type: application/x-tar\r\n");
        final String stat = answer.head().split("X-Docker-Container-Path-Stat: ")[1].split("\r")[0];
        assertThat(new String(Base64.getDecoder().decode(stat), StandardCharsets.UTF_8))
                .contains("\"name\":\"result\"", "\"size\":6");
        final TarReader reader = new TarReader(new ByteArrayInputStream(whole(answer)));
        final TarEntry entry = reader.next();
        assertThat(entry.name()).isEqualTo("result");
        final byte[] content = new byte[100];
        assertThat(new String(content, 0, reader.read(content))).isEqualTo("marker");
        assertThat(reader.next()).isNull();

        final var head = server.call("HEAD", target, "");
        assertThat(head.status()).isEqualTo(200);
        assertThat(head.head()).contains("X-Docker-Container-Path-Stat: " + stat);
        assertThat(head.body()).isEmpty();
        assertThat(server.get(target + "-none").status()).isEqualTo(404);
    }

    /** The body in chunks, whose last one says that it is whole. */
    private static byte[] whole(final TestServer.Answer answer) {
        assertThat(answer.head()).contains("Transfer-Encoding: chunked\r\n");
        final String body = new String(answer.body(), StandardCharsets.ISO_8859_1);
        final StringBuilder all = new StringBuilder();
        int at = 0;
        while (true) {
            final int end = body.indexOf("\r\n", at);
            final int length = Integer.parseInt(body.substring(at, end), 16);
            all.append(body, end + 2, end + 2 + length);
            at = end + 2 + length + 2;
            if (length == 0) {
                assertThat(at).isEqualTo(body.length());
                return all.toString().getBytes(StandardCharsets.ISO_8859_1);
            }
        }
    }

    // Harm: a report of the build is cut off in the middle, and the build takes it as whole.
    @Test
    void anArchiveWhoseProgramFailsHasNoLastChunk() throws Exception {
        final String id = server.started(TestServer.CREATE);
        final Path archive = directory.resolve("archive");
        Files.write(archive, new Archive().file("result", "marker").ended());
        final String target = V + "/containers/" + id + "/archive?path=/result";
        final List<Integer> codes = List.of(0, 2);
        for (final int code : codes) {
            server.engine.programs =
                    (any, command) ->
                            LocalTools.Local.of(
                                    List.of("sh", "-c", "cat '" + archive + "'; exit " + code));

            final var answer = server.get(target);

            assertThat(answer.status()).isEqualTo(200);
            final String body = new String(answer.body(), StandardCharsets.ISO_8859_1);
            assertThat(body).contains("marker");
            assertThat(body.endsWith("\r\n0\r\n\r\n"))
                    .as("the end after %s", code)
                    .isEqualTo(code == 0);
        }
    }

    // Harm: the task's stop waits for a client that reads slowly, or for ever.
    @Test
    void theServersEndEndsACopy() throws Exception {
        final String id = server.started(TestServer.CREATE);
        try (Socket socket = server.connect()) {
            TestServer.send(
                    socket,
                    "PUT "
                            + V
                            + "/containers/"
                            + id
                            + "/archive?path="
                            + inside
                            + " HTTP/1.1\r\nHost: x\r\nContent-Length: 9999\r\n\r\n");
            final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (begun.isEmpty() && System.nanoTime() < end) {
                Thread.sleep(10);
            }

            server.close();

            assertThat(begun.getFirst().process().waitFor(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    // Harm: a search engine that is told discovery.type starts as a cluster and never answers.
    @Test
    void aVariableTheShellWouldLoseIsKeptAndOnlyACopyBeforeTheStartIsRefused() throws Exception {
        Files.move(server.carrier.resolve("bash"), server.carrier.resolve("sh"));
        final String id =
                server.created("{\"Image\":\"postgres:16\",\"Env\":[\"discovery.type=single\"]}");
        final Engine.Creation creation = server.engine.containers.get(id).creation;
        assertThat(creation.waiting()).isNull();
        assertThat(creation.entrypoint()).as("the image's own").isNull();

        final var refused = put(id);

        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.text()).contains("discovery.type").contains("bash");
        assertThat(server.post(V + "/containers/" + id + "/start").status()).isEqualTo(204);
        assertThat(begun).isEmpty();
        final String plain = server.created(TestServer.CREATE);
        assertThat(server.engine.containers.get(plain).creation.waiting()).isNotNull();
    }

    @Test
    void aVariableTheShellSetsItselfReachesTheProgramAsItWasGiven() throws Exception {
        final String id = server.created("{\"Image\":\"postgres:16\",\"Env\":[\"SHLVL=7\"]}");

        final Engine.Creation creation = server.engine.containers.get(id).creation;
        assertThat(creation.waiting()).isNull();
        assertThat(creation.variables()).containsEntry("SHLVL", "7");
        assertThat(put(id).text()).contains("SHLVL").doesNotContain("bash");
    }

    @Test
    void nothingIsCopiedIntoAContainerThatHasEnded() throws Exception {
        final String id = server.started(TestServer.CREATE);
        server.post(V + "/containers/" + id + "/kill");

        final var answer = put(id);

        assertThat(answer.status()).isEqualTo(409);
        assertThat(answer.text()).contains("has ended");
        assertThat(begun).isEmpty();
    }
}
