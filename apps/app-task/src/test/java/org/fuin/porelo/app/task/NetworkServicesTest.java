package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.StandardSocketOptions;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A task's resolver and proxy and the forwarder to them, with a shell script in the program's
 * place: what it is started with, that nothing is left where it does not come up, and that the
 * forwarder is shown to listen before the start goes on.
 */
class NetworkServicesTest {

    private static final String CONTAINER = "porelo-uc-1";

    private static final NetworkServices.Ports FIRST = new NetworkServices.Ports(41, 45, 42, 43);

    private static final NetworkServices.Ports SECOND = new NetworkServices.Ports(51, 55, 52, 53);

    private static final InetAddress LOOPBACK = InetAddress.ofLiteral("127.0.0.1");

    @TempDir Path dir;

    private final List<TaskHelpers.Helper> recorded = new ArrayList<>();

    private final List<Process> begun = new ArrayList<>();

    /** The command line of each program started, in order. */
    private final List<List<String>> asked = new ArrayList<>();

    private final List<NetworkServices.Ports> choices = new ArrayList<>(List.of(FIRST, SECOND));

    private final RecordingRuntime runtime = new RecordingRuntime();

    /** What each choice was told never to choose, in order. */
    private final List<Set<Integer>> leftOutAsked = new ArrayList<>();

    private Set<Integer> othersPorts = Set.of();

    private final NetworkServices.OtherTasks others =
            new NetworkServices.OtherTasks() {
                @Override
                public Path lock() {
                    return dir.resolve("task-ports.lock");
                }

                @Override
                public Set<Integer> recorded(final String container) {
                    return othersPorts;
                }
            };

    @AfterEach
    void endWhatWasStarted() {
        begun.forEach(Process::destroyForcibly);
    }

    @Test
    void theProgramIsUpAndRecordedToStartBeforeTheContainerWithThePortsItHolds() {
        final NetworkServices.Ports ports =
                services("record; exec sleep 60").start(CONTAINER, guarded("example.com"), 0);

        assertThat(ports).isEqualTo(FIRST);
        assertThat(begun).hasSize(2).allMatch(Process::isAlive);
        assertThat(recorded)
                .extracting(TaskHelpers.Helper::name, TaskHelpers.Helper::phase)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("ports", TaskHelpers.BEFORE),
                        org.assertj.core.groups.Tuple.tuple("egress", TaskHelpers.BEFORE));
        assertThat(NetworkServices.recorded(recorded)).contains(FIRST);
        assertThat(NetworkServices.names(recorded)).containsExactly("example.com");
    }

    @Test
    void aProgramThatDoesNotComeUpRefusesTheStartAndIsEnded() {
        // Harm: a task runs without its resolver, or its failed start leaves a program behind.
        assertThatThrownBy(
                        () ->
                                services(
                                                "case \"$*\" in *--resolver-port*) echo no >&2;"
                                                        + " exit 2 ;; esac; record; exec sleep 60")
                                        .start(CONTAINER, guarded("example.com"), 0))
                .isInstanceOf(NetworkServices.Down.class)
                .hasMessageContaining("did not come up")
                .hasMessageEndingWith("; the last line of its log: no");

        assertThat(begun).as("what holds the ports, and the program once").hasSize(2);
        assertThat(begun).noneMatch(Process::isAlive);
        assertThat(recorded)
                .as("a resume starts nothing that never ran")
                .noneMatch(helper -> "egress".equals(helper.name()));
        assertThat(state().resolve("egress.pid")).doesNotExist();
    }

    @Test
    void theGatesPortIsHeldWithTheProgramsBeforeAnythingServes() {
        // Harm: another account's program takes the gate's port and is given the task's token.
        services("record; exec sleep 60").start(CONTAINER, guarded("example.com"), 44);

        assertThat(NetworkServices.keeper(recorded))
                .hasValueSatisfying(
                        keeper -> assertThat(keeper.ports()).containsExactly(41, 45, 42, 43, 44));
        assertThat(asked).hasSize(2);
        assertThat(asked.getFirst()).contains("hold");
        assertThat(asked.getLast()).contains("serve");
    }

    @Test
    void portsThatCannotBeHeldRefuseTheStartBeforeAnythingServes() {
        assertThatThrownBy(
                        () ->
                                services("echo no >&2; exit 2")
                                        .start(CONTAINER, guarded("example.com"), 44))
                .isInstanceOf(NetworkServices.Down.class)
                .hasMessageContaining("could not be held")
                .hasMessageEndingWith("; the last line of its log: no");

        assertThat(asked).singleElement().asList().contains("hold");
        assertThat(recorded).isEmpty();
    }

    @Test
    void aPortAnotherProgramTookBetweenChoiceAndUseIsLeftForAnother() {
        final NetworkServices.Ports ports =
                services("case \"$*\" in *--tcp' '41,*) exit 73 ;; esac; record; exec sleep 60")
                        .start(CONTAINER, guarded("example.com"), 0);

        assertThat(ports).isEqualTo(SECOND);
        assertThat(begun).hasSize(3);
        assertThat(NetworkServices.keeper(recorded))
                .hasValueSatisfying(
                        keeper -> assertThat(keeper.ports()).containsExactly(51, 55, 52, 53));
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
                        org.assertj.core.groups.Tuple.tuple(41, Destination.Protocol.TCP),
                        org.assertj.core.groups.Tuple.tuple(45, Destination.Protocol.TCP));
        assertThat(NetworkServices.forwarder(FIRST, false, LimitFactors.DEFAULT))
                .contains("UDP4-RECVFROM:53", "TCP4-LISTEN:53")
                .doesNotContain("LISTEN:80", "LISTEN:443");
    }

    /** A port held as a task's holder does, which shares it: freed, any program could take it. */
    private static ServerSocket shared() throws IOException {
        final ServerSocket socket = new ServerSocket();
        try {
            socket.setOption(StandardSocketOptions.SO_REUSEPORT, true);
            socket.bind(new InetSocketAddress(LOOPBACK, 0));
            return socket;
        } catch (final IOException ex) {
            socket.close();
            throw ex;
        }
    }

    @Test
    void anOfflineTaskComesBackWhateverHoldsThePortsItNeverHad() throws IOException {
        // Harm: a task without a proxy is refused its return over a port nothing of it uses.
        try (ServerSocket resolver = shared();
                ServerSocket lookups = shared();
                ServerSocket other = new ServerSocket(0, 1, LOOPBACK)) {
            final int free = resolver.getLocalPort();
            final int lookup = lookups.getLocalPort();
            choices.addFirst(
                    new NetworkServices.Ports(
                            free, lookup, other.getLocalPort(), other.getLocalPort()));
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
                            });
            assertThat(NetworkServices.taken(recorded, Map.of())).isNull();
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
    void everyCallOfTheForwardersStartHasALimitOfItsOwn() {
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
                                                                .isEqualTo(
                                                                        Duration.ofSeconds(20))));
    }

    @Test
    void aMachineWhereEveryCallIsSlowStillStartsTheForwarder() {
        // Harm: on a slow machine the calls before the last use up its time, and a forwarder that
        // listens fails the start.
        container();
        final TaskCommands recording = runtime.commands();
        final TaskCommands slow =
                (TaskCommands)
                        java.lang.reflect.Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {TaskCommands.class},
                                (proxy, method, arguments) -> {
                                    Thread.sleep(600);
                                    return method.invoke(recording, arguments);
                                });

        // The forwarder has one second to listen, and three calls take 1.8 seconds.
        services(
                        "",
                        new LimitFactors(
                                BigDecimal.ONE,
                                new BigDecimal("0.1"),
                                BigDecimal.ONE,
                                BigDecimal.ONE),
                        () -> slow)
                .forward(CONTAINER, FIRST, SecurityClass.GUARDED);

        assertThat(task().runs)
                .as("the look for the program, the start and one look at the sockets")
                .hasSize(3);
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
                                            "TCP4-LISTEN:53,bind=127.0.0.2,backlog=256,fork"
                                                    + " TCP4:169.254.1.2:41",
                                            // Harm: over UDP, or cut after a second, a lookup is
                                            // lost and its tool waits five seconds for it.
                                            "-t 10 UDP4-RECVFROM:53,bind=127.0.0.2,fork"
                                                    + " TCP4:169.254.1.2:45 &");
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
    void theContainerServersPortIsForwardedAndShownOnlyWhereOneIsHeld() {
        // Harm: a build's calls go nowhere, or a task without containers gets an address for them.
        final NetworkServices.Ports held = new NetworkServices.Ports(41, 45, 42, 43, 0, 0, 0, 50);

        assertThat(NetworkServices.forwarder(held, true, LimitFactors.DEFAULT))
                .contains(
                        ContainerWay.listener(
                                        2375, ContainerWay.CALLS, 2375, 50, LimitFactors.DEFAULT)
                                + " &");
        assertThat(NetworkServices.forwarder(FIRST, true, LimitFactors.DEFAULT))
                .doesNotContain("2375");
        assertThat(NetworkServices.missing(ForwarderSockets.LISTENING, true, true))
                .containsExactly("container server 2375");
        assertThat(
                        NetworkServices.missing(
                                ForwarderSockets.LISTENING.replace(
                                        "0200007F:01BB", "0100007F:0947"),
                                false,
                                true))
                .isEmpty();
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

        assertThat(NetworkServices.missing(agents, true, false)).containsExactly("tcp 80");
        assertThat(NetworkServices.missing(ForwarderSockets.LISTENING, true, false)).isEmpty();
    }

    @Test
    void onlyAProgramThatListensOnThisHostsLoopbackIsFoundAtAPort() {
        // Harm: the start goes on before its broker listens, or logs its own question as a refusal.
        final String heading = "  sl  local_address rem_address   st tx_queue rx_queue tr\n";
        final String listens = "   0: 0100007F:A02D 00000000:0000 0A 00000000:00000000 00:00000000";
        final String connected = listens.replace(" 0A ", " 01 ");
        final String elsewhere = listens.replace("0100007F", "0200007F");
        final String mapped = listens.replace("0100007F", "0000000000000000FFFF00000100007F");

        assertThat(NetworkServices.listensOnHost(heading + listens, 41005)).isTrue();
        assertThat(NetworkServices.listensOnHost(heading + mapped, 41005)).isTrue();
        assertThat(NetworkServices.listensOnHost(heading + listens, 41006)).isFalse();
        assertThat(NetworkServices.listensOnHost(heading + connected, 41005)).isFalse();
        assertThat(NetworkServices.listensOnHost(heading + elsewhere, 41005)).isFalse();
        assertThat(NetworkServices.listensOnHost("", 41005)).isFalse();
    }

    @Test
    void aRecordedPortAnotherProgramHoldsIsNamed() throws IOException {
        // Harm: a task comes back with its firewall open to another program's port.
        try (ServerSocket one = shared();
                ServerSocket two = shared();
                ServerSocket other = new ServerSocket(0, 1, LOOPBACK)) {
            final int free = one.getLocalPort();
            final int second = two.getLocalPort();
            final int port = other.getLocalPort();
            assertThat(taken(new NetworkServices.Ports(port, free, 0, 0), Map.of()))
                    .contains("port " + port, "resolver", "another program");
            assertThat(taken(new NetworkServices.Ports(free, port, 0, 0), Map.of()))
                    .contains("port " + port, "lookup listener", "another program");
            assertThat(
                            taken(
                                    new NetworkServices.Ports(free, second, 0, 0, port, 0, 0, 0),
                                    Map.of()))
                    .contains("port " + port, "git gate", "another program");
            assertThat(
                            taken(
                                    new NetworkServices.Ports(free, second, 0, 0, 0, port, 0, 0),
                                    Map.of()))
                    .contains("port " + port, "credential broker", "another program");
            assertThat(
                            taken(
                                    new NetworkServices.Ports(free, second, 0, 0, 0, 0, port, 0),
                                    Map.of()))
                    .contains("port " + port, "package repository broker", "another program");
            assertThat(
                            taken(
                                    new NetworkServices.Ports(free, second, 0, 0, 0, 0, 0, port),
                                    Map.of()))
                    .contains("port " + port, "container server", "another program");
        }
    }

    @Test
    void aRecordedPortOfAnotherRunningTaskIsNamedThoughTheAccountMayShareIt() throws IOException {
        // Harm: two tasks of one account share a port, and one's token goes to the other's broker.
        try (ServerSocket one = shared();
                ServerSocket two = shared();
                ServerSocket broker = shared()) {
            final NetworkServices.Ports ports =
                    new NetworkServices.Ports(
                            one.getLocalPort(),
                            two.getLocalPort(),
                            0,
                            0,
                            0,
                            broker.getLocalPort(),
                            0,
                            0);

            assertThat(taken(ports, Map.of())).as("shared within the account").isNull();
            assertThat(taken(ports, Map.of(broker.getLocalPort(), "porelo-uc-other")))
                    .contains(
                            "port " + broker.getLocalPort(),
                            "credential broker",
                            "the running task porelo-uc-other");
        }
    }

    @Test
    void allPortsOfATaskAreChosenAndHeldAtOnceWithoutThoseOfOtherTasks() {
        othersPorts = Set.of(60, 61);

        final NetworkServices.Ports ports =
                services("record; exec sleep 60")
                        .hold(
                                CONTAINER,
                                SecurityClass.GUARDED,
                                new NetworkServices.Wanted(true, true, true, true));

        assertThat(ports).isEqualTo(new NetworkServices.Ports(41, 45, 42, 43, 47, 48, 49, 50));
        assertThat(leftOutAsked).containsExactly(Set.of(60, 61));
        assertThat(asked)
                .as("held before anything serves")
                .singleElement()
                .asList()
                .contains("hold");
        assertThat(NetworkServices.keeper(recorded))
                .hasValueSatisfying(
                        keeper ->
                                assertThat(keeper.ports())
                                        .containsExactly(41, 45, 42, 43, 47, 48, 49, 50));
    }

    // Harm: a stopped task's port goes to any program's outgoing connection, and the task cannot
    // come back.
    @Test
    void noChosenPortIsOneTheKernelHandsOutByItself() throws IOException {
        final String[] range;
        // A stream: the kernel answers only the first read, which Files.readString makes one byte.
        try (var said = Files.newInputStream(Path.of("/proc/sys/net/ipv4/ip_local_port_range"))) {
            range = new String(said.readAllBytes()).strip().split("\\s+");
        }

        assertThat(NetworkServices.free(8, Set.of()))
                .as("ports outside %s to %s", range[0], range[1])
                .hasSize(8)
                .doesNotHaveDuplicates()
                .noneMatch(
                        port ->
                                port >= Integer.parseInt(range[0])
                                        && port <= Integer.parseInt(range[1]));
    }

    @Test
    void aChoiceIsNeitherAnotherTasksPortNorOneTakenNorOneOfTheKernels() throws IOException {
        // Left outside the kernel's: 65532 to 65535, of which one is another task's and one taken.
        final KernelPorts kernel = new KernelPorts(1024, 65_531);

        assertThat(NetworkServices.free(2, Set.of(65_532), kernel, 1000, port -> port != 65_534))
                .containsExactlyInAnyOrder(65_533, 65_535);
    }

    // Harm: a start takes a port of the kernel's without a word, and the task is lost later.
    @Test
    void aChoiceWithoutEnoughPortsOutsideTheKernelsSaysSo() {
        assertThatThrownBy(
                        () ->
                                NetworkServices.free(
                                        2,
                                        Set.of(65_534),
                                        new KernelPorts(1024, 65_533),
                                        1000,
                                        port -> true))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("outside 1024 to 65533")
                .hasMessageContaining("net.ipv4.ip_local_port_range")
                .hasMessageContaining("1 are left");
    }

    @Test
    void aPortAProgramListensOnIsNotFree() throws IOException {
        try (ServerSocket listening = new ServerSocket(0, 1, LOOPBACK)) {
            assertThat(NetworkServices.isFree(listening.getLocalPort())).isFalse();
        }
    }

    @Test
    void aBrokerRecordedWithoutAPortIsOfAnEarlierForm() {
        assertThat(
                        NetworkServices.withoutBrokerPort(
                                List.of(
                                        new TaskHelpers.Helper(
                                                "vault",
                                                List.of(
                                                        "porelo",
                                                        "vault",
                                                        "serve",
                                                        "--socket",
                                                        "s"),
                                                Map.of(),
                                                TaskHelpers.BEFORE))))
                .isTrue();
        assertThat(
                        NetworkServices.withoutBrokerPort(
                                List.of(serving("vault", 46, TaskHelpers.BEFORE))))
                .isFalse();
        assertThat(NetworkServices.withoutBrokerPort(List.of())).as("nothing brokered").isFalse();
        assertThat(
                        NetworkServices.withoutBrokerPort(
                                List.of(serving("repository", 47, TaskHelpers.BEFORE))))
                .isFalse();
        assertThat(
                        NetworkServices.withoutBrokerPort(
                                List.of(
                                        new TaskHelpers.Helper(
                                                "repository",
                                                List.of(
                                                        "porelo",
                                                        "vault",
                                                        "repositories",
                                                        "--socket",
                                                        "s"),
                                                Map.of(),
                                                TaskHelpers.BEFORE))))
                .as("a repository broker at a socket")
                .isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"relay", "repository-relay"})
    void aTaskRecordedWithARelayIntoItIsOfAnEarlierForm(final String relay) {
        // Harm: it comes back, and nothing reaches its broker any more.
        assertThat(
                        NetworkServices.withoutBrokerPort(
                                List.of(
                                        serving("vault", 46, TaskHelpers.BEFORE),
                                        new TaskHelpers.Helper(
                                                relay,
                                                List.of("porelo", "vault", "relay"),
                                                Map.of(),
                                                TaskHelpers.AFTER))))
                .isTrue();
    }

    /** What is said of the ports a task was recorded with. */
    private String taken(final NetworkServices.Ports ports, final Map<Integer, String> running) {
        return NetworkServices.taken(recordedWith(ports), running);
    }

    /** The helpers a task with these ports is recorded with. */
    private List<TaskHelpers.Helper> recordedWith(final NetworkServices.Ports ports) {
        final NetworkServices.Names names =
                new NetworkServices.Names(SecurityClass.OFFLINE, List.of(), List.of(), List.of());
        final List<TaskHelpers.Helper> helpers =
                new ArrayList<>(
                        List.of(
                                new TaskHelpers.Helper(
                                        "ports",
                                        NetworkServices.holding(state(), ports),
                                        Map.of(),
                                        TaskHelpers.BEFORE),
                                new TaskHelpers.Helper(
                                        "egress",
                                        NetworkServices.command(state(), names, ports),
                                        Map.of(),
                                        TaskHelpers.BEFORE)));
        if (ports.gate() > 0) {
            helpers.add(serving("gate", ports.gate(), TaskHelpers.AFTER));
        }
        if (ports.broker() > 0) {
            helpers.add(serving("vault", ports.broker(), TaskHelpers.BEFORE));
        }
        if (ports.repositories() > 0) {
            helpers.add(serving("repository", ports.repositories(), TaskHelpers.BEFORE));
        }
        if (ports.containers() > 0) {
            helpers.add(serving("containers", ports.containers(), TaskHelpers.AFTER));
        }
        return helpers;
    }

    private static TaskHelpers.Helper serving(
            final String name, final int port, final String phase) {
        return new TaskHelpers.Helper(
                name,
                List.of("porelo", name, "serve", "--port", String.valueOf(port)),
                Map.of(),
                phase);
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
                        others,
                        this::chosen,
                        builder -> begin(builder, program),
                        (name, command, environment, phase) ->
                                recorded.add(
                                        new TaskHelpers.Helper(name, command, Map.of(), phase)),
                        commands,
                        () -> limits,
                        List::of));
    }

    /** The next choice's ports, as many as are asked for. */
    private List<Integer> chosen(final int count, final Set<Integer> leftOut) {
        leftOutAsked.add(leftOut);
        final NetworkServices.Ports next = choices.removeFirst();
        final List<Integer> all = new ArrayList<>(List.of(next.resolver(), next.lookup()));
        if (count > 3) {
            all.addAll(List.of(next.http(), next.https()));
        }
        // The gate's and the broker's follow the program's own.
        for (int more = 1; all.size() < count; more++) {
            all.add(next.resolver() + 5 + more);
        }
        return all.subList(0, count);
    }

    private Process begin(final ProcessBuilder builder, final String program) throws IOException {
        final List<String> words = List.copyOf(builder.command());
        asked.add(words);
        final int at = words.indexOf("--pid-file");
        final Path pid = Path.of(words.get(at + 1));
        final boolean records = program.contains("record;");
        final List<String> command = new ArrayList<>(List.of("/bin/sh", "-c"));
        command.add(program.replace("record;", ""));
        command.add("program");
        command.addAll(words.subList(at + 2, words.size()));
        final Process process = builder.command(command).start();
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
