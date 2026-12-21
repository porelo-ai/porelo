package org.fuin.porelo.app.taskstate;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.task.TaskLaunch;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.container.RunAnswer;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.HelperPid;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The reaping of a task's helpers once it does not run: only a runtime that says the task ended has
 * them stopped. Harm guarded: helpers stopped, and the pid files that name them forgotten, while
 * the task's container may still run, so it runs without them and nothing stops them later.
 */
class OrphanReapingTest {

    private static final String CONTAINER = "porelo-uc-shell-1";

    private static final String ID = "a1b2c3d4e5f6";

    @TempDir private Path dir;

    private final RecordingRuntime runtime = new RecordingRuntime();

    private final List<Process> started = new ArrayList<>();

    @AfterEach
    void endWhatWasStarted() {
        started.forEach(Process::destroyForcibly);
    }

    private PoreloContext context() throws IOException {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final PoreloContext context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(settings -> runtime)
                        .recognizingTasks();
        Sidecar.recordId(context.paths().tasks().containerState(CONTAINER), ID);
        return context;
    }

    /** A running task whose runtime answers nothing about its run. */
    private void runningButUnanswered() {
        final RecordingRuntime.Task task = new RecordingRuntime.Task(CONTAINER, ID);
        task.running = true;
        runtime.state().tasks.put(CONTAINER, task);
        runtime.state().refusing.put("markOf", "the runtime does not answer");
    }

    /** Starts a helper and records it in the task's state, as a start does. */
    private Path helper(final PoreloContext context) throws IOException {
        final Process helper = new ProcessBuilder("sleep", "600").start();
        started.add(helper);
        final Path file = context.paths().tasks().containerState(CONTAINER).resolve("watch.pid");
        HelperPid.record(file, helper.toHandle());
        return file;
    }

    @Test
    void aTaskTheRuntimeCannotBeAskedAboutKeepsItsHelpers() throws IOException {
        final PoreloContext context = context();
        runningButUnanswered();
        final Path file = helper(context);

        assertThat(TaskRunner.of(context).reapOrphans(CONTAINER)).isEqualTo(RunAnswer.UNANSWERED);

        assertThat(started.getFirst().isAlive()).as("the helper is not stopped").isTrue();
        assertThat(file).as("its pid file is kept for a later stop").exists();
    }

    @Test
    void aLaunchsReapingOfATaskTheRuntimeCannotBeAskedAboutKeepsItsHelpers() throws IOException {
        final PoreloContext context = context();
        runningButUnanswered();
        final Path file = helper(context);

        assertThat(TaskLaunch.reapOrphans(context, CONTAINER)).isEqualTo(RunAnswer.UNANSWERED);

        assertThat(started.getFirst().isAlive()).as("the helper is not stopped").isTrue();
        assertThat(file).as("its pid file is kept for a later stop").exists();
    }

    @Test
    void theHelpersOfAStartThatMadeNoContainerAreStopped() throws Exception {
        final PoreloContext context = context();
        final Path file = helper(context);

        assertThat(TaskRunner.of(context).reapOrphans(CONTAINER)).isEqualTo(RunAnswer.ENDED);

        assertThat(started.getFirst().waitFor(10, TimeUnit.SECONDS))
                .as("a container that does not exist has ended: its helper is stopped")
                .isTrue();
        assertThat(Files.exists(file)).isFalse();
    }
}
