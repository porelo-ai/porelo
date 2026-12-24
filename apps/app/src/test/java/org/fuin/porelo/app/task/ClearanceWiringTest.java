package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.HelperStandIn;
import org.fuin.porelo.app.TaskProcessFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloBinary;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.runtime.container.TaskPid;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ClearanceWiringTest {

    @TempDir Path dir;

    @Test
    void aWatcherNeverStartsForAReusedPid() throws Exception {
        watcherStarts(false);
    }

    @Test
    void aWatcherReceivesTheIdentityTakenAtStart() throws Exception {
        watcherStarts(true);
    }

    @Test
    void aRuntimeThatCannotBeAskedRefusesTheStartRatherThanGoOnWithoutAWatcher() throws Exception {
        final String container = "porelo-uc-example";
        final RecordingRuntime runtime = new RecordingRuntime();
        final RecordingRuntime.Task task = new RecordingRuntime.Task(container, "a".repeat(64));
        task.running = true;
        runtime.state().tasks.put(container, task);
        runtime.state().refusing.put("markOf", "runtime is offline");
        final var paths =
                new PoreloPaths(
                        XdgPaths.of(org.fuin.porelo.app.TaskProcessFixture.inside(dir)::apply, dir),
                        dir.resolve("bin"));
        final var context =
                new PoreloContext(new FakeCommandRunner(), paths, args -> 0)
                        .withRuntimes(settings -> runtime);
        final List<List<String>> recorded = new ArrayList<>();
        final List<List<String>> started = new ArrayList<>();
        final var wiring =
                new ClearanceWiring(
                        context,
                        (name, command, environment, phase) -> recorded.add(command),
                        "example",
                        "deny",
                        builder -> {
                            started.add(builder.command());
                            throw new java.io.IOException("no watcher may start");
                        });
        final var err = new StringWriter();

        final boolean went =
                wiring.startClearance(
                        TaskRunner.of(context),
                        project(),
                        container,
                        new PrintWriter(java.io.Writer.nullWriter()),
                        new PrintWriter(err, true));

        assertThat(went).as("%s", err).isFalse();
        assertThat(err.toString())
                .contains("could not be asked of the runtime")
                .contains("runtime is offline")
                .doesNotContain("reports no process");
        assertThat(started).isEmpty();
        assertThat(recorded).isEmpty();
    }

    @Test
    void aRuntimeWithoutTheProcessRoleRefusesTheWatcherBeforeAnythingIsAskedOrStarted()
            throws Exception {
        final String container = "porelo-uc-example";
        final org.fuin.porelo.runtime.recording.LackingRuntime runtime =
                org.fuin.porelo.runtime.recording.LackingRuntime.withoutProcesses();
        final RecordingRuntime.Task task = new RecordingRuntime.Task(container, "a".repeat(64));
        task.running = true;
        runtime.state().tasks.put(container, task);
        final var paths =
                new PoreloPaths(
                        XdgPaths.of(org.fuin.porelo.app.TaskProcessFixture.inside(dir)::apply, dir),
                        dir.resolve("bin"));
        final var context =
                new PoreloContext(new FakeCommandRunner(), paths, args -> 0)
                        .withRuntimes(settings -> runtime);
        final List<List<String>> recorded = new ArrayList<>();
        final List<List<String>> started = new ArrayList<>();
        final var wiring =
                new ClearanceWiring(
                        context,
                        (name, command, environment, phase) -> recorded.add(command),
                        "example",
                        "deny",
                        builder -> {
                            started.add(builder.command());
                            throw new java.io.IOException("no watcher may start");
                        });
        final var err = new StringWriter();

        final boolean went =
                wiring.startClearance(
                        TaskRunner.of(context),
                        project(),
                        container,
                        new PrintWriter(java.io.Writer.nullWriter()),
                        new PrintWriter(err, true));

        assertThat(went).as("the start fails, never goes on without a watcher: %s", err).isFalse();
        assertThat(err.toString())
                .isEqualTo(
                        "porelo: no clearance watcher was started, since a clearance watcher needs"
                                + " the container runtime's process role, which this machine's"
                                + " runtime does not have: its tasks do not run as processes of"
                                + " this machine\n");
        assertThat(started).as("no watcher").isEmpty();
        assertThat(recorded).as("nothing recorded").isEmpty();
        assertThat(runtime.state().asked).as("nothing asked of the runtime").isEmpty();
        assertThat(paths.tasks().containerState(container))
                .as("no lock or file in the task's state")
                .doesNotExist();
    }

    private static org.fuin.porelo.core.project.Project project() throws Exception {
        return ProjectReader.read(
                new StringReader(
                        """
                        project:
                          name: uc
                          security_class: guarded
                        image:
                          from: ubuntu:24.04
                        """),
                "test");
    }

    private void watcherStarts(final boolean holding) throws Exception {
        final TaskPid process = new TaskPid(4242, Instant.EPOCH.plusNanos(123456789));
        final var processes = new TaskProcessFixture(process, () -> holding);
        final String container = "porelo-uc-example";
        final RecordingRuntime runtime = new RecordingRuntime();
        final RecordingRuntime.Task task = new RecordingRuntime.Task(container, "a".repeat(64));
        task.running = true;
        task.pid = process.pid();
        task.started = process.started();
        runtime.state().tasks.put(container, task);
        // Every directory in the test's own: the defaults would be this account's real ones.
        final var paths =
                new PoreloPaths(
                        XdgPaths.of(org.fuin.porelo.app.TaskProcessFixture.inside(dir)::apply, dir),
                        dir.resolve("bin"));
        final var context =
                processes.on(
                        new PoreloContext(new FakeCommandRunner(), paths, args -> 0)
                                .withRuntimes(settings -> runtime));
        final Path state = Files.createDirectories(paths.tasks().containerState(container));
        final Path helpers = dir.resolve("helpers");
        final Path standIn = HelperStandIn.write(helpers, true);
        final String script = Files.readString(standIn);
        Files.writeString(
                standIn,
                """
                #!/bin/sh
                for arg do
                  if [ "$previous" = --socket ]; then touch "$arg"; fi
                  previous=$arg
                done
                """
                        + script.substring(script.indexOf('\n') + 1));
        final List<List<String>> recorded = new ArrayList<>();
        final var wiring =
                new ClearanceWiring(
                        context,
                        (name, command, environment, phase) -> recorded.add(command),
                        "example",
                        "deny",
                        builder -> {
                            assertThat(builder.environment())
                                    .containsEntry("OTEL_SERVICE_NAME", "porelo-clearance");
                            return builder.start();
                        });
        final var project =
                ProjectReader.read(
                        new StringReader(
                                """
                                project:
                                  name: uc
                                  security_class: guarded
                                image:
                                  from: ubuntu:24.04
                                """),
                        "test");
        final var err = new StringWriter();
        final String before = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, standIn.toString());
        try {
            assertThat(
                            wiring.startClearance(
                                    TaskRunner.of(context),
                                    project,
                                    container,
                                    new PrintWriter(java.io.Writer.nullWriter()),
                                    new PrintWriter(err, true)))
                    .as("%s", err)
                    .isEqualTo(holding);
            assertThat(HelperStandIn.started(helpers)).isEqualTo(holding ? 1 : 0);
            assertThat(processes.calls).containsExactly("markOf " + container, "ask");
            if (holding) {
                assertThat(recorded).hasSize(1);
                assertThat(recorded.getFirst())
                        .containsSequence("--pid", "4242", "--pid-started", process.format());
            } else {
                assertThat(recorded).isEmpty();
                assertThat(err.toString()).contains("no longer");
                assertThat(state.resolve("watcher.pid")).doesNotExist();
            }
        } finally {
            if (before == null) {
                System.clearProperty(PoreloBinary.NAMED);
            } else {
                System.setProperty(PoreloBinary.NAMED, before);
            }
            HelperStandIn.stop(helpers);
        }
    }
}
