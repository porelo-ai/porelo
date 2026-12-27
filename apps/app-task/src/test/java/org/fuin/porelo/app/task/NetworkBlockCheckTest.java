package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.runtime.container.ProbeResult;
import org.fuin.porelo.runtime.container.TaskNetwork;
import org.fuin.porelo.shield.ProbeWindows;
import org.fuin.porelo.shield.recording.RecordingEnforcement;
import org.fuin.porelo.wire.GrantedNames;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The step before an agent's session over a fake probe: only a probe that holds lets the session
 * come up, a refusal takes the task down through the rollback once, and a signal during the probe
 * does the same before the caller can.
 */
class NetworkBlockCheckTest {

    private static final String CONTAINER = "porelo-uc-1";

    private static final Instant NOW = Instant.parse("2026-01-01T10:00:00Z");

    /** The resolver and proxy as a start records it, reaching one name and one host service. */
    private static final TaskHelpers.Helper SERVICES =
            new TaskHelpers.Helper(
                    NetworkServices.HELPER,
                    List.of(
                            "porelo",
                            "shield",
                            "serve",
                            "--resolver-port",
                            "42000",
                            "--lookup-port",
                            "42003",
                            "--http-port",
                            "42001",
                            "--https-port",
                            "42002",
                            "--allow",
                            "example.com",
                            "--host-service",
                            "example.net"),
                    Map.of(),
                    TaskHelpers.BEFORE);

    private static final List<TaskHelpers.Helper> GATED =
            List.of(
                    SERVICES,
                    new TaskHelpers.Helper(
                            "gate",
                            List.of(
                                    "porelo",
                                    "gate",
                                    "serve",
                                    "--address",
                                    "127.0.0.1",
                                    "--port",
                                    "41000"),
                            Map.of(),
                            TaskHelpers.AFTER));

    @TempDir Path state;

    private Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    /** A gated task's start records the address it reaches this host at, as here. */
    @org.junit.jupiter.api.BeforeEach
    void recordTheHostAddress() throws Exception {
        Files.writeString(state.resolve(TaskRunner.HOST_ADDRESS_FILE), "169.254.1.2");
    }

    private final AtomicInteger rolledBack = new AtomicInteger();

    /** The task's block, which records each call and answers what a test chose. */
    private final RecordingEnforcement enforcement = new RecordingEnforcement(Path.of("states"));

    private final List<Runnable> hooks = new ArrayList<>();

    private final AtomicInteger unhooked = new AtomicInteger();

    @Test
    void aProbeThatReachedTheListenerRefusesNamingWhatWasReached() {
        final NetworkBlockCheck.Checked checked =
                check((container, target, listening) -> new ProbeResult.Open("169.254.1.2:41234"));

        assertThat(checked)
                .isInstanceOfSatisfying(
                        NetworkBlockCheck.Checked.Refused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(StartRefusal.NETWORK_BLOCK_OPEN);
                            assertThat(refused.line())
                                    .contains(CONTAINER, "does not hold", "169.254.1.2:41234");
                        });
    }

    @Test
    void aProbeThatShowedNothingReadableRefusesSayingWhy() {
        final NetworkBlockCheck.Checked checked =
                check(
                        (container, target, listening) ->
                                new ProbeResult.Unreadable(
                                        "the probe did not end within 30 seconds"));

        assertThat(checked)
                .isInstanceOfSatisfying(
                        NetworkBlockCheck.Checked.Refused.class,
                        refused -> {
                            assertThat(refused.reason())
                                    .isEqualTo(StartRefusal.NETWORK_BLOCK_UNREADABLE);
                            assertThat(refused.line()).contains("did not end within 30 seconds");
                        });
    }

    @Test
    void aProbeThatThrowsRefusesAsUnreadableAndNeverAsHolding() {
        final NetworkBlockCheck.Checked checked =
                check(
                        (container, target, listening) -> {
                            throw new IllegalStateException("no runtime");
                        });

        assertThat(checked)
                .isInstanceOfSatisfying(
                        NetworkBlockCheck.Checked.Refused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(StartRefusal.NETWORK_BLOCK_UNREADABLE));
    }

    @Test
    void aProbeThatHoldsLetsTheSessionComeUpAndItsRollbackNeverRuns() {
        final NetworkBlockCheck.Checked checked =
                check((container, target, listening) -> new ProbeResult.Holds());

        assertThat(checked).isInstanceOf(NetworkBlockCheck.Checked.Shown.class);
        assertThat(hooks).as("armed before the hand-over").hasSize(1);

        ((NetworkBlockCheck.Checked.Shown) checked).armed().handedOver();
        hooks.get(0).run();

        assertThat(rolledBack).as("a signal after the hand-over takes nothing down").hasValue(0);
        assertThat(unhooked).as("its hook is taken back").hasValue(1);
    }

    @Test
    void aRefusalIsSettledByTheCallersCleanUpOnceAndASignalAfterDoesNothing() {
        final NetworkBlockCheck.Checked checked =
                check((container, target, listening) -> new ProbeResult.Open("somewhere"));
        final NetworkBlockCheck.Armed armed = ((NetworkBlockCheck.Checked.Refused) checked).armed();
        final AtomicInteger cleanedUp = new AtomicInteger();

        final int code = armed.settle(() -> cleanedUp.incrementAndGet() + 68, () -> -1);
        hooks.get(0).run();

        assertThat(code).isEqualTo(69);
        assertThat(cleanedUp).hasValue(1);
        assertThat(rolledBack).as("the caller's clean-up stood in for it").hasValue(0);
        assertThat(unhooked).hasValue(1);
    }

    @Test
    void aSignalDuringTheProbeRunsTheRollbackAndNothingRunsItAgain() {
        // As a SIGTERM's shutdown hook does, apart from any interrupt of the thread: the hook
        // fires while the probe is still out.
        final NetworkBlockCheck.Checked checked =
                check(
                        (container, target, listening) -> {
                            hooks.get(0).run();
                            return new ProbeResult.Unreadable("the probe was interrupted");
                        });

        assertThat(rolledBack).as("the signal took the task down").hasValue(1);
        final AtomicInteger cleanedUp = new AtomicInteger();
        ((NetworkBlockCheck.Checked.Refused) checked)
                .armed()
                .settle(
                        () -> {
                            cleanedUp.incrementAndGet();
                            return 0;
                        },
                        () -> -1);
        hooks.get(0).run();

        assertThat(rolledBack).as("once").hasValue(1);
        assertThat(cleanedUp).as("the task is not taken down a second time").hasValue(0);
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
    }

    @Test
    void anInterruptedProbeIsRefusedAndItsCleanUpRunsWithTheInterruptKeptForAfter() {
        final AtomicReference<Boolean> interruptedWhileCleaning = new AtomicReference<>();
        try {
            final NetworkBlockCheck.Checked checked =
                    check(
                            (container, target, listening) -> {
                                Thread.currentThread().interrupt();
                                return new ProbeResult.Unreadable("the probe was interrupted");
                            });

            ((NetworkBlockCheck.Checked.Refused) checked)
                    .armed()
                    .settle(
                            () -> {
                                interruptedWhileCleaning.set(
                                        Thread.currentThread().isInterrupted());
                                return 0;
                            },
                            () -> -1);

            assertThat(interruptedWhileCleaning.get())
                    .as("the clean-up's podman calls are not cut short")
                    .isFalse();
            assertThat(Thread.currentThread().isInterrupted()).as("and kept for after").isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void theProbesOwnConnectionsAreRecordedBeforeItRuns() throws Exception {
        Files.writeString(state.resolve(TaskRunner.HOST_ADDRESS_FILE), "169.254.1.2");
        final AtomicReference<Boolean> recordedFirst = new AtomicReference<>();

        check(
                (container, target, listening) -> {
                    try {
                        listening.at(
                                List.of(
                                        new TaskNetwork.Endpoint("169.254.1.2", 41234),
                                        new TaskNetwork.Endpoint("2001:db8::7", 41235)),
                                "example.com");
                    } catch (java.io.IOException ex) {
                        throw new java.io.UncheckedIOException(ex);
                    }
                    recordedFirst.set(ProbeWindows.covers(state, "tcp", "169.254.1.2", 41234, NOW));
                    return new ProbeResult.Holds();
                });

        assertThat(recordedFirst.get()).isTrue();
        assertThat(ProbeWindows.covers(state, "tcp", "2001:db8::7", 41235, NOW))
                .as("the listener on the host's IPv6 address too")
                .isTrue();
        assertThat(ProbeWindows.covers(state, "udp", "10.89.0.1", 53, NOW)).isTrue();
        assertThat(ProbeWindows.covers(state, "tcp", "10.89.0.1", 53, NOW)).isTrue();
        assertThat(ProbeWindows.covers(state, "tcp", "169.254.1.2", 41000, NOW))
                .as("the gate's own port is not the probe's to hide")
                .isFalse();
    }

    @Test
    void theProbesWindowEndsWhenItReturnsSoAnUpstreamQueryAfterItIsAskedAbout() {
        final MovingClock moving = new MovingClock(NOW);
        clock = moving;
        final AtomicReference<Boolean> duringTheProbe = new AtomicReference<>();

        check(
                (container, target, listening) -> {
                    try {
                        listening.at(List.of(), "example.com");
                    } catch (java.io.IOException ex) {
                        throw new java.io.UncheckedIOException(ex);
                    }
                    moving.pass(java.time.Duration.ofSeconds(1));
                    duringTheProbe.set(
                            ProbeWindows.covers(state, "udp", "10.89.0.1", 53, moving.instant()));
                    moving.pass(java.time.Duration.ofSeconds(1));
                    return new ProbeResult.Holds();
                });
        final Instant ended = moving.instant();

        assertThat(duringTheProbe.get()).as("its own query while it runs").isTrue();
        assertThat(ProbeWindows.covers(state, "udp", "10.89.0.1", 53, ended.plusSeconds(10)))
                .as("10 s after the probe ended")
                .isFalse();
        assertThat(ProbeWindows.covers(state, "tcp", "10.89.0.1", 53, ended.plusSeconds(1)))
                .as("a second after it ended, well within its deadline")
                .isFalse();
    }

    @Test
    void theProbesWindowLastsNoLongerThanItsDeadlineAndASlackWhereItWasNeverClosed()
            throws Exception {
        final AtomicReference<Instant> until = new AtomicReference<>();
        check(
                (container, target, listening) -> {
                    try {
                        listening.at(List.of(), "example.com");
                        until.set(
                                java.nio.file.Files.readAllLines(state.resolve(ProbeWindows.FILE))
                                        .stream()
                                        .map(line -> line.split("\t"))
                                        .filter(fields -> fields.length == 5)
                                        .map(fields -> Instant.parse(fields[4]))
                                        .findFirst()
                                        .orElseThrow());
                    } catch (java.io.IOException ex) {
                        throw new java.io.UncheckedIOException(ex);
                    }
                    return new ProbeResult.Holds();
                });

        assertThat(until.get()).isEqualTo(NOW.plusSeconds(30 + 2));
    }

    @Test
    void aGateWhoseRecordNamesNoPortIsUnreadableAndNeverTakenForNoGate() {
        final List<String> probed = new ArrayList<>();
        final List<TaskHelpers.Helper> portless =
                List.of(
                        SERVICES,
                        new TaskHelpers.Helper(
                                "gate",
                                List.of("porelo", "gate", "serve", "--address", "127.0.0.1"),
                                Map.of(),
                                TaskHelpers.AFTER));

        final NetworkBlockCheck.Checked checked =
                checker(
                                (container, target, listening) -> {
                                    probed.add(container);
                                    return new ProbeResult.Holds();
                                })
                        .check(CONTAINER, portless, rolledBack::incrementAndGet);

        assertThat(checked)
                .isInstanceOfSatisfying(
                        NetworkBlockCheck.Checked.Refused.class,
                        refused -> {
                            assertThat(refused.reason())
                                    .isEqualTo(StartRefusal.NETWORK_BLOCK_UNREADABLE);
                            assertThat(refused.line()).contains("no port");
                        });
        assertThat(probed).as("not probed as a task without a gate").isEmpty();
    }

    @Test
    void aGateRecordedAnywhereButOnTheLoopbackIsRefused() {
        // Harm: a gate that listens on this machine's network is handed on.
        final List<TaskHelpers.Helper> open =
                List.of(
                        SERVICES,
                        new TaskHelpers.Helper(
                                "gate",
                                List.of(
                                        "porelo",
                                        "gate",
                                        "serve",
                                        "--address",
                                        "0.0.0.0",
                                        "--port",
                                        "41000"),
                                Map.of(),
                                TaskHelpers.AFTER));

        assertThat(
                        checker((container, target, listening) -> new ProbeResult.Holds())
                                .check(CONTAINER, open, rolledBack::incrementAndGet))
                .isInstanceOfSatisfying(
                        NetworkBlockCheck.Checked.Refused.class,
                        refused -> assertThat(refused.line()).contains("0.0.0.0", "loopback"));
    }

    @Test
    void aGateWithoutTheRecordedWayFromTheTaskIsUnreadable() throws Exception {
        Files.delete(state.resolve(TaskRunner.HOST_ADDRESS_FILE));

        assertThat(check((container, target, listening) -> new ProbeResult.Holds()))
                .isInstanceOfSatisfying(
                        NetworkBlockCheck.Checked.Refused.class,
                        refused -> assertThat(refused.line()).contains("is not recorded"));
    }

    @Test
    void theTargetIsTheGatesPortAndTheUpstreamsOfTheHost() {
        final TaskNetwork.Target target = checker(null).target(GATED);

        assertThat(target.hostAddress()).isEqualTo("169.254.1.2");
        assertThat(target.bind()).isEqualTo("127.0.0.1");
        assertThat(target.openPort()).isEqualTo(41000);
        assertThat(target.serves()).isEqualTo("its git gate");
        assertThat(target.proxied()).as("a class that cannot be read is shown its proxy").isTrue();
        assertThat(target.upstreams()).containsExactly("10.89.0.1");
    }

    @Test
    void aTaskWithoutAGateIsShownTheWayToItsResolver() {
        final TaskNetwork.Target target = checker(null).target(List.of(SERVICES));

        assertThat(target.openPort()).isEqualTo(42000);
        assertThat(target.serves()).isEqualTo("its resolver");
    }

    @Test
    void aTaskWithoutARecordedResolverIsUnreadableAndNeverProbed() {
        final List<String> probed = new ArrayList<>();

        assertThat(
                        checker(
                                        (container, target, listening) -> {
                                            probed.add(container);
                                            return new ProbeResult.Holds();
                                        })
                                .check(CONTAINER, List.of(), rolledBack::incrementAndGet))
                .isInstanceOfSatisfying(
                        NetworkBlockCheck.Checked.Refused.class,
                        refused -> assertThat(refused.line()).contains("resolver and proxy"));
        assertThat(probed).isEmpty();
    }

    @Test
    void aNameTheTaskMayResolveIsNeverAsked() throws Exception {
        GrantedNames.add(state, "example.org");

        assertThat(checker(null).canaries(GATED))
                .as("allowed, a host service, or under a grant")
                .containsExactly("iana.org");
    }

    @Test
    void theStepProbesThroughTheEnforcementAndAnswersWhatItChose() {
        enforcement.probe = new ProbeResult.Open("192.0.2.7:443");

        final NetworkBlockCheck.Checked checked =
                checker(null).check(CONTAINER, GATED, rolledBack::incrementAndGet);

        assertThat(enforcement.calls)
                .as("the probe is the enforcement's, asked once for this task")
                .containsExactly("probe " + CONTAINER);
        assertThat(checked)
                .isInstanceOfSatisfying(
                        NetworkBlockCheck.Checked.Refused.class,
                        refused ->
                                assertThat(refused.line())
                                        .contains("does not hold", "192.0.2.7:443"));
    }

    private NetworkBlockCheck.Checked check(final TaskNetwork network) {
        return checker(network).check(CONTAINER, GATED, rolledBack::incrementAndGet);
    }

    private NetworkBlockCheck checker(final TaskNetwork network) {
        enforcement.probing = network;
        return new NetworkBlockCheck(
                enforcement,
                state,
                () -> List.of("10.89.0.1"),
                action -> {
                    hooks.add(action);
                    return unhooked::incrementAndGet;
                },
                clock);
    }

    /** A clock a test moves on. */
    private static final class MovingClock extends Clock {

        private Instant now;

        MovingClock(final Instant now) {
            this.now = now;
        }

        void pass(final java.time.Duration time) {
            now = now.plus(time);
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(final java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
