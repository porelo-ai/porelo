package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

/** A task's start waits for a change of its clearance mode, under the same lock. */
@ExtendWith(OwnPorelo.class)
class ClearanceWiringLockTest {

    private static final String CONTAINER = "porelo-demo-shell-1";

    @Test
    void aStartWaitsForAChangeOfTheModeAndNeverMakesARemovedTaskAgain(@TempDir Path dir)
            throws Exception {
        final RecordingRuntime runtime = new RecordingRuntime();
        final RecordingRuntime.Task task = new RecordingRuntime.Task(CONTAINER, "a".repeat(64));
        task.running = true;
        runtime.state().tasks.put(CONTAINER, task);
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final PoreloContext context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                command -> 0)
                        .withRuntimes(settings -> runtime)
                        .withLimits(LimitFactors.parse("machines=0.1,polling=0.1"));
        final Path state = context.paths().tasks().containerState(CONTAINER);
        Files.createDirectories(state);
        Sidecar.recordId(state, "a".repeat(64));
        final List<String> recorded = new CopyOnWriteArrayList<>();
        final ClearanceWiring wiring =
                new ClearanceWiring(
                        context,
                        (name, command, environment, phase) -> recorded.add(name),
                        "shell-1",
                        "prompt",
                        ProcessBuilder::start);
        final Project project =
                Project.builder()
                        .name("demo")
                        .description("a project")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("ubuntu:24.04")
                        .imageSnippet(null)
                        .packageSources(Project.DEFAULT_PACKAGE_SOURCES)
                        .build();
        final CountDownLatch started = new CountDownLatch(1);
        try (var threads = Executors.newSingleThreadExecutor()) {
            final var pending =
                    FileLocks.holding(
                            state.resolve(ClearanceWiring.LOCK),
                            () -> {
                                final var start =
                                        threads.submit(
                                                () -> {
                                                    started.countDown();
                                                    return wiring.startClearance(
                                                            TaskRunner.of(context),
                                                            project,
                                                            CONTAINER,
                                                            new PrintWriter(new StringWriter()),
                                                            new PrintWriter(new StringWriter()));
                                                });
                                try {
                                    assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
                                } catch (InterruptedException ex) {
                                    Thread.currentThread().interrupt();
                                    throw new java.io.IOException(
                                            "the waiting start was interrupted", ex);
                                }
                                assertThatThrownBy(() -> start.get(200, TimeUnit.MILLISECONDS))
                                        .isInstanceOf(java.util.concurrent.TimeoutException.class);
                                assertThat(state.resolve("clearance.log"))
                                        .as("no watcher started while a change holds the lock")
                                        .doesNotExist();
                                // Removed while the start waits, as a task's removal does.
                                try (var files = Files.walk(state)) {
                                    for (final Path each :
                                            files.sorted(java.util.Comparator.reverseOrder())
                                                    .toList()) {
                                        Files.delete(each);
                                    }
                                }
                                return start;
                            });

            assertThat(pending.get(15, TimeUnit.SECONDS)).isFalse();
        }
        assertThat(state).as("the removed task is not made again").doesNotExist();
        assertThat(recorded).isEmpty();
    }
}
