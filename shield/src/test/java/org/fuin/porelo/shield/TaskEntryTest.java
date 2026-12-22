package org.fuin.porelo.shield;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.runtime.container.RunAnswer;
import org.fuin.porelo.runtime.container.RunMark;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link TaskEntry}: a run is entered only while the runtime confirms right before that
 * it goes on, a task started again is another run that an entry of the earlier one never reaches,
 * and a saved command is given the new run's process wherever it names one.
 */
class TaskEntryTest {

    private static final String CONTAINER = "porelo-uc-shell";

    private static final Instant FIRST = Instant.parse("2026-01-01T00:00:00Z");

    private final RecordingRuntime runtime = new RecordingRuntime();

    /** The process ids each way in was built from. */
    private final List<Long> entered = new ArrayList<>();

    @BeforeEach
    void running() {
        final RecordingRuntime.Task task = new RecordingRuntime.Task(CONTAINER, "c0ffee");
        task.running = true;
        task.pid = 4711;
        task.started = FIRST;
        runtime.state().tasks.put(CONTAINER, task);
    }

    private TaskEntry current() {
        return TaskEntry.current(runtime.containers(), runtime.processes().orElseThrow(), CONTAINER)
                .orElseThrow();
    }

    private void startedAgain() {
        runtime.containers().stop(CONTAINER);
        runtime.state().tasks.get(CONTAINER).pid = 4712;
        runtime.state().tasks.get(CONTAINER).started = FIRST.plusSeconds(90);
        runtime.containers().start(CONTAINER);
    }

    @Test
    void aRunThatGoesOnIsEnteredByItsProcess() {
        final TaskEntry entry = current();

        assertThat(entry.enter(entered::add)).contains(true);
        assertThat(entered).containsExactly(4711L);
        assertThat(entry.root()).contains(Path.of("/proc", "4711", "root"));
    }

    @Test
    void aTaskStartedAgainIsANewRunAndNothingEntersItWithTheEarliersMark() {
        final TaskEntry earlier = current();
        final RunMark mark = earlier.mark().orElseThrow();
        startedAgain();

        assertThat(earlier.ask()).isEqualTo(RunAnswer.ENDED);
        assertThat(earlier.enter(entered::add)).isEmpty();
        assertThat(earlier.inNetwork(List.of("true"))).isEmpty();
        assertThat(earlier.root()).isEmpty();
        assertThat(
                        TaskEntry.of(runtime.containers(), runtime.processes().orElseThrow(), mark)
                                .orElseThrow()
                                .enter(entered::add))
                .as("the earlier mark, read again")
                .isEmpty();
        assertThat(entered).as("no way in was built").isEmpty();
        assertThat(current().mark())
                .as("the run after it has a mark of its own")
                .hasValueSatisfying(later -> assertThat(later).isNotEqualTo(mark));
    }

    @Test
    void aRunTheRuntimeCannotAnswerForIsNeverEntered() {
        final TaskEntry entry = current();
        runtime.state().refusing.put("ask", "runtime is offline");

        assertThat(entry.ask()).isEqualTo(RunAnswer.UNANSWERED);
        assertThat(entry.enter(entered::add)).isEmpty();
        assertThat(entered).isEmpty();
    }

    @Test
    void aHelperToldItsContainerFollowsTheRunWhoseProcessItWasGiven() {
        final TaskEntry given =
                TaskEntry.given(
                        runtime.containers(),
                        runtime.processes().orElseThrow(),
                        CONTAINER,
                        4711,
                        FIRST.toString());

        assertThat(given.mark()).as("bound to the run that goes on").isPresent();
        startedAgain();

        assertThat(given.ask()).isEqualTo(RunAnswer.ENDED);
        assertThat(given.enter(entered::add)).isEmpty();
    }

    @Test
    void aHelperGivenAnEarlierRunsProcessIsBoundToNothing() {
        startedAgain();
        final TaskEntry given =
                TaskEntry.given(
                        runtime.containers(),
                        runtime.processes().orElseThrow(),
                        CONTAINER,
                        4711,
                        FIRST.toString());

        assertThat(given.mark()).isEmpty();
        assertThat(given.enter(entered::add)).isEmpty();
        assertThat(entered).isEmpty();
    }

    @Test
    void theOptionsCarryTheRunsProcess() {
        final TaskEntry entry = current();

        assertThat(entry.option(TaskEntry.PID)).containsExactly("--pid", "4711");
        assertThat(entry.option(TaskEntry.BIND_IN)).containsExactly("--bind-in", "4711");
        assertThat(entry.option(TaskEntry.PID_STARTED))
                .containsExactly("--pid-started", FIRST.toString());
        assertThatThrownBy(() -> entry.option("--at")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aSavedCommandIsGivenTheNewRunsProcessWhereverItNamesOne() {
        final List<String> saved =
                List.of(
                        "podman",
                        "unshare",
                        "/usr/bin/nsenter",
                        "--target",
                        "11",
                        "--net",
                        "/usr/bin/porelo",
                        "vault",
                        "relay",
                        "--pid-started",
                        "2025-12-01T00:00:00Z",
                        "--bind-in",
                        "11",
                        "--at",
                        "/run/porelo/vault.sock");

        assertThat(current().rewrite(saved))
                .containsExactly(
                        "podman",
                        "unshare",
                        "/usr/bin/nsenter",
                        "--target",
                        "4711",
                        "--net",
                        "/usr/bin/porelo",
                        "vault",
                        "relay",
                        "--pid-started",
                        FIRST.toString(),
                        "--bind-in",
                        "4711",
                        "--at",
                        "/run/porelo/vault.sock");
    }

    @Test
    void aSavedCommandWithoutTheStartOfItsProcessIsRefused() {
        assertThat(TaskEntry.carriesStart(List.of("watch", "--pid", "11"))).isFalse();
        assertThatThrownBy(() -> current().rewrite(List.of("watch", "--pid", "11")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aCommandEntersTheNetworkOnlyThroughTheEntrysPrefix() {
        final List<String> entered =
                current()
                        .inNetwork(
                                List.of("/usr/bin/porelo", "read"),
                                name -> Path.of("/usr/bin", name))
                        .orElseThrow();

        assertThat(TaskEntry.entersNetwork(entered)).isTrue();
        assertThat(TaskEntry.entersNetwork(List.of("/usr/bin/porelo", "watch", "--pid", "4711")))
                .as("a helper on the host, told the process")
                .isFalse();
    }
}
