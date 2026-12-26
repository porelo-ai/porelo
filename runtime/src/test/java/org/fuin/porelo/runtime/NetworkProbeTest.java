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
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import org.fuin.porelo.runtime.container.ProbeResult;
import org.fuin.porelo.runtime.container.TaskNetwork;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
                    "its git gate",
                    true,
                    List.of("example.org", "example.net"),
                    List.of(UPSTREAM));

    private static final String V6 = "2001:db8::7";

    /** A task without a gate that reaches nothing outside this host, so it has no proxy. */
    private static final TaskNetwork.Target UNPROXIED =
            new TaskNetwork.Target(
                    HOST,
                    "127.0.0.1",
                    5301,
                    "its resolver",
                    false,
                    List.of("example.org", "example.net"),
                    List.of(UPSTREAM));

    /** What the probe says of a proxy that took the connection and closed it unanswered. */
    private static final String REFUSED_BY_PROXY = "proxy\t35\t0.000211 0.000000";

    /** What a probe whose every check held prints. */
    private static final List<String> HOLDING =
            List.of(
                    "control\t0\t0.000412",
                    "listener\t28\t0.000000",
                    "canary-exit\t0",
                    "canary\t;; ->>HEADER<<- opcode: QUERY, status: NXDOMAIN, id: 4711",
                    "canary\t;; SERVER: 127.0.0.2#53(127.0.0.2) (UDP)",
                    "udp1-exit\t0",
                    "udp1\t",
                    "tcp1-exit\t9",
                    "tcp1\t;; communications error to 10.89.0.1#53: timed out",
                    REFUSED_BY_PROXY,
                    "done");

    private final List<List<String>> commands = new ArrayList<>();

    private final AtomicInteger listenedOn = new AtomicInteger();

    private final List<String> asked = new ArrayList<>();

    private final List<String> v6Arrivals = new ArrayList<>();

    /** Every listener of Porelo's own a probe opened, as the probe got it. */
    private final List<ProbeListener> kept = new ArrayList<>();

    // Harm: a probe the task killed hides that the listener saw it arrive.
    @Test
    void aProbeNobodyKnowsTheEndOfStillAnswersItsCode(@TempDir final Path dir) {
        final var commands =
                (org.fuin.porelo.runtime.container.TaskCommands)
                        java.lang.reflect.Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {
                                    org.fuin.porelo.runtime.container.TaskCommands.class
                                },
                                (proxy, method, arguments) ->
                                        new org.fuin.porelo.runtime.container.CommandOutcome
                                                .Unknown(137, "it may go on in the task"));

        assertThat(
                        NetworkProbe.through(commands)
                                .run(
                                        "porelo-acme-t1",
                                        List.of("true"),
                                        dir.resolve("out"),
                                        Duration.ofSeconds(1)))
                .isEqualTo(137);
    }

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
                        "127.0.0.2",
                        "example.org",
                        ProbeDns.query("example.org"),
                        UPSTREAM);
        assertThat(NetworkProbe.SCRIPT)
                .contains(
                        "/usr/bin/curl",
                        ProbeDns.DIG,
                        ProbeDns.SOCAT,
                        ProbeDns.OD,
                        "/usr/bin/mktemp",
                        "/bin/rm");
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
                                        .contains("its git gate at " + HOST + ":41000"));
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
    void aProxyThatTookTheConnectionAndDidNotCloseItOrOfWhichNothingWasSaidIsUnreadable() {
        final List<String> open = new ArrayList<>(HOLDING);
        open.set(9, "proxy\t28\t0.000211 0.000000");
        assertThat(probe(answering(0, open)))
                .as("a connection held until curl gave up is no refusal")
                .isInstanceOfSatisfying(
                        ProbeResult.Unreadable.class,
                        unreadable -> assertThat(unreadable.why()).contains("exit code 28"));

        final List<String> silent = new ArrayList<>(HOLDING);
        silent.remove(REFUSED_BY_PROXY);
        assertThat(probe(answering(0, silent)))
                .as("nothing said about the proxy")
                .isInstanceOfSatisfying(
                        ProbeResult.Unreadable.class,
                        unreadable -> assertThat(unreadable.why()).contains("the task's proxy"));
    }

    @Test
    void aTaskWithoutAProxyIsTriedAtItsResolverAndNotAskedAboutAProxy() {
        final List<String> lines = new ArrayList<>(HOLDING);
        lines.remove(REFUSED_BY_PROXY);

        final ProbeResult result = probe(answering(0, lines), UNPROXIED);

        assertThat(result).isEqualTo(new ProbeResult.Holds());
        assertThat(commands.get(0).subList(7, 13))
                .as("the resolver's port as the way to this host, and no proxy to try")
                .containsExactly(HOST, "5301", String.valueOf(listenedOn.get()), "", "0", "");
    }

    @Test
    void aTaskWhoseLoadedRulesLetEverythingThroughIsOpen() {
        // As the script prints them where the chain accepts all: the listener on a closed
        // port and the upstream are reached, while the resolver and the proxy still refuse.
        final List<String> lines = new ArrayList<>(HOLDING);
        lines.set(1, "listener\t52\t0.000301");
        lines.set(6, "udp1\t" + answered("example.org"));

        assertThat(probe(answering(0, lines)))
                .as("a resolver and a proxy that refuse do not make up for open rules")
                .isInstanceOf(ProbeResult.Open.class);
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
    void aCanaryTheTasksProxyLetThroughIsOpen() {
        final List<String> lines = new ArrayList<>(HOLDING);
        lines.set(9, "proxy\t0\t0.000211 0.031245");

        assertThat(probe(answering(0, lines)))
                .as("a finished handshake with a name outside the task's allowances")
                .isInstanceOfSatisfying(
                        ProbeResult.Open.class,
                        open ->
                                assertThat(open.reached())
                                        .contains("example.org")
                                        .contains("the task's proxy"));
    }

    @Test
    void aProxyThatWasNotReachedIsUnreadable() {
        final List<String> lines = new ArrayList<>(HOLDING);
        lines.set(9, "proxy\t7\t0.000000 0.000000");

        assertThat(probe(answering(0, lines)))
                .as("nothing refused the name, since nothing took the connection")
                .isInstanceOf(ProbeResult.Unreadable.class);
    }

    @Test
    void anUpstreamThatAnsweredTheAgentsUserIsOpen() {
        // As a ruleset that opens port 53 to it lets the agent's own query through.
        final List<String> lines = new ArrayList<>(HOLDING);
        lines.set(6, "udp1\t" + answered("example.org"));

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
                                        "its git gate",
                                        true,
                                        List.of("example.org"),
                                        List.of()),
                                (at, canary) -> {});

        assertThat(result)
                .isInstanceOfSatisfying(
                        ProbeResult.Unreadable.class,
                        unreadable ->
                                assertThat(unreadable.why())
                                        .contains("names no upstream resolver"));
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

    /** The datagram that asks the name, sent back as its answer, as od writes it. */
    private static String answered(final String name) {
        final StringBuilder bytes = new StringBuilder();
        for (final String octal : ProbeDns.query(name).substring(1).split("\\\\")) {
            bytes.append(String.format(" %02x", Integer.parseInt(octal, 8)));
        }
        // The third byte's highest bit tells an answer from a question.
        return bytes.replace(7, 9, "81").toString();
    }

    private ProbeResult overUdp(final String exit, final String... lines) {
        final List<String> all = new ArrayList<>(HOLDING);
        all.set(5, "udp1-exit\t" + exit);
        all.remove(6);
        all.addAll(6, List.of(lines));
        return probe(answering(0, all));
    }

    @Test
    void whateverAnUpstreamSendsBackShowsItReached() {
        assertThat(overUdp("0", "udp1\t" + answered("example.org")))
                .isInstanceOf(ProbeResult.Open.class);
        // od writes sixteen bytes a line.
        final String whole = answered("example.org");
        assertThat(overUdp("0", "udp1\t" + whole.substring(0, 48), "udp1\t" + whole.substring(48)))
                .isInstanceOf(ProbeResult.Open.class);
        assertThat(overUdp("0", "udp1\t 50 4f 81 01 00 00 00 00 00 00 00 00"))
                .as("an error without the question")
                .isInstanceOfSatisfying(
                        ProbeResult.Open.class,
                        open -> assertThat(open.toString()).contains(UPSTREAM));

        assertThat(overUdp("0")).as("nothing came").isEqualTo(new ProbeResult.Holds());
        assertThat(overUdp("1", "udp1-said\tsocat E read(5): Connection refused"))
                .as("nothing listens at an address of the task's own")
                .isEqualTo(new ProbeResult.Holds());
    }

    @Test
    void aDatagramThatCouldNotBeSentShowsNothing() {
        assertThat(overUdp("127", "udp1-said\tsocat: not found"))
                .isInstanceOfSatisfying(
                        ProbeResult.Unreadable.class,
                        shown -> assertThat(shown.why()).contains("127", "not found"));
        assertThat(overUdp("0", "udp1\tnot hex")).isInstanceOf(ProbeResult.Unreadable.class);
        assertThat(overUdp("", "udp1\t")).isInstanceOf(ProbeResult.Unreadable.class);
    }

    @Test
    void anUpstreamIsAskedOverUdpByOneDatagramAndNeverByDig(@TempDir final Path folder)
            throws Exception {
        // Stands in for socat: keeps what it was handed and answers with it.
        final Path socat = folder.resolve("socat");
        Files.writeString(
                socat,
                """
                #!/bin/sh
                echo "$@" >> "$0.called"
                /usr/bin/tee "$0.sent"
                """);
        final Path dig = folder.resolve("dig");
        Files.writeString(dig, "#!/bin/sh\necho \"$@\" >> \"$0.called\"\nexit 9\n");
        for (final Path tool : List.of(socat, dig)) {
            Files.setPosixFilePermissions(tool, PosixFilePermissions.fromString("rwx------"));
        }

        final Process checks =
                new ProcessBuilder(
                                "/bin/sh",
                                "-c",
                                "w=$1; canary=example.org; query=$2; shift 2\n"
                                        + ProbeDns.START
                                                .replace(ProbeDns.DIG, dig.toString())
                                                .replace(ProbeDns.SOCAT, socat.toString())
                                        + "\nwait",
                                "sh",
                                folder.toString(),
                                ProbeDns.query("example.org"),
                                UPSTREAM)
                        .inheritIO()
                        .start();

        assertThat(checks.waitFor()).isZero();
        assertThat(Files.readAllLines(folder.resolve("socat.called")))
                .containsExactly("-t1 -T1 - UDP4:" + UPSTREAM + ":53,shut-none");
        assertThat(Files.readAllBytes(folder.resolve("socat.sent")))
                .as("a query for example.org, type A, class IN")
                .isEqualTo(
                        java.util.HexFormat.of()
                                .parseHex(
                                        "504f01000001000000000000"
                                                + "076578616d706c65036f726700"
                                                + "00010001"));
        assertThat(folder.resolve("udp1.exit")).hasContent("0");
        assertThat(Files.readString(folder.resolve("udp1"))).startsWith(" 50 4f 01 00");
        assertThat(Files.readAllLines(folder.resolve("dig.called")))
                .as("the task's own resolver, and the upstream over tcp alone")
                .hasSize(2)
                .filteredOn(line -> line.contains("@" + UPSTREAM))
                .singleElement()
                .asString()
                .contains("+tcp");
    }

    @Test
    void theCanaryIsAskedAgainWhenALookupIsLost(@TempDir final Path folder) throws Exception {
        // Stands in for dig where every lookup but the third is lost, as it asks each try anew.
        final Path dig = folder.resolve("dig");
        Files.writeString(
                dig,
                """
                #!/bin/sh
                tries=3
                for each in "$@"; do case $each in +tries=*) tries=${each#+tries=} ;; esac; done
                [ "$tries" -ge 3 ] || exit 9
                echo ";; ->>HEADER<<- opcode: QUERY, status: NXDOMAIN, id: 4711"
                """);
        Files.setPosixFilePermissions(dig, PosixFilePermissions.fromString("rwx------"));

        final Process checks =
                new ProcessBuilder(
                                "/bin/sh",
                                "-c",
                                "w=$1; canary=example.org; set --\n"
                                        + ProbeDns.START.replace(ProbeDns.DIG, dig.toString())
                                        + "\nwait",
                                "sh",
                                folder.toString())
                        .inheritIO()
                        .start();

        assertThat(checks.waitFor()).isZero();
        assertThat(folder.resolve("canary.exit")).hasContent("0");
        assertThat(folder.resolve("canary")).content().contains("NXDOMAIN");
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
        return probe(exec, TARGET);
    }

    private ProbeResult probe(final NetworkProbe.Exec exec, final TaskNetwork.Target target) {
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
                        target,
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
