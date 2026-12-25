package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.runtime.ForwarderSockets;
import org.fuin.porelo.runtime.container.TaskCommands;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.shield.Destination;
import org.fuin.porelo.shield.HostEndpoint;
import org.fuin.porelo.wire.HelperPid;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A task's resolver and proxy and the forwarder to them, with a shell script in the program's
 * place: what it is started with, that nothing is left where it does not come up, and that the
 * forwarder is shown to listen before the start goes on.
 */
class NetworkServicesTest {

    private static final String CONTAINER = "porelo-uc-1";

    private static final NetworkServices.Ports FIRST = new NetworkServices.Ports(41, 42, 43);

    private static final NetworkServices.Ports SECOND = new NetworkServices.Ports(51, 52, 53);

    private static final InetAddress LOOPBACK = InetAddress.ofLiteral("127.0.0.1");

    @TempDir Path dir;

    private final List<TaskHelpers.Helper> recorded = new ArrayList<>();

    private final List<Process> begun = new ArrayList<>();

    private final List<NetworkServices.Ports> choices = new ArrayList<>(List.of(FIRST, SECOND));

    private final RecordingRuntime runtime = new RecordingRuntime();

    @AfterEach
    void endWhatWasStarted() {
        begun.forEach(Process::destroyForcibly);
    }

    @Test
    void theProgramIsUpAndRecordedToStartBeforeTheContainerWithThePortsItHolds() {
        final NetworkServices.Ports ports =
                services("record; exec sleep 60").start(CONTAINER, guarded("example.com"), 0);

        assertThat(ports).isEqualTo(FIRST);
        assertThat(begun).singleElement().satisfies(each -> assertThat(each.isAlive()).isTrue());
        assertThat(recorded)
                .singleElement()
                .satisfies(
                        helper -> {
                            assertThat(helper.name()).isEqualTo("egress");
                            assertThat(helper.phase()).isEqualTo(TaskHelpers.BEFORE);
                            assertThat(NetworkServices.recorded(List.of(helper))).contains(FIRST);
                            assertThat(NetworkServices.names(List.of(helper)))
                                    .containsExactly("example.com");
                        });
    }

    @Test
    void aProgramThatDoesNotComeUpRefusesTheStartAndIsEnded() {
        // Harm: a task runs without its resolver, or its failed start leaves a program behind.
        assertThatThrownBy(
                        () ->
                                services("echo no >&2; exit 2")
                                        .start(CONTAINER, guarded("example.com"), 0))
                .isInstanceOf(NetworkServices.Down.class)
                .hasMessageContaining("did not come up")
                .hasMessageContaining("egress.log");

        assertThat(begun).as("never tried again").hasSize(1);
        assertThat(begun).noneMatch(Process::isAlive);
        assertThat(recorded).as("a resume starts nothing that never ran").isEmpty();
        assertThat(state().resolve("egress.pid")).doesNotExist();
    }

    @Test
    void aPortAnotherProgramTookBetweenChoiceAndUseIsLeftForAnother() {
        final NetworkServices.Ports ports =
                services("case \"$*\" in *' 41 '*) exit 73 ;; esac; record; exec sleep 60")
                        .start(CONTAINER, guarded("example.com"), 0);

        assertThat(ports).isEqualTo(SECOND);
        assertThat(begun).hasSize(2);
        assertThat(recorded).hasSize(1);
    }

    @Test
    void anAddressAmongTheAllowedEntriesIsKeptFromTheProgramWhichWouldNotStartWithIt() {
        // Harm: the program ends with exit 2 for an address, so the project's tasks never start.
        final List<String> command =
                command(
                        new NetworkServices.Names(
                                SecurityClass.GUARDED,
                                List.of("example.com", "192.168.1.5", "10.0.0.0/8", "1.2.3.0x4"),
                                List.of("203.0.113.7", "www.example.com"),
                                List.of("forge.example", "127.0.0.1")));

        assertThat(command)
                .containsSequence("--allow", "example.com")
                .containsSequence("--refuse", "www.example.com")
                .containsSequence("--host-service", "forge.example")
                .noneMatch(each -> each.contains("192.168.1.5") || each.contains("203.0.113.7"));
    }

    @Test
    void aTaskWithNothingButAddressesAllowedStartsWithNoAllowedName() {
        assertThat(command(guarded("192.168.1.5"))).doesNotContain("--allow");
    }

    @Test
    void anOfflineTaskIsGivenItsHostServicesAloneAndNoWayToAProxy() {
        final List<String> command =
                command(
                        new NetworkServices.Names(
                                SecurityClass.OFFLINE,
                                List.of("example.com"),
                                List.of(),
                                List.of("forge.example")));

        assertThat(command)
                .doesNotContain("--allow", "example.com", "--http-port", "--https-port")
                .containsSequence("--host-service", "forge.example");
        assertThat(NetworkServices.endpoints(FIRST, SecurityClass.OFFLINE))
                .extracting(HostEndpoint::port, HostEndpoint::protocol)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(41, Destination.Protocol.UDP),
                        org.assertj.core.groups.Tuple.tuple(41, Destination.Protocol.TCP));
        assertThat(NetworkServices.forwarder(FIRST, false, LimitFactors.DEFAULT))
                .contains("UDP4-RECVFROM:53", "TCP4-LISTEN:53")
                .doesNotContain("LISTEN:80", "LISTEN:443");
    }

    @Test
    void anOfflineTaskComesBackWhateverHoldsThePortsItNeverHad() throws IOException {
        // Harm: a task without a proxy is refused its return over a port nothing of it uses.
        final int free;
        try (ServerSocket resolver = new ServerSocket(0, 1, LOOPBACK)) {
            free = resolver.getLocalPort();
        }
        try (ServerSocket other = new ServerSocket(0, 1, LOOPBACK)) {
            choices.addFirst(
                    new NetworkServices.Ports(free, other.getLocalPort(), other.getLocalPort()));
            services("record; exec sleep 60")
                    .start(
                            CONTAINER,
                            new NetworkServices.Names(
                                    SecurityClass.OFFLINE, List.of(), List.of(), List.of()),
                            0);

            assertThat(NetworkServices.recorded(recorded))
                    .hasValueSatisfying(
                            ports -> {
                                assertThat(ports.resolver()).isEqualTo(free);
                                assertThat(NetworkServices.taken(ports)).isNull();
                            });
        }
    }

    @Test
    void nothingRunAsTheRootIsFoundThroughTheImagesOwnPath() {
        // Harm: an image whose path begins with a folder the agent writes runs the agent's file
        // as the container's root when the task comes back.
        container();

        services("").forward(CONTAINER, FIRST, SecurityClass.GUARDED);

        assertThat(task().runs)
                .hasSizeGreaterThanOrEqualTo(3)
                .allSatisfy(
                        run ->
                                assertThat(run.command())
                                        .startsWith("/usr/bin/env", "-i", "PATH=/usr/bin:/bin"));
    }

    @Test
    void socketsThatCouldNotBeReadShowNoForwarder() {
        container();
        task().answers.put("cat", new RecordingRuntime.Reply(1, ForwarderSockets.LISTENING));

        assertThatThrownBy(
                        () ->
                                services("", quick())
                                        .forward(CONTAINER, FIRST, SecurityClass.GUARDED))
                .isInstanceOf(NetworkServices.Down.class)
                .hasMessageContaining("sockets")
                .hasMessageContaining("could not be read");
    }

    @Test
    void noCallOfTheForwardersStartWaitsLongerThanIsLeftOfItsLimit() {
        // Harm: one exec that never returns holds the start of the task for good.
        container();
        final TaskCommands recording = runtime.commands();
        final List<Object> limits = new ArrayList<>();
        final TaskCommands noting =
                (TaskCommands)
                        java.lang.reflect.Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {TaskCommands.class},
                                (proxy, method, arguments) -> {
                                    limits.add(
                                            arguments[arguments.length - 1] instanceof Duration d
                                                    ? d
                                                    : "none");
                                    return method.invoke(recording, arguments);
                                });

        services("", LimitFactors.DEFAULT, () -> noting)
                .forward(CONTAINER, FIRST, SecurityClass.GUARDED);

        assertThat(limits)
                .hasSizeGreaterThanOrEqualTo(3)
                .allSatisfy(
                        limit ->
                                assertThat(limit)
                                        .isInstanceOfSatisfying(
                                                Duration.class,
                                                each ->
                                                        assertThat(each)
                                                                .isPositive()
                                                                .isLessThanOrEqualTo(
                                                                        Duration.ofSeconds(10))));
    }

    @Test
    void theForwarderIsTheRootsAndIsShownToListenOnEveryPort() {
        container();

        services("").forward(CONTAINER, FIRST, SecurityClass.GUARDED);

        assertThat(task().runs)
                .filteredOn(RecordingRuntime.Run::detached)
                .singleElement()
                .satisfies(
                        run -> {
                            assertThat(run.user()).isEqualTo("root");
                            assertThat(run.command().getLast())
                                    .contains(
                                            "TCP4-LISTEN:443,bind=127.0.0.2,backlog=256,fork"
                                                    + " TCP4:169.254.1.2:43",
                                            "TCP4-LISTEN:80,bind=127.0.0.2,backlog=256,fork"
                                                    + " TCP4:169.254.1.2:42",
                                            "UDP4-RECVFROM:53,bind=127.0.0.2,fork"
                                                    + " UDP4-SENDTO:169.254.1.2:41");
                        });
    }

    @Test
    void aForwarderThatDoesNotListenRefusesTheStartNamingThePort() {
        container();
        task().answers
                .put(
                        "cat",
                        new RecordingRuntime.Reply(
                                0,
                                ForwarderSockets.LISTENING.replace(
                                        "0200007F:01BB", "0200007F:01BC")));

        assertThatThrownBy(
                        () ->
                                services("", quick())
                                        .forward(CONTAINER, FIRST, SecurityClass.GUARDED))
                .isInstanceOf(NetworkServices.Down.class)
                .hasMessageContaining("does not listen on tcp 443");
    }

    @Test
    void anImageWithoutTheForwarderRefusesTheStartNamingThePackage() {
        container();
        task().answers.put("test", new RecordingRuntime.Reply(1, ""));

        assertThatThrownBy(() -> services("").forward(CONTAINER, FIRST, SecurityClass.GUARDED))
                .isInstanceOf(NetworkServices.Down.class)
                .hasMessageContaining("install the package socat");
    }

    @Test
    void aPortTheAgentsUserListensOnIsNotTheForwarders() {
        // Harm: a program of the agent's answers the task's names in the forwarder's place.
        final String agents =
                ForwarderSockets.LISTENING.replaceAll(
                        "(0200007F:0050 .* 00000000 +)0( +0 )", "$11000$2");

        assertThat(NetworkServices.missing(agents, true)).containsExactly("tcp 80");
        assertThat(NetworkServices.missing(ForwarderSockets.LISTENING, true)).isEmpty();
    }

    @Test
    void aRecordedPortAnotherProgramHoldsIsNamed() throws IOException {
        try (ServerSocket other = new ServerSocket(0, 1, LOOPBACK)) {
            final int port = other.getLocalPort();
            assertThat(NetworkServices.taken(new NetworkServices.Ports(port, port, port)))
                    .contains("port " + port, "resolver", "another program");
        }
    }

    private static NetworkServices.Names guarded(final String... allowed) {
        return new NetworkServices.Names(
                SecurityClass.GUARDED, List.of(allowed), List.of(), List.of());
    }

    private List<String> command(final NetworkServices.Names names) {
        return NetworkServices.command(state(), names, FIRST);
    }

    private Path state() {
        return dir.resolve(CONTAINER);
    }

    private void container() {
        final RecordingRuntime.Task made = new RecordingRuntime.Task(CONTAINER, "a1b2c3d4e5f6");
        made.recorded = true;
        runtime.state().tasks.put(CONTAINER, made);
    }

    private RecordingRuntime.Task task() {
        return runtime.state().tasks.get(CONTAINER);
    }

    /** A tenth of the time a forwarder has, which a test that waits it out spends. */
    private static LimitFactors quick() {
        return new LimitFactors(
                BigDecimal.ONE, new BigDecimal("0.1"), BigDecimal.ONE, BigDecimal.ONE);
    }

    private NetworkServices services(final String program) {
        return services(program, LimitFactors.DEFAULT);
    }

    /** The services whose program is a script; {@code record} writes its pid as a helper does. */
    private NetworkServices services(final String program, final LimitFactors limits) {
        return services(program, limits, runtime::commands);
    }

    private NetworkServices services(
            final String program,
            final LimitFactors limits,
            final java.util.function.Supplier<TaskCommands> commands) {
        return new NetworkServices(
                new NetworkServices.Parts(
                        container -> dir.resolve(container),
                        taken -> choices.removeFirst(),
                        builder -> begin(builder, program),
                        (name, command, environment, phase) ->
                                recorded.add(
                                        new TaskHelpers.Helper(name, command, Map.of(), phase)),
                        commands,
                        () -> limits));
    }

    private Process begin(final ProcessBuilder asked, final String program) throws IOException {
        final List<String> words = asked.command();
        final int at = words.indexOf("--pid-file");
        final Path pid = Path.of(words.get(at + 1));
        final boolean records = program.contains("record;");
        final List<String> command = new ArrayList<>(List.of("/bin/sh", "-c"));
        command.add(program.replace("record;", ""));
        command.add("program");
        command.addAll(words.subList(at + 2, words.size()));
        final Process process = asked.command(command).start();
        begun.add(process);
        if (records) {
            try {
                // One that is about to end records nothing, as the program that could not bind.
                if (!process.waitFor(300, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    Files.createDirectories(pid.getParent());
                    HelperPid.record(pid, process.toHandle());
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IOException(ex);
            }
        }
        return process;
    }
}
