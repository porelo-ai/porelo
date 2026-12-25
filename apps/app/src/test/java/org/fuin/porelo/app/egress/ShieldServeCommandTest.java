package org.fuin.porelo.app.egress;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.TaskIdentityFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.TaskState;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.supervisor.PeerOwners;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.GrantedNames;
import org.fuin.porelo.wire.HelperPid;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * Harm where it is wrong: a name taken back from a task is reached again after its program was
 * started anew, or one half lets through what the other refuses.
 */
class ShieldServeCommandTest {

    private static final String TASK = "porelo-acme-t1";

    /** Has an address on every machine without a network: one the proxy never connects to. */
    private static final String HERE = "localhost";

    private static final String DECIDED = " refused: its address ";

    private static final String NOT_REACHED = " refused: the task may not reach this name";

    @TempDir Path dir;

    private final StringWriter said = new StringWriter();

    private PoreloContext context;

    private Path state;

    private int resolverPort;

    private int lookupPort;

    private int httpPort;

    private int httpsPort;

    private Thread serving;

    /** Stands in for the socket tables, or {@code null} for this machine's. */
    private PeerOwners owners;

    private final AtomicInteger code = new AtomicInteger(-1);

    @BeforeEach
    void aTaskWithItsRecords() throws Exception {
        context =
                new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(
                                XdgPaths.of(
                                        name ->
                                                switch (name) {
                                                    case "XDG_STATE_HOME" ->
                                                            dir.resolve("state").toString();
                                                    case "XDG_RUNTIME_DIR" ->
                                                            dir.resolve("run").toString();
                                                    default -> null;
                                                },
                                        dir),
                                dir.resolve("bin")),
                        arguments -> 0);
        TaskIdentityFixture.running(context.paths(), TASK, "acme", "t1", "a".repeat(64));
        state = context.paths().tasks().containerState(TASK);
    }

    @AfterEach
    void stop() throws Exception {
        if (serving != null) {
            serving.interrupt();
            serving.join(10_000);
            assertThat(serving.isAlive()).as("still serving").isFalse();
            serving = null;
        }
    }

    private void start(final String... more) throws Exception {
        final List<ServerSocket> free = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            free.add(new ServerSocket(0));
        }
        resolverPort = free.get(0).getLocalPort();
        httpPort = free.get(1).getLocalPort();
        httpsPort = free.get(2).getLocalPort();
        lookupPort = free.get(3).getLocalPort();
        for (final ServerSocket each : free) {
            each.close();
        }
        Files.deleteIfExists(state.resolve("egress.pid"));
        // What an earlier program said is not this one's, which is waited for below.
        said.getBuffer().setLength(0);
        final List<String> arguments =
                new ArrayList<>(
                        List.of(
                                "shield",
                                "serve",
                                "--state",
                                state.toString(),
                                "--pid-file",
                                state.resolve("egress.pid").toString(),
                                "--resolver-port",
                                String.valueOf(resolverPort),
                                "--lookup-port",
                                String.valueOf(lookupPort),
                                "--http-port",
                                String.valueOf(httpPort),
                                "--https-port",
                                String.valueOf(httpsPort),
                                "--answer",
                                "127.0.0.2"));
        arguments.addAll(List.of(more));
        final CommandLine porelo = PoreloCli.commandLine(context);
        porelo.setOut(new PrintWriter(said));
        porelo.setErr(new PrintWriter(said));
        if (owners != null) {
            final ShieldServeCommand command =
                    porelo.getSubcommands()
                            .get("shield")
                            .getSubcommands()
                            .get("serve")
                            .getCommand();
            command.ownersFrom(owners);
        }
        serving =
                Thread.ofPlatform()
                        .start(() -> code.set(porelo.execute(arguments.toArray(String[]::new))));
        for (int i = 0; i < 400 && !said.toString().contains("https     "); i++) {
            assertThat(serving.isAlive()).as("said: %s", said).isTrue();
            Thread.sleep(25);
        }
    }

    /** What the task's records hold once it was stopped and its machine started again. */
    private void resumed() throws Exception {
        stop();
        new TaskState(context).save(TASK);
        try (var walk = Files.walk(state)) {
            for (final Path each : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(each);
            }
        }
        new TaskState(context).restore(TASK);
    }

    /** As a widening writes it down. */
    private void grant(final String name) throws IOException {
        GrantedNames.add(state, name);
        GrantedNames.supersede(state, name);
    }

    /** As a withdrawal writes it down. */
    private void withdraw(final String name) throws IOException {
        GrantedNames.withdraw(state, name);
        GrantedNames.remove(state, name);
    }

    /** Asks the resolver, and returns the code of its answer, or -1 where it gave none. */
    private int asked(final String name) throws Exception {
        final var question = new java.io.ByteArrayOutputStream();
        question.writeBytes(new byte[] {0, 1, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0});
        for (final String label : name.split("\\.")) {
            question.write(label.length());
            question.writeBytes(label.getBytes(StandardCharsets.US_ASCII));
        }
        question.writeBytes(new byte[] {0, 0, 1, 0, 1});
        try (Socket socket = new Socket(InetAddress.ofLiteral("127.0.0.1"), lookupPort)) {
            socket.setSoTimeout(5000);
            socket.getOutputStream().write(question.toByteArray());
            socket.shutdownOutput();
            final byte[] answer = socket.getInputStream().readAllBytes();
            return answer.length == 0 ? -1 : answer[3] & 15;
        } catch (final SocketException ex) {
            // Closed before it was read, which the kernel answers with a reset.
            return -1;
        }
    }

    /** Asks the proxy for a name, and returns the line it wrote on it. */
    private String line(final String name) throws Exception {
        final Path log = state.resolve(ShieldServeCommand.PROXY_LOG);
        final int before = Files.readAllLines(log).size();
        try (Socket client = new Socket(InetAddress.ofLiteral("127.0.0.1"), httpPort)) {
            client.setSoTimeout(10_000);
            client.getOutputStream()
                    .write(
                            ("GET / HTTP/1.1\r\nHost: " + name + "\r\n\r\n")
                                    .getBytes(StandardCharsets.US_ASCII));
            final InputStream in = client.getInputStream();
            assertThat(in.read()).as("closed").isEqualTo(-1);
        } catch (final SocketException ex) {
            // Reset, which is closed too.
        }
        for (int i = 0; i < 200 && Files.readAllLines(log).size() == before; i++) {
            Thread.sleep(25);
        }
        return Files.readAllLines(log).getLast();
    }

    @Test
    void grantsAndWithdrawalsHoldInAProgramStartedAnewOverTheSameRecords() throws Exception {
        final String[] declared = {"--allow", "one.example.org,two.example.org"};
        start(declared);
        assertThat(asked(HERE)).as("before it is granted").isEqualTo(3);
        assertThat(line(HERE)).endsWith(NOT_REACHED);
        grant(HERE);
        grant("gone.example.org");
        assertThat(asked(HERE)).as("granted while it runs").isZero();
        assertThat(line(HERE)).contains(DECIDED);
        withdraw("gone.example.org");
        withdraw("two.example.org");

        resumed();
        start(declared);

        assertThat(asked(HERE)).as("granted").isZero();
        assertThat(line(HERE)).as("let through as far as its address").contains(DECIDED);
        assertThat(asked("one.example.org")).as("declared").isZero();
        for (final String withdrawn : List.of("gone.example.org", "two.example.org")) {
            assertThat(asked(withdrawn)).as("%s, withdrawn", withdrawn).isEqualTo(3);
            assertThat(line(withdrawn)).endsWith(NOT_REACHED);
        }

        withdraw(HERE);
        resumed();
        start(declared);

        assertThat(asked(HERE)).as("withdrawn").isEqualTo(3);
        assertThat(line(HERE)).endsWith(NOT_REACHED);
        grant(HERE);
        assertThat(asked(HERE)).as("granted once more").isZero();
    }

    @Test
    void recordsThatDoNotReadRefuseEveryName() throws Exception {
        start("--allow", HERE);
        assertThat(asked(HERE)).isZero();

        Files.writeString(state.resolve(GrantedNames.WITHDRAWALS), "marker");

        assertThat(asked(HERE)).isEqualTo(3);
        assertThat(line(HERE)).endsWith(NOT_REACHED);
    }

    @Test
    void whatAnotherAccountOfTheMachineSendsIsNotServed() throws Exception {
        owners = (peer, local) -> List.of(new PeerOwners.Owner(4711, true));
        start("--allow", HERE);

        assertThat(line(HERE)).endsWith(" - - refused: another account connected, uid 4711");
        assertThat(asked(HERE)).as("no answer").isEqualTo(-1);
        assertThat(state.resolve(ShieldServeCommand.RESOLVER_LOG)).isEmptyFile();
    }

    @Test
    void aConnectionWhoseAccountCannotBeToldIsNotSaidToBeAnothers() throws Exception {
        // As the socket tables read once the far end is closed again.
        owners = (peer, local) -> List.of();
        start("--allow", HERE);

        assertThat(line(HERE)).endsWith(" - - refused: the account that connected cannot be told");
    }

    @Test
    void aConnectionThatWaitsTooLongForItsCheckIsSaid() throws Exception {
        context = context.withLimits(org.fuin.porelo.wire.LimitFactors.parse("machines=0.1"));
        final CountDownLatch over = new CountDownLatch(1);
        owners =
                (peer, local) -> {
                    try {
                        over.await();
                    } catch (final InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                    return List.of();
                };
        start("--allow", HERE);
        final Path log = state.resolve(ShieldServeCommand.PROXY_LOG);
        final String said = " - - refused: too many connections wait for their account's check";
        try (Socket first = new Socket(InetAddress.ofLiteral("127.0.0.1"), httpPort);
                Socket second = new Socket(InetAddress.ofLiteral("127.0.0.1"), httpPort)) {
            for (int i = 0; i < 200 && !Files.readString(log).contains(said); i++) {
                Thread.sleep(25);
            }
            assertThat(first.isConnected() && second.isConnected()).isTrue();
        } finally {
            over.countDown();
        }

        assertThat(Files.readAllLines(log)).anyMatch(line -> line.endsWith(said));
    }

    @Test
    void itRecordsItsProcessAndWritesLogsOnlyItsAccountReads() throws Exception {
        start("--host-service", "db.example.org", "--host-address", "192.0.2.9");

        assertThat(HelperPid.verified(state.resolve("egress.pid")))
                .map(ProcessHandle::pid)
                .contains(ProcessHandle.current().pid());
        assertThat(asked("db.example.org")).isZero();
        for (final String log :
                List.of(ShieldServeCommand.RESOLVER_LOG, ShieldServeCommand.PROXY_LOG)) {
            assertThat(
                            PosixFilePermissions.toString(
                                    Files.getPosixFilePermissions(state.resolve(log))))
                    .as(log)
                    .isEqualTo("rw-------");
        }
        assertThat(Files.readString(state.resolve(ShieldServeCommand.RESOLVER_LOG)))
                .matches("[-0-9]+T[:0-9]+Z A db\\.example\\.org allowed\n");
    }

    @Test
    void whatItCannotServeIsSaidAndEndsIt() throws Exception {
        try (ServerSocket taken = new ServerSocket(0, 1, InetAddress.ofLiteral("127.0.0.1"))) {
            assertThat(run(String.valueOf(taken.getLocalPort()), "127.0.0.2")).isEqualTo(73);
            assertThat(said.toString()).contains("porelo: cannot serve the task's names");
        }
        assertThat(run("1", "::1")).as("no IPv4 address").isEqualTo(2);
        assertThat(run("1", "127.0.0.2", "--host-service", "db")).isEqualTo(2);
        for (final String option : List.of("--allow", "--refuse", "--host-service")) {
            for (final String name : List.of(".example.org", "*.example.org", "192.0.2.7")) {
                assertThat(
                                run(
                                        "1",
                                        "127.0.0.2",
                                        "--host-address=192.0.2.9",
                                        option + "=b.example.org," + name))
                        .as("%s %s", option, name)
                        .isEqualTo(2);
            }
        }
        assertThat(state.resolve("egress.pid")).doesNotExist();
    }

    @Test
    void aTaskWithoutAProxyIsServedItsNamesAndHasNoWebPorts() throws Exception {
        // Harm: a port of this host is held for a proxy the task never uses.
        try (ServerSocket free = new ServerSocket(0);
                ServerSocket second = new ServerSocket(0)) {
            resolverPort = free.getLocalPort();
            lookupPort = second.getLocalPort();
        }
        final CommandLine porelo = PoreloCli.commandLine(context);
        porelo.setOut(new PrintWriter(said));
        porelo.setErr(new PrintWriter(said));
        final String[] arguments = {
            "shield",
            "serve",
            "--state",
            state.toString(),
            "--pid-file",
            state.resolve("egress.pid").toString(),
            "--resolver-port",
            String.valueOf(resolverPort),
            "--lookup-port",
            String.valueOf(lookupPort),
            "--answer",
            "127.0.0.2",
            "--host-service",
            "db.example.org",
            "--host-address",
            "192.0.2.9"
        };
        serving = Thread.ofPlatform().start(() -> code.set(porelo.execute(arguments)));
        for (int i = 0; i < 400 && !said.toString().contains("lookups   "); i++) {
            assertThat(serving.isAlive()).as("said: %s", said).isTrue();
            Thread.sleep(25);
        }

        assertThat(asked("db.example.org")).isZero();
        assertThat(said.toString()).doesNotContain("http ", "https ");
        stop();
        assertThat(run(null, "127.0.0.2")).as("one of the two web ports alone").isEqualTo(2);
    }

    private int run(final String httpsPort, final String answer, final String... more) {
        final List<String> arguments =
                new ArrayList<>(
                        List.of(
                                "shield",
                                "serve",
                                "--state",
                                state.toString(),
                                "--pid-file",
                                state.resolve("egress.pid").toString(),
                                "--resolver-port=0",
                                "--lookup-port=0",
                                "--http-port=0",
                                "--answer",
                                answer));
        if (httpsPort != null) {
            arguments.add("--https-port=" + httpsPort);
        }
        arguments.addAll(List.of(more));
        final CommandLine porelo = PoreloCli.commandLine(context);
        porelo.setOut(new PrintWriter(said));
        porelo.setErr(new PrintWriter(said));
        return porelo.execute(arguments.toArray(String[]::new));
    }
}
