package org.fuin.porelo.app.egress;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.runtime.Podman;
import org.fuin.porelo.runtime.container.TaskPid;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.shield.TaskEntry;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A clearance watcher ends with the run of its task it was given, and with nothing else: not for a
 * look the runtime could not answer, and never by following the task into its next run.
 */
class ShieldWatchEndsWithItsContainerTest {

    @TempDir Path dir;

    @Test
    void aWatcherFollowsWhileItsContainerRunsAndEndsOnceItIsGone() throws Exception {
        final Process container = new ProcessBuilder("sleep", "60").start();
        final TaskPid process = identity(container);
        try {
            final Path events = dir.resolve("events.jsonl");
            Files.writeString(events, "first\n", StandardCharsets.UTF_8);
            final List<String> handled = new CopyOnWriteArrayList<>();
            final CompletableFuture<Boolean> watcher =
                    CompletableFuture.supplyAsync(
                            () -> {
                                try {
                                    return ShieldWatchCommand.followUntil(
                                            events,
                                            handled::add,
                                            gone(process),
                                            new CountDownLatch(1));
                                } catch (Exception ex) {
                                    throw new IllegalStateException(ex);
                                }
                            });

            Thread.sleep(Duration.ofMillis(1500));
            assertThat(watcher).isNotDone();
            Files.writeString(
                    events,
                    "second\n",
                    StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.APPEND);
            Thread.sleep(Duration.ofMillis(1500));

            container.destroy();
            container.waitFor(5, TimeUnit.SECONDS);

            assertThat(watcher.get(10, TimeUnit.SECONDS)).isTrue();
            assertThat(handled).containsExactly("first", "second");
        } finally {
            container.destroyForcibly();
        }
    }

    @Test
    void aProcessIsGoneOnceItEnded() throws Exception {
        final Process container = new ProcessBuilder("sleep", "60").start();
        final java.util.function.BooleanSupplier gone = gone(identity(container));
        assertThat(gone.getAsBoolean()).isFalse();
        container.destroy();
        container.waitFor(5, TimeUnit.SECONDS);
        assertThat(gone.getAsBoolean()).isTrue();
    }

    @Test
    void aProcessThatTookTheIdLaterIsNotTheContainer() throws Exception {
        final Process other = new ProcessBuilder("sleep", "60").start();
        try {
            assertThat(gone(new TaskPid(other.pid(), Instant.EPOCH)).getAsBoolean()).isTrue();
            assertThat(gone(identity(other)).getAsBoolean()).isFalse();
        } finally {
            other.destroyForcibly();
        }
    }

    @Test
    void anIdNoProcessHasIsGone() {
        assertThat(gone(new TaskPid(Long.MAX_VALUE, Instant.EPOCH)).getAsBoolean()).isTrue();
    }

    private static TaskPid identity(final Process process) {
        return new TaskPid(process.pid(), process.toHandle().info().startInstant().orElseThrow());
    }

    /** Whether a watcher told only the process, without its container, sees it ended. */
    private static java.util.function.BooleanSupplier gone(final TaskPid process) {
        return ShieldWatchCommand.ended(
                TaskEntry.given(
                        new Podman(new FakeCommandRunner()).processes().orElseThrow(),
                        process.pid(),
                        process.format()));
    }

    @Test
    void aWatcherOfTheEarlierRunEndsOnceTheTaskWasStartedAgain() {
        final RecordingRuntime runtime = running();
        final java.util.function.BooleanSupplier ended =
                ShieldWatchCommand.ended(watcherOf(runtime));
        assertThat(ended.getAsBoolean()).as("while its run goes on").isFalse();

        // Stopped and started again under the same name: another run, another process.
        runtime.containers().stop(CONTAINER);
        runtime.state().tasks.get(CONTAINER).pid = 4343;
        runtime.state().tasks.get(CONTAINER).started = Instant.parse("2026-06-01T00:00:00Z");
        runtime.containers().start(CONTAINER);

        assertThat(ended.getAsBoolean()).as("once the task runs another run").isTrue();
    }

    @Test
    void aWatcherStartedForARunThatWasAlreadyReplacedEndsAtItsFirstLook() {
        final RecordingRuntime runtime = running();
        final TaskEntry earlier = watcherOf(runtime);
        runtime.containers().stop(CONTAINER);
        runtime.state().tasks.get(CONTAINER).started = Instant.parse("2026-06-01T00:00:00Z");
        runtime.containers().start(CONTAINER);

        assertThat(ShieldWatchCommand.ended(earlier).getAsBoolean()).isTrue();
        assertThat(earlier.mark()).as("it is bound to no run").isEmpty();
        assertThat(earlier.inNetwork(List.of("true"))).as("nothing enters the new run").isEmpty();
    }

    @Test
    void aRuntimeThatDoesNotAnswerOnceEndsNoWatcher() {
        final RecordingRuntime runtime = running();
        final java.util.function.BooleanSupplier ended =
                ShieldWatchCommand.ended(watcherOf(runtime));
        runtime.state().refusing.put("markOf", "runtime is offline");

        assertThat(ended.getAsBoolean()).as("before the run was bound").isFalse();

        runtime.state().refusing.remove("markOf");
        assertThat(ended.getAsBoolean()).as("the run bound at the next look").isFalse();
        runtime.state().refusing.put("ask", "runtime is offline");
        assertThat(ended.getAsBoolean()).as("a bound run the runtime cannot answer for").isFalse();
    }

    private static final String CONTAINER = "porelo-uc-shell-1";

    /** A runtime whose task runs its first run, with the process the starter names. */
    private static RecordingRuntime running() {
        final RecordingRuntime runtime = new RecordingRuntime();
        final RecordingRuntime.Task task = new RecordingRuntime.Task(CONTAINER, "c0ffee");
        task.running = true;
        task.pid = 4242;
        task.started = Instant.parse("2026-01-01T00:00:00Z");
        runtime.state().tasks.put(CONTAINER, task);
        return runtime;
    }

    /** The run a watcher reads from its options, as its starter wrote them for the first run. */
    private static TaskEntry watcherOf(final RecordingRuntime runtime) {
        return TaskEntry.given(
                runtime.containers(),
                runtime.processes().orElseThrow(),
                CONTAINER,
                4242,
                "2026-01-01T00:00:00Z");
    }
}
