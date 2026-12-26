package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.build.stub.StubReader;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.Adapters;
import org.fuin.porelo.testing.TestCollector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Ends the commands that serve a task by the signal a task's end sends them, each in a JVM of its
 * own. Harm guarded: a helper that ends without sending what it recorded last, so the end of every
 * task is missing from its trace and nobody notices.
 */
class ServedTaskEndTest {

    private static final String TASK = "porelo-uc-writer";

    /** What a helper records of each question to the container runtime. */
    private static final String ASKED = "podman container inspect";

    @TempDir Path dir;

    private TestCollector collector;

    private Map<String, String> environment;

    private PoreloPaths paths;

    private Path state;

    /** One line for each call of the stand-in for the container runtime. */
    private Path calls;

    private Path said;

    @BeforeEach
    void open() throws IOException {
        collector = new TestCollector();
        calls = dir.resolve("calls");
        said = dir.resolve("said");
        final Path programs = Files.createDirectory(dir.resolve("programs"));
        // It never knows an answer, which ends no helper: each goes on asking.
        final Path podman =
                Files.writeString(
                        programs.resolve("podman"),
                        "#!/bin/sh\necho call >> '" + calls + "'\necho 'not now' >&2\nexit 125\n");
        assertThat(podman.toFile().setExecutable(true)).isTrue();
        environment =
                Map.of(
                        "PATH",
                        programs + ":" + System.getenv("PATH"),
                        "HOME",
                        dir.toString(),
                        "XDG_CONFIG_HOME",
                        dir.resolve("config").toString(),
                        "XDG_DATA_HOME",
                        dir.resolve("data").toString(),
                        "XDG_STATE_HOME",
                        dir.resolve("state").toString(),
                        "XDG_RUNTIME_DIR",
                        dir.resolve("run").toString(),
                        "GIT_CONFIG_GLOBAL",
                        "/dev/null",
                        "GIT_CONFIG_NOSYSTEM",
                        "1");
        paths = new PoreloPaths(XdgPaths.of(environment::get, dir), dir.resolve("bin"));
        state = Files.createDirectories(paths.tasks().containerState(TASK));
    }

    @AfterEach
    void close() {
        collector.close();
    }

    @Test
    void aGateEndedByASignalSendsItsLastSpans() throws Exception {
        final Path project = paths.projects().defaultProjectFile("uc");
        Files.createDirectories(project.getParent());
        Files.writeString(
                project,
                """
                project:
                  name: uc
                  security_class: offline
                image:
                  from: ubuntu:24.04
                """);
        final Path pid = dir.resolve("p");

        final Process gate =
                started("gate", "serve", "--project", "uc", "--pid-file", pid.toString());

        // Its mirror was made before it wrote its pid.
        endedOnce(gate, () -> written(pid));
        assertThat(collector.received()).as("said: %s", said()).contains("porelo-gate", "git init");
    }

    @Test
    void aWatcherOfTheNetworkEndedByASignalSendsItsLastSpans() throws Exception {
        // The runtime is asked only about a task Porelo recorded.
        TaskIdentityFixture.record(paths, TASK, "uc", "writer", "0123456789ab");
        final Path pid = dir.resolve("p");

        final Process watcher =
                started(
                        "shield",
                        "watch",
                        "--project",
                        "uc",
                        "--container",
                        TASK,
                        "--pid",
                        String.valueOf(ProcessHandle.current().pid()),
                        "--pid-started",
                        "1",
                        "--deny-all",
                        "--events",
                        dir.resolve("events.jsonl").toString(),
                        "--socket",
                        state.resolve("c").toString(),
                        "--pid-file",
                        pid.toString());

        // A second question begins only once the first one's span is closed.
        endedOnce(watcher, () -> written(pid) && lines(calls) >= 2);
        assertThat(collector.received()).as("said: %s", said()).contains("porelo-clearance", ASKED);
    }

    @Test
    void aFollowerOfBuildsEndedByASignalSendsItsLastSpans() throws Exception {
        final Path answers = Files.writeString(dir.resolve("answers.json"), "{}");
        Adapters.install(
                paths.adapterRoots().getFirst(),
                StubReader.FORGE,
                "#!/bin/sh\n"
                        + StubReader.ANSWERS
                        + "='"
                        + answers
                        + "' exec '"
                        + java()
                        + "' -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + StubReader.class.getName()
                        + "' \"$@\"\n");

        final Process follower =
                started(
                        "task",
                        "watch-builds",
                        TASK,
                        "--branch",
                        "porelo/writer",
                        "--upstream",
                        "https://forge.example/uc.git",
                        "--forge",
                        StubReader.FORGE,
                        "--address",
                        "https://forge.example/",
                        "--run=c0ffee/1/1",
                        "--pid-file",
                        dir.resolve("p").toString());

        // Without a credential its first round says so, right after it asked whether the task runs.
        endedOnce(follower, () -> lines(calls) >= 1 && said().contains("porelo: "));
        assertThat(collector.received()).as("said: %s", said()).contains("porelo-builds", ASKED);
    }

    @Test
    void aBrokerOfRepositoriesEndedByASignalSendsItsLastSpans() throws Exception {
        final Path secret = Files.writeString(dir.resolve("secret"), "a-long-password-0123");
        final Path records = paths.xdg().config().resolve("credentials.yml");
        Files.createDirectories(records.getParent());
        Files.writeString(
                records,
                """
                credentials:
                  - id: corp-nexus
                    instance: {adapter: packages, address: 'https://127.0.0.1:1/'}
                    holder: {kind: PERSON}
                    account: {login: builder}
                    kind: basic
                    source: FILE
                    location: '%s'
                    confirmed: false
                """
                        .formatted(secret));
        final Path pid = dir.resolve("p");
        final Path token = dir.resolve("t");
        final int port;
        try (java.net.ServerSocket free = new java.net.ServerSocket(0)) {
            port = free.getLocalPort();
        }

        final Process broker =
                started(
                        "vault",
                        "repositories",
                        "--repository",
                        "corp=corp-nexus|https://127.0.0.1:1/m/",
                        "--port",
                        String.valueOf(port),
                        "--token-file",
                        token.toString(),
                        "--pid-file",
                        pid.toString());

        // Its pid comes before its token, which it publishes once that is recorded.
        endedOnce(broker, () -> written(token) && answered(port, token));
        assertThat(collector.received())
                .as("said: %s", said())
                .contains("porelo-repositories", "task request");
        assertThat(said())
                .as("what it wrote")
                .contains("GET /corp/a.jar", "127.0.0.1:" + port)
                .doesNotContain("porelo_pt_");
    }

    /** Asks the broker for a file; its span is closed before the connection is. */
    private boolean answered(final int port, final Path token) throws IOException {
        try (SocketChannel channel = SocketChannel.open(new InetSocketAddress("127.0.0.1", port))) {
            channel.write(
                    StandardCharsets.UTF_8.encode(
                            "GET /"
                                    + Files.readString(token).strip()
                                    + "/corp/a.jar HTTP/1.1\r\nHost: b\r\n\r\n"));
            final String answer =
                    new String(
                            Channels.newInputStream(channel).readAllBytes(),
                            StandardCharsets.UTF_8);
            assertThat(answer).as("nothing listens there").startsWith("HTTP/1.1 502");
            return true;
        }
    }

    private static Path java() {
        return Path.of(System.getProperty("java.home"), "bin", "java");
    }

    /** Starts this build's own command line, which finds nothing of the account it runs under. */
    private Process started(final String... words) throws IOException {
        final List<String> command =
                new ArrayList<>(
                        List.of(
                                java().toString(),
                                "--enable-native-access=ALL-UNNAMED",
                                "-cp",
                                System.getProperty("java.class.path"),
                                PoreloCli.class.getName()));
        command.addAll(List.of(words));
        final ProcessBuilder builder =
                new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(said.toFile());
        builder.environment().clear();
        builder.environment().putAll(environment);
        builder.environment().putAll(collector.settings());
        return builder.start();
    }

    /** Whether a helper did what it is ended after. */
    @FunctionalInterface
    private interface Ready {
        boolean yet() throws IOException;
    }

    /** Sends SIGTERM as soon as the helper is ready: spans leave by themselves after seconds. */
    private void endedOnce(final Process helper, final Ready ready) throws Exception {
        try {
            final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (!ready.yet()) {
                assertThat(helper.isAlive()).as("it serves; said: %s", said()).isTrue();
                assertThat(System.nanoTime()).as("ready in time; said: %s", said()).isLessThan(end);
                Thread.sleep(10);
            }
            helper.destroy();
            assertThat(helper.waitFor(20, TimeUnit.SECONDS)).as("said: %s", said()).isTrue();
            assertThat(helper.exitValue()).as("ended by SIGTERM; said: %s", said()).isEqualTo(143);
        } finally {
            helper.destroyForcibly();
        }
    }

    private static boolean written(final Path file) throws IOException {
        return Files.exists(file) && Files.size(file) > 0;
    }

    private static long lines(final Path file) throws IOException {
        return Files.exists(file) ? Files.readAllLines(file).size() : 0;
    }

    private String said() throws IOException {
        return Files.exists(said) ? Files.readString(said) : "";
    }
}
