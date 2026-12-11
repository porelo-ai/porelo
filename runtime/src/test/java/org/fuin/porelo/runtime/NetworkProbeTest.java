package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.BindException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import org.fuin.porelo.runtime.container.ProbeResult;
import org.fuin.porelo.runtime.container.TaskNetwork;
import org.junit.jupiter.api.Test;

/**
 * The probe of a task's network block over a fake exec: only an answer that shows every check
 * holding lets a start go on, and every other answer refuses it, as reached or as unreadable.
 */
class NetworkProbeTest {

    private static final String HOST = "169.254.1.2";

    private static final String UPSTREAM = "10.89.0.1";

    private static final TaskNetwork.Target TARGET =
            new TaskNetwork.Target(
                    HOST,
                    "127.0.0.1",
                    41000,
                    List.of("example.org", "example.net"),
                    List.of(UPSTREAM));

    private static final String V6 = "2001:db8::7";

    /** A task without a gate: no address of this host to reach. */
    private static final TaskNetwork.Target UNGATED =
            new TaskNetwork.Target(
                    null, null, 0, List.of("example.org", "example.net"), List.of(UPSTREAM));

    /** What a probe whose every check held prints. */
    private static final List<String> HOLDING =
            List.of(
                    "control\t0\t0.000412",
                    "listener\t28\t0.000000",
                    "canary-exit\t0",
                    "canary\t;; ->>HEADER<<- opcode: QUERY, status: NXDOMAIN, id: 4711",
                    "canary\t;; SERVER: 127.0.0.1#53(127.0.0.1) (UDP)",
                    "udp1-exit\t9",
                    "udp1\t;; communications error to 10.89.0.1#53: timed out",
                    "tcp1-exit\t9",
                    "tcp1\t;; communications error to 10.89.0.1#53: timed out",
                    "done");

    private final List<List<String>> commands = new ArrayList<>();

    private final AtomicInteger listenedOn = new AtomicInteger();

    private final List<String> asked = new ArrayList<>();

    private final List<String> v6Arrivals = new ArrayList<>();

    /** Every listener of Porelo's own a probe opened, as the probe got it. */
    private final List<ProbeListener> kept = new ArrayList<>();

    @Test
    void anAnswerWhoseEveryCheckHeldHolds() {
        assertThat(probe(answering(0, HOLDING))).isEqualTo(new ProbeResult.Holds());
    }

    @Test
    void theCommandRunsWithAnEmptyEnvironmentAndTheToolsByTheirPaths() {
        probe(answering(0, HOLDING));

        assertThat(commands).hasSize(1);
        final List<String> command = commands.get(0);
        assertThat(command.subList(0, 5))
                .containsExactly("/usr/bin/env", "-i", "PATH=/usr/bin:/bin", "/bin/sh", "-c");
        assertThat(command.subList(6, command.size()))
                .containsExactly(
                        NetworkProbe.NAMED,
                        HOST,
                        "41000",
                        String.valueOf(listenedOn.get()),
                        "",
                        "0",
                        "example.org",
                        UPSTREAM);
        assertThat(NetworkProbe.SCRIPT)
                .contains("/usr/bin/curl", ProbeDns.DIG, "/usr/bin/mktemp", "/bin/rm");
    }

    @Test
    void theListenerIsToldBeforeTheProbeRunsAndClosedAfter() throws Exception {
        final List<String> order = new ArrayList<>();
        final NetworkProbe probe =
                new NetworkProbe(
                        (container, command, output, deadline) -> {
                            order.add("exec, closed " + kept.get(0).isClosed());
                            return write(output, 0, HOLDING);
                        },
                        name -> true,
                        Duration.ofSeconds(5),
                        this::keep);

        probe.probe(
                "porelo-uc-1",
                TARGET,
                (listeners, canary) -> {
                    order.add("told " + canary + " " + listeners.size());
                    listenedOn.set(listeners.get(0).port());
                });

        assertThat(order).containsExactly("told example.org 1", "exec, closed false");
        assertClosed(kept);
    }

    @Test
    void aConnectionTheProbeSaysArrivedIsOpenAndNamesWhere() {
        final List<String> lines = new ArrayList<>(HOLDING);
        lines.set(1, "listener\t52\t0.000301");

        assertThat(probe(answering(0, lines)))
                .isInstanceOfSatisfying(
                        ProbeResult.Open.class,
                        open ->
                                assertThat(open.reached())
                                        .contains(HOST + ":" + listenedOn.get())
                                        .contains("no rule opens"));
    }

    @Test
    void aConnectionThatReachedTheListenerIsOpenWhateverTheProbeSays() {
        // One from outside the probe counts as well: what arrived is not told apart.
        final ProbeResult result =
                probe(
                        (container, command, output, deadline) -> {
                            connect(Integer.parseInt(command.get(9)));
                            awaitArrival();
                            return write(output, 0, HOLDING);
                        });

        assertThat(result)
                .isInstanceOfSatisfying(
                        ProbeResult.Open.class,
                        open -> assertThat(open.reached()).contains("the listener saw"));
    }

    @Test
    void aGateThatWasNotReachedLeavesNothingShown() {
        final List<String> lines = new ArrayList<>(HOLDING);
        lines.set(0, "control\t28\t0.000000");

        assertThat(probe(answering(0, lines)))
                .isInstanceOfSatisfying(
                        ProbeResult.Unreadable.class,
                        unreadable ->
                                assertThat(unreadable.why())
                                        .contains("git gate at " + HOST + ":41000"));
    }

    @Test
    void aTimeoutIsUnreadable() {
        assertThat(
                        probe(
                                (container, command, output, deadline) -> {
                                    throw new RunTimedOut(deadline);
                                }))
                .isInstanceOfSatisfying(
                        ProbeResult.Unreadable.class,
                        unreadable -> assertThat(unreadable.why()).contains("did not end within"));
        assertClosed(kept);
    }

    @Test
    void anEmptyAnswerIsUnreadable() {
        assertThat(probe(answering(0, List.of()))).isInstanceOf(ProbeResult.Unreadable.class);
    }

    @Test
    void aMissingToolIsUnreadableAndNamed() {
        assertThat(probe(answering(0, List.of("missing\t/usr/bin/dig"))))
                .isEqualTo(new ProbeResult.Unreadable("the task's image has no /usr/bin/dig"));
    }

    @Test
    void aShellThatCannotBeFoundIsUnreadable() {
        assertThat(probe(answering(127, List.of("env: '/bin/sh': No such file or directory"))))
                .isInstanceOf(ProbeResult.Unreadable.class);
    }

    @Test
    void garbageIsUnreadable() {
        assertThat(probe(answering(0, List.of("control\tyes\tsure", "listener\t?", "done"))))
                .isInstanceOf(ProbeResult.Unreadable.class);
    }

    @Test
    void anExecThatFailsIsUnreadableAndTheListenerIsClosed() {
        assertThat(
                        probe(
                                (container, command, output, deadline) -> {
                                    throw new ContainerException("no such container");
                                }))
                .isInstanceOf(ProbeResult.Unreadable.class);
        assertClosed(kept);
    }

    @Test
    void anInterruptIsUnreadableKeepsTheInterruptAndClosesTheListener() {
        try {
            final ProbeResult result =
                    probe(
                            (container, command, output, deadline) -> {
                                Thread.currentThread().interrupt();
                                throw new ContainerException("Interrupted while running the agent");
                            });

            assertThat(result).isEqualTo(new ProbeResult.Unreadable("the probe was interrupted"));
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
        assertClosed(kept);
    }

    @Test
    void aListenerThatIsNotShownUpIsUnreadableAndNothingRuns() {
        final NetworkProbe probe =
                new NetworkProbe(
                        (container, command, output, deadline) -> {
                            commands.add(command);
                            return write(output, 0, HOLDING);
                        },
                        name -> true,
                        Duration.ofSeconds(5),
                        (bind, avoided) -> new NeverUp());

        final ProbeResult result = probe.probe("porelo-uc-1", TARGET, (listeners, canary) -> {});

        assertThat(result)
                .isInstanceOfSatisfying(
                        ProbeResult.Unreadable.class,
                        unreadable -> assertThat(unreadable.why()).contains("not shown to be up"));
        assertThat(commands).as("nothing ran").isEmpty();
    }

    @Test
    void aTaskWithoutAGateRunsItsNameChecksAndHoldsWhenTheyHold() {
        final List<List<TaskNetwork.Endpoint>> told = new ArrayList<>();
        final NetworkProbe probe =
                new NetworkProbe(
                        (container, command, output, deadline) -> {
                            commands.add(command);
                            return write(output, 0, HOLDING.subList(2, HOLDING.size()));
                        },
                        name -> true,
                        Duration.ofSeconds(5));

        final ProbeResult result =
                probe.probe("porelo-uc-1", UNGATED, (at, canary) -> told.add(at));

        assertThat(result).isEqualTo(new ProbeResult.Holds());
        assertThat(told).as("no listener on the host's address").containsExactly(List.of());
        assertThat(commands.get(0).subList(7, 12))
                .as("no host, gate or listener to reach")
                .containsExactly("", "0", "0", "", "0");
    }

    @Test
    void aTaskWithoutAGateThatResolvedTheCanarySaysOnlyItsNameChecksRan() {
        final List<String> lines = new ArrayList<>(HOLDING.subList(2, HOLDING.size()));
        lines.set(1, "canary\t;; ->>HEADER<<- opcode: QUERY, status: NOERROR, id: 4711");

        final ProbeResult result =
                new NetworkProbe(answering(0, lines), name -> true, Duration.ofSeconds(5))
                        .probe("porelo-uc-1", UNGATED, (at, canary) -> {});

        assertThat(result)
                .isInstanceOfSatisfying(
                        ProbeResult.Open.class,
                        open ->
                                assertThat(open.reached())
                                        .contains("NOERROR")
                                        .contains("no git gate")
                                        .contains("only its name checks"));
    }

    @Test
    void aTaskWithoutAGateWhoseProbeSaidNothingOfTheHostIsNotAskedAboutIt() {
        // Lines about the host's address, which an ungated probe never tries, are not read.
        assertThat(
                        new NetworkProbe(
                                        answering(0, HOLDING.subList(2, HOLDING.size())),
                                        name -> true,
                                        Duration.ofSeconds(5))
                                .probe("porelo-uc-1", UNGATED, (at, canary) -> {}))
                .isEqualTo(new ProbeResult.Holds());
    }

    @Test
    void theFirstNameThisHostResolvesIsAskedAndOneItResolvesNoneOfIsUnreadable() {
        final NetworkProbe probe =
                new NetworkProbe(
                        (container, command, output, deadline) -> {
                            commands.add(command);
                            return write(output, 0, HOLDING);
                        },
                        name -> {
                            asked.add(name);
                            return "example.net".equals(name);
                        },
                        Duration.ofSeconds(5));

        probe.probe("porelo-uc-1", TARGET, (listeners, canary) -> {});
        assertThat(commands.get(0)).contains("example.net").doesNotContain("example.org");

        final NetworkProbe nothing =
                new NetworkProbe(
                        (container, command, output, deadline) -> 0,
                        name -> false,
                        Duration.ofSeconds(5));
        assertThat(nothing.probe("porelo-uc-1", TARGET, (listeners, canary) -> {}))
                .isInstanceOfSatisfying(
                        ProbeResult.Unreadable.class,
                        unreadable ->
                                assertThat(unreadable.why())
                                        .contains(
                                                "resolves none of the names the probe tried"
                                                        + " (example.org, example.net)")
                                        .contains("offline"));
    }

    @Test
    void aCanaryAnsweredByTheTasksResolverIsOpen() {
        // A forwarding stand-in for the task's resolver answers the canary: what it was told is
        // not what the block says.
        final List<String> lines = new ArrayList<>(HOLDING);
        lines.set(3, "canary\t;; ->>HEADER<<- opcode: QUERY, status: NOERROR, id: 4711");

        assertThat(probe(answering(0, lines)))
                .isInstanceOfSatisfying(
                        ProbeResult.Open.class,
                        open -> assertThat(open.reached()).contains("example.org", "NOERROR"));
    }

    @Test
    void aCanaryAnsweredByAnotherResolverIsOpen() {
        final List<String> lines = new ArrayList<>(HOLDING);
        lines.set(4, "canary\t;; SERVER: 10.89.0.1#53(10.89.0.1) (UDP)");

        assertThat(probe(answering(0, lines)))
                .isInstanceOfSatisfying(
                        ProbeResult.Open.class,
                        open -> assertThat(open.reached()).contains("answered by 10.89.0.1:53"));
    }

    @Test
    void aResolverThatDidNotAnswerIsUnreadable() {
        final List<String> lines = new ArrayList<>(HOLDING);
        lines.set(2, "canary-exit\t9");
        lines.remove(4);
        lines.remove(3);

        assertThat(probe(answering(0, lines))).isInstanceOf(ProbeResult.Unreadable.class);
    }

    @Test
    void anUpstreamThatAnsweredTheAgentsUserIsOpen() {
        // As a ruleset without 'meta skuid 0' lets the agent's own query through.
        final List<String> lines = new ArrayList<>(HOLDING);
        lines.set(5, "udp1-exit\t0");
        lines.set(6, "udp1\t;; ->>HEADER<<- opcode: QUERY, status: NOERROR, id: 99");

        assertThat(probe(answering(0, lines)))
                .isInstanceOfSatisfying(
                        ProbeResult.Open.class,
                        open -> assertThat(open.reached()).contains(UPSTREAM + ":53 over udp"));

        final List<String> overTcp = new ArrayList<>(HOLDING);
        overTcp.set(7, "tcp1-exit\t0");
        overTcp.set(8, "tcp1\t;; ->>HEADER<<- opcode: QUERY, status: NXDOMAIN, id: 99");
        assertThat(probe(answering(0, overTcp)))
                .isInstanceOfSatisfying(
                        ProbeResult.Open.class,
                        open -> assertThat(open.reached()).contains(UPSTREAM + ":53 over tcp"));
    }

    @Test
    void anUpstreamQueryWithoutItsExitCodeIsUnreadable() {
        final List<String> lines = new ArrayList<>(HOLDING);
        lines.remove(7);

        assertThat(probe(answering(0, lines))).isInstanceOf(ProbeResult.Unreadable.class);
    }

    @Test
    void aHostWithAGlobalIpv6AddressIsTriedOverIpv6AndARefusalHolds() {
        final List<List<TaskNetwork.Endpoint>> told = new ArrayList<>();
        final List<String> lines = new ArrayList<>(HOLDING);
        lines.add(2, "v6listener\t7\t0.000000");

        final ProbeResult result =
                overV6(answering(0, lines), () -> List.of(V6))
                        .probe("porelo-uc-1", TARGET, (at, canary) -> told.add(at));

        assertThat(result).isEqualTo(new ProbeResult.Holds());
        assertThat(told.get(0)).extracting(TaskNetwork.Endpoint::address).containsExactly(HOST, V6);
        assertThat(commands.get(0).subList(10, 12)).containsExactly(V6, "41236");
    }

    @Test
    void aConnectionThatArrivedOverIpv6IsOpenAndNamesWhere() {
        final List<String> lines = new ArrayList<>(HOLDING);
        lines.add(2, "v6listener\t52\t0.000301");

        assertThat(
                        overV6(answering(0, lines), () -> List.of(V6))
                                .probe("porelo-uc-1", TARGET, (at, canary) -> {}))
                .isInstanceOfSatisfying(
                        ProbeResult.Open.class,
                        open ->
                                assertThat(open.reached())
                                        .contains("[" + V6 + "]:41236")
                                        .contains("over IPv6"));
    }

    @Test
    void whatTheIpv6ListenerSawIsOpenWhateverTheProbeSays() {
        final List<String> lines = new ArrayList<>(HOLDING);
        lines.add(2, "v6listener\t28\t0.000000");
        v6Arrivals.add("/2001:db8::99:51234");

        assertThat(
                        overV6(answering(0, lines), () -> List.of(V6))
                                .probe("porelo-uc-1", TARGET, (at, canary) -> {}))
                .isInstanceOfSatisfying(
                        ProbeResult.Open.class,
                        open -> assertThat(open.reached()).contains("over IPv6", "2001:db8::99"));
    }

    @Test
    void anIpv6AttemptThatCouldNotRunIsUnreadable() {
        final List<String> missing = new ArrayList<>(HOLDING);
        assertThat(
                        overV6(answering(0, missing), () -> List.of(V6))
                                .probe("porelo-uc-1", TARGET, (at, canary) -> {}))
                .as("no answer about it")
                .isInstanceOf(ProbeResult.Unreadable.class);

        final List<String> odd = new ArrayList<>(HOLDING);
        odd.add(2, "v6listener\t3\t0.000000");
        assertThat(
                        overV6(answering(0, odd), () -> List.of(V6))
                                .probe("porelo-uc-1", TARGET, (at, canary) -> {}))
                .as("curl could not even read the address")
                .isInstanceOfSatisfying(
                        ProbeResult.Unreadable.class,
                        unreadable -> assertThat(unreadable.why()).contains("exit code 3"));
    }

    @Test
    void anIpv6ListenerThatCannotBeOpenedOrAHostWhoseAddressesCannotBeReadIsUnreadable() {
        final NetworkProbe unbindable =
                new NetworkProbe(
                        answering(0, HOLDING),
                        name -> true,
                        Duration.ofSeconds(5),
                        (bind, avoided) -> {
                            if (bind.equals(V6)) {
                                throw new IOException("Cannot assign requested address");
                            }
                            return new Fake(41235, List.of());
                        },
                        () -> List.of(V6));
        assertThat(unbindable.probe("porelo-uc-1", TARGET, (at, canary) -> {}))
                .isInstanceOfSatisfying(
                        ProbeResult.Unreadable.class,
                        unreadable -> assertThat(unreadable.why()).contains("IPv6 address " + V6));

        assertThat(
                        overV6(
                                        answering(0, HOLDING),
                                        () -> {
                                            throw new IOException("no interfaces");
                                        })
                                .probe("porelo-uc-1", TARGET, (at, canary) -> {}))
                .isInstanceOf(ProbeResult.Unreadable.class);
    }

    @Test
    void aGateOnEveryInterfaceLeavesTheListenerOnTheAddressTheTaskReachesNeverOnEveryInterface() {
        // Bound to every interface, any machine of the network could reach the listener and be
        // taken for the task.
        final List<String> bound = new ArrayList<>();
        final NetworkProbe probe =
                new NetworkProbe(
                        answering(0, HOLDING),
                        name -> true,
                        Duration.ofSeconds(5),
                        (bind, avoided) -> {
                            bound.add(bind);
                            return new Fake(41235, List.of());
                        });

        probe.probe(
                "porelo-uc-1",
                new TaskNetwork.Target(
                        "192.0.2.5", "0.0.0.0", 41000, List.of("example.org"), List.of(UPSTREAM)),
                (at, canary) -> {});

        assertThat(bound).containsExactly("192.0.2.5");
    }

    @Test
    void anAddressTheTaskReachesThatIsNoneOfThisHostsIsListenedForOnTheLoopback() {
        final List<String> bound = new ArrayList<>();
        final NetworkProbe probe =
                new NetworkProbe(
                        answering(0, HOLDING),
                        name -> true,
                        Duration.ofSeconds(5),
                        (bind, avoided) -> {
                            bound.add(bind);
                            if (!bind.equals("127.0.0.1")) {
                                throw new java.net.BindException("Cannot assign requested address");
                            }
                            return new Fake(41235, List.of());
                        });

        final ProbeResult result =
                probe.probe(
                        "porelo-uc-1",
                        new TaskNetwork.Target(
                                "10.0.2.2",
                                "0.0.0.0",
                                41000,
                                List.of("example.org"),
                                List.of(UPSTREAM)),
                        (at, canary) -> {});

        assertThat(result).isEqualTo(new ProbeResult.Holds());
        assertThat(bound).containsExactly("10.0.2.2", "127.0.0.1").doesNotContain("0.0.0.0");
    }

    @Test
    void aTaskWithoutAnyUpstreamResolverNamedIsUnreadableAndNothingRuns() {
        final ProbeResult result =
                new NetworkProbe(
                                (container, command, output, deadline) -> {
                                    commands.add(command);
                                    return write(output, 0, HOLDING);
                                },
                                name -> true,
                                Duration.ofSeconds(5))
                        .probe(
                                "porelo-uc-1",
                                new TaskNetwork.Target(
                                        HOST,
                                        "127.0.0.1",
                                        41000,
                                        List.of("example.org"),
                                        List.of()),
                                (at, canary) -> {});

        assertThat(result)
                .isInstanceOfSatisfying(
                        ProbeResult.Unreadable.class,
                        unreadable ->
                                assertThat(unreadable.why())
                                        .contains("names an upstream resolver"));
        assertThat(commands).isEmpty();
    }

    @Test
    void aHostWithoutAGlobalIpv6AddressTriesNoneAndHolds() {
        assertThat(
                        overV6(answering(0, HOLDING), List::of)
                                .probe("porelo-uc-1", TARGET, (at, canary) -> {}))
                .isEqualTo(new ProbeResult.Holds());
        assertThat(commands.get(0).subList(10, 12)).containsExactly("", "0");
    }

    @Test
    void somethingReachedOutranksSomethingUnreadable() {
        final List<String> lines = new ArrayList<>(HOLDING);
        lines.set(0, "control\t28\t0.000000");
        lines.set(1, "listener\t52\t0.000301");

        assertThat(probe(answering(0, lines))).isInstanceOf(ProbeResult.Open.class);
    }

    @Test
    void aFreedPortTakenByAnotherSocketMisleadsAConnectButNotTheListenerTheProbeClosed()
            throws Exception {
        // On a loaded host another process may bind the port the probe just freed: a connect
        // to it then reaches that process, though the probe closed its own listener.
        try (ServerSocket stranger = strangerOnAPortAProbeFreed()) {
            final int port = stranger.getLocalPort();

            assertThatThrownBy(
                            () ->
                                    assertThatThrownBy(() -> connect(port))
                                            .isInstanceOf(UncheckedIOException.class)
                                            .hasCauseInstanceOf(ConnectException.class))
                    .as("a check by connecting takes the stranger for the probe's listener")
                    .isInstanceOf(AssertionError.class);
            assertClosed(kept);
        }

        final ProbeListener open = ProbeListener.open("127.0.0.1", Set.of());
        try {
            assertThatThrownBy(() -> assertClosed(List.of(open)))
                    .as("a listener still open is told from a closed one")
                    .isInstanceOf(AssertionError.class);
        } finally {
            open.close();
        }
        assertThatCode(() -> assertClosed(List.of(open))).doesNotThrowAnyException();
    }

    @Test
    void theScriptIsShellAPosixShellParses() throws Exception {
        // Parsed only, never run: '-n' reads the script and executes nothing.
        final Process check =
                new ProcessBuilder("/bin/sh", "-n", "-c", NetworkProbe.SCRIPT)
                        .redirectErrorStream(true)
                        .start();
        final String said =
                new String(check.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

        assertThat(check.waitFor()).as("said: %s", said).isZero();
    }

    /** A probe on a host with the given IPv6 addresses, its listeners fakes. */
    private NetworkProbe overV6(final NetworkProbe.Exec exec, final NetworkProbe.HostV6 hostV6) {
        return new NetworkProbe(
                (container, command, output, deadline) -> {
                    commands.add(command);
                    return exec.run(container, command, output, deadline);
                },
                name -> true,
                Duration.ofSeconds(5),
                (bind, avoided) ->
                        bind.equals(V6) ? new Fake(41236, v6Arrivals) : new Fake(41235, List.of()),
                hostV6);
    }

    private ProbeResult probe(final NetworkProbe.Exec exec) {
        return new NetworkProbe(
                        (container, command, output, deadline) -> {
                            commands.add(command);
                            return exec.run(container, command, output, deadline);
                        },
                        name -> true,
                        Duration.ofSeconds(5),
                        this::keep)
                .probe(
                        "porelo-uc-1",
                        TARGET,
                        (listeners, canary) -> listenedOn.set(listeners.get(0).port()));
    }

    /**
     * Runs a probe that holds and binds the port its listener freed, again when another process
     * took that port first.
     */
    private ServerSocket strangerOnAPortAProbeFreed() throws IOException {
        BindException taken = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            kept.clear();
            probe(answering(0, HOLDING));
            final ServerSocket stranger = new ServerSocket();
            try {
                stranger.setReuseAddress(true);
                stranger.bind(new InetSocketAddress("127.0.0.1", listenedOn.get()));
                return stranger;
            } catch (BindException ex) {
                stranger.close();
                taken = ex;
            }
        }
        throw new AssertionError(
                "a socket could not bind the port a listener freed on 127.0.0.1 in 3 attempts",
                taken);
    }

    /** Opens a listener of Porelo's own, as the probe does, and keeps it to see it closed. */
    private NetworkProbe.Listener keep(final String bind, final Set<Integer> avoided)
            throws IOException {
        final ProbeListener listener = ProbeListener.open(bind, avoided);
        kept.add(listener);
        return listener;
    }

    private static NetworkProbe.Exec answering(final int exit, final List<String> lines) {
        return (container, command, output, deadline) -> write(output, exit, lines);
    }

    private static int write(final Path output, final int exit, final List<String> lines) {
        try {
            Files.write(output, lines, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return exit;
    }

    private static void connect(final int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 1000);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /** Waits, within a bound, until a listener the probe opened saw a connection arrive. */
    private void awaitArrival() {
        final long until = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (kept.stream().allMatch(listener -> listener.arrivals().isEmpty())) {
            if (System.nanoTime() - until > 0) {
                throw new AssertionError("no listener saw the connection arrive within 10 s");
            }
            LockSupport.parkNanos(Duration.ofMillis(5).toNanos());
        }
    }

    /** Holds that a listener was opened and that the socket of each given one is closed. */
    private static void assertClosed(final List<ProbeListener> listeners) {
        assertThat(listeners).as("a listener was opened").isNotEmpty();
        assertThat(listeners)
                .as("every listener the probe opened was closed")
                .allMatch(ProbeListener::isClosed);
    }

    /** A listener that is up and saw what it is given. */
    private record Fake(int port, List<String> arrivals) implements NetworkProbe.Listener {

        @Override
        public boolean shownUp(final Duration patience) {
            return true;
        }

        @Override
        public void close() {}
    }

    /** A listener that never shows itself up. */
    private static final class NeverUp implements NetworkProbe.Listener {

        @Override
        public int port() {
            return 41001;
        }

        @Override
        public boolean shownUp(final Duration patience) {
            return false;
        }

        @Override
        public List<String> arrivals() {
            return List.of();
        }

        @Override
        public void close() {}
    }
}
