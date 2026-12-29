package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeoutException;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Harm: a person who left keeps a running manager and a pending lock, because the host gave up on
 * the manager's stop before systemd itself would have ended it.
 */
class HostManagerStopTest {
    private static final Duration OWN_AND_MARGIN = Duration.ofSeconds(150);

    @TempDir Path directory;
    FollowFixture f;
    String ownTimeout = "1min 30s\n";

    /** The bound each stop of a person's manager was given, in order. */
    final List<Duration> bounds = new ArrayList<>();

    @BeforeEach
    void host() throws Exception {
        f = new FollowFixture(directory);
        f.before =
                argv -> {
                    if (stops(argv)) {
                        bounds.add(f.timeouts.getLast());
                    }
                };
        f.override = argv -> shows(argv) ? new HostPrograms.Result(0, ownTimeout) : null;
    }

    private static boolean systemctl(List<String> argv, String verb) {
        return argv.getFirst().endsWith("systemctl")
                && argv.get(1).equals(verb)
                && argv.getLast().startsWith("user@");
    }

    private static boolean stops(List<String> argv) {
        return systemctl(argv, "stop");
    }

    private static boolean shows(List<String> argv) {
        return systemctl(argv, "show") && argv.contains("--property=TimeoutStopUSec");
    }

    private long uid(String login) {
        return f.accounts.get(login);
    }

    private void readBeforeEachStop() {
        assertThat(f.commands.stream().filter(argv -> stops(argv) || shows(argv)).toList())
                .as("the timeout of the same manager is read right before each stop")
                .hasSize(2 * bounds.size())
                .satisfies(
                        calls -> {
                            for (int i = 0; i < calls.size(); i += 2) {
                                assertThat(shows(calls.get(i))).isTrue();
                                assertThat(stops(calls.get(i + 1))).isTrue();
                                assertThat(calls.get(i).getLast())
                                        .isEqualTo(calls.get(i + 1).getLast());
                            }
                        });
    }

    private void bobLeaves() {
        f.answer.put("projects", List.of());
        f.next("b");
    }

    @ParameterizedTest
    @CsvSource({
        "1min 30s, DEFAULT, 150",
        "1min 30s, machines=2.0, 300",
        "1min 30s, services=2.0, 150",
        "10s, DEFAULT, 70"
    })
    void aStopWaitsForTheManagersOwnTimeoutAndAMinute(String own, String line, int seconds) {
        ownTimeout = own + "\n";
        f.runtime.limited(factors(line)).stopManager(uid("bob"));
        assertThat(bounds).containsExactly(Duration.ofSeconds(seconds));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "infinity", "soon"})
    void aTimeoutThatNamesNoLengthKeepsTheOrdinaryBound(String own) {
        ownTimeout = own + "\n";
        f.runtime.stopManager(uid("bob"));
        f.runtime.limited(factors("machines=2.0")).stopManager(uid("bob"));
        assertThat(bounds).containsExactly(Duration.ofSeconds(60), Duration.ofSeconds(120));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aTimeoutThatCannotBeReadIsAskedForWithinTheOrdinaryBoundAndStillStops(boolean exits) {
        final List<Duration> asked = new ArrayList<>();
        final var recorded = f.before;
        f.before =
                argv -> {
                    recorded.accept(argv);
                    if (shows(argv)) {
                        asked.add(f.timeouts.getLast());
                        if (!exits) {
                            throw timedOut();
                        }
                    }
                };
        f.override = argv -> shows(argv) ? new HostPrograms.Result(1, ownTimeout) : null;
        f.runtime.stopManager(uid("bob"));
        assertThat(asked).containsExactly(Duration.ofSeconds(60));
        assertThat(bounds).containsExactly(Duration.ofSeconds(60));
    }

    @Test
    void theCallersDeadlineCutsTheStopAndTheRefusalNamesWhatWasWaited() {
        stopsNeverEnd();
        final var bounded = f.runtime.until(f.clock, f.now.plusSeconds(100));
        assertThatThrownBy(() -> bounded.limited(factors("DEFAULT")).stopManager(uid("bob")))
                .isInstanceOf(HostRefusal.class)
                .hasMessage(
                        "systemctl stop user@"
                                + uid("bob")
                                + ".service did not end within 100 seconds");
        assertThat(bounds).containsExactly(Duration.ofSeconds(100));
    }

    @Test
    void aStopThatFailsAtOnceIsNoTimeout() {
        f.override = argv -> stops(argv) ? new HostPrograms.Result(1, "") : null;
        assertThatThrownBy(() -> f.runtime.stopManager(uid("bob")))
                .isInstanceOf(HostRefusal.class)
                .hasMessage("systemctl failed (exit 1)");
    }

    @Test
    void aLockStopsTheManagerTwiceUnderItsOwnTimeout() throws Exception {
        f.run();
        bobLeaves();
        f.person(1).put("revoked", true);
        f.commands.clear();
        f.run();
        final String bob = "user@" + uid("bob") + ".service";
        assertThat(f.commands.stream().filter(argv -> stops(argv) && argv.contains(bob)))
                .as("once with the sessions, once after the tasks were stopped")
                .hasSize(2);
        assertThat(bounds).isNotEmpty().containsOnly(OWN_AND_MARGIN);
        readBeforeEachStop();
    }

    @Test
    void aLockWhoseStopDoesNotEndIsPendingAndTheFollowSaysWhy() throws Exception {
        f.run();
        bobLeaves();
        stopsNeverEnd();
        for (String said :
                List.of(
                        "the organization is taken; the next follow retries: bob: ",
                        "the next follow retries host revocation: bob: ")) {
            assertThatThrownBy(f::run)
                    .isInstanceOf(HostRefusal.class)
                    .hasMessageContaining(
                            said
                                    + "systemctl stop user@"
                                    + uid("bob")
                                    + ".service did not end within 150 seconds")
                    .extracting("exitCode")
                    .isEqualTo(69);
            assertThat(f.read("/etc/porelo-host/people/bob.conf")).contains("lock=pending");
        }
    }

    // The manager stays up from the purge's own cleanup on, so every stop of a purge runs: its
    // cleanup's, the one before userdel, both repeated ones and the cleanup's after the refusal.
    @Test
    void everyStopOfAPurgeWaitsForTheManagersOwnTimeout() throws Exception {
        f.run();
        bobLeaves();
        f.run();
        f.now = f.now.plusSeconds(7 * 86400);
        final var recorded = f.before;
        f.before =
                argv -> {
                    if (argv.contains("vault") && argv.contains("clear")) {
                        f.managersStayActive = true;
                        f.commands.clear();
                        bounds.clear();
                    }
                    recorded.accept(argv);
                };
        assertThatThrownBy(() -> new FollowPeople(f.context()).purge("bob", false))
                .isInstanceOf(HostRefusal.class)
                .hasMessageContaining("the user manager of bob is still active");
        assertThat(bounds)
                .containsExactly(
                        OWN_AND_MARGIN,
                        OWN_AND_MARGIN,
                        OWN_AND_MARGIN,
                        OWN_AND_MARGIN,
                        OWN_AND_MARGIN);
        readBeforeEachStop();
    }

    @Test
    void aDownWaitsForEachManagersOwnTimeout() throws Exception {
        final var sink = new PrintWriter(java.io.Writer.nullWriter());
        final var runtime = f.runtime.until(f.clock, f.now.plusSeconds(300));
        assertThat(new HostStarts(f.host, runtime, f.clock).hold(sink, sink)).isZero();
        assertThat(bounds)
                .as("alice, bob and charlie")
                .containsExactly(OWN_AND_MARGIN, OWN_AND_MARGIN, OWN_AND_MARGIN);
        readBeforeEachStop();
    }

    private void stopsNeverEnd() {
        final var recorded = f.before;
        f.before =
                argv -> {
                    recorded.accept(argv);
                    if (stops(argv)) {
                        throw timedOut();
                    }
                };
    }

    /** What the real runner throws when a program does not end within its bound. */
    private static IOException timedOut() {
        return new IOException("Host program exceeded its timeout", new TimeoutException());
    }

    private static LimitFactors factors(String line) {
        return LimitFactors.parse(line.equals("DEFAULT") ? LimitFactors.DEFAULT.line() : line);
    }
}
