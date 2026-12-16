package org.fuin.porelo.app.taskstate;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.messaging.AgentWake;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.TaskState;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.app.task.TaskLaunch;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A task is what Porelo recorded, never what is named like one (2026-10-04). */
class RecognizedTasksTest {

    @TempDir private Path dir;

    @Test
    void everyContextACommandOrTheDaemonBuildsRecognizesTasksByTheirRecord() {
        assertThat(PoreloContext.real().recognizesTasks()).isTrue();
    }

    @Test
    void aForeignContainerNamedAndLabelledLikeATaskIsNoTaskAndGetsNothing() throws IOException {
        final FakeCommandRunner runner = new FakeCommandRunner();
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
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .recognizingTasks();
        Sidecar.recordId(context.paths().tasks().containerState("porelo-p-real"), "a1b2c3d4e5f6");
        runner.answering(
                "ps",
                "porelo-p-real\tUp 1 minute\t\t\tp\tguarded\t\t\ta1b2c3d4e5f6\n"
                        + "porelo-p-forged\tUp 1 minute\t\t\tp\tguarded\t\t\t0f0f0f0f0f0f\n");

        assertThat(new TaskInventory(TaskInventory.Parts.of(context)).tasks())
                .extracting(TaskInventory.Task::name)
                .containsExactly("porelo-p-real");
        assertThat(new AgentWake(context).wake("porelo-p-forged")).isFalse();
        assertThat(context.sessions().screen("porelo-p-forged", 5, false).live()).isFalse();
        assertThat(runner.invocations())
                .noneMatch(command -> command.arguments().contains("porelo-p-forged"));
    }

    @Test
    void stoppingOrRemovingANameWhoseRecordIsGoneAnswersThatItIsNoTaskRatherThanFailing()
            throws IOException {

        // A task removed, then stopped or removed again by a client that still showed it: the
        // daemon answered Failed and the command wrote a stack trace, where the outcome promises
        // NOT_A_TASK.
        final FakeCommandRunner runner = new FakeCommandRunner();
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
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .recognizingTasks();
        final TaskControl control = new TaskControl(context);

        assertThat(control.stop("porelo-p-gone").outcome())
                .isEqualTo(TaskControl.Outcome.NOT_A_TASK);
        assertThat(control.remove("porelo-p-gone", false, true).outcome())
                .isEqualTo(TaskControl.Outcome.NOT_A_TASK);
        assertThat(runner.invocations())
                .as("and nothing is done to a container of that name")
                .noneMatch(command -> command.arguments().contains("porelo-p-gone"));
    }

    @Test
    void aTaskCreatedAndNeverStartedCanStillBeRemovedAfterARebootEmptiedItsRuntimeDirectory()
            throws IOException {

        // A start the hook refused leaves the container created and never started, and saves
        // nothing: with the runtime directory gone, it was no task, and 'task remove' answered
        // NOT_A_TASK for a container that kept the name taken.
        final FakeCommandRunner runner = new FakeCommandRunner();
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
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .recognizingTasks();
        new TaskRunner(runner, context.paths(), new org.fuin.porelo.runtime.Podman(runner))
                .recordCreated("porelo-p-new", "a1b2c3d4e5f6");
        final Path runtime = context.paths().tasks().containerState("porelo-p-new");
        java.nio.file.Files.delete(runtime.resolve(Sidecar.RECORDED_ID));
        java.nio.file.Files.delete(runtime);
        runner.answering(
                "ps",
                "porelo-p-new\tCreated\t-62135596800\t-62135596800\tp\tguarded\t\t\ta1b2c3d4e5f6\n");

        assertThat(new TaskInventory(TaskInventory.Parts.of(context)).tasks())
                .extracting(TaskInventory.Task::name)
                .containsExactly("porelo-p-new");
        assertThat(new TaskControl(context).remove("porelo-p-new", false, true).outcome())
                .isNotEqualTo(TaskControl.Outcome.NOT_A_TASK);
        assertThat(runner.lines())
                .as("removed by the id it was created with")
                .anyMatch(line -> line.contains(" rm ") && line.contains("a1b2c3d4e5f6"));
    }

    @Test
    void aStartIsToldTheIdItCreatedEvenWhenItsRecordCannotBeWritten() throws IOException {

        // Told only once both copies were written, a start whose durable record failed held no id
        // of its own, took its own container for another start's and cleaned up nothing of it.
        final FakeCommandRunner runner = new FakeCommandRunner();
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final PoreloPaths paths = new PoreloPaths(xdg, dir.resolve("bin"));
        final Path durable = paths.tasks().taskRecord("porelo-p-full");
        java.nio.file.Files.createDirectories(durable.getParent());
        // Where the durable record's directory goes, a file: as a full filesystem, its write fails.
        java.nio.file.Files.writeString(durable, "");
        final TaskRunner tasks =
                new TaskRunner(runner, paths, new org.fuin.porelo.runtime.Podman(runner));
        final java.util.concurrent.atomic.AtomicReference<String> told =
                new java.util.concurrent.atomic.AtomicReference<>();
        tasks.onCreated(told::set);

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> tasks.recordCreated("porelo-p-full", "a1b2c3d4e5f6"))
                .as("the durable record cannot be written")
                .isInstanceOf(IOException.class);
        assertThat(told.get())
                .as("and the start still holds the id it made")
                .isEqualTo("a1b2c3d4e5f6");
    }

    @Test
    void aStartIsToldNoIdPodmanNeverGaveBack() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final TaskRunner tasks =
                new TaskRunner(
                        new FakeCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        new org.fuin.porelo.runtime.Podman(new FakeCommandRunner()));
        final java.util.concurrent.atomic.AtomicReference<String> told =
                new java.util.concurrent.atomic.AtomicReference<>();
        tasks.onCreated(told::set);

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> tasks.recordCreated("porelo-p-none", "Error: no such image"))
                .isInstanceOf(IOException.class);
        assertThat(told.get()).as("what is no id is never taken for one").isNull();
    }

    @Test
    void aTaskARebootStoppedIsStillRecognizedByItsSavedRecord() throws IOException {

        // A reboot empties the runtime directory, where the id was first written: found by the
        // suite on 2026-10-04, a restarted task was no task any more.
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
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .recognizingTasks();
        final Path runtime = context.paths().tasks().containerState("porelo-p-kept");
        Sidecar.recordId(runtime, "a1b2c3d4e5f6");
        new TaskState(context).save("porelo-p-kept");
        java.nio.file.Files.delete(runtime.resolve(Sidecar.RECORDED_ID));

        assertThat(context.recordedId("porelo-p-kept")).isEqualTo("a1b2c3d4e5f6");
    }

    @Test
    void aTaskThatReadItsProjectEndsWithoutFailingOnceItsRemovalTookItsRecord() {

        // A prompted task reading every repository is removed at its end, and the reaping after
        // that asked podman by name for a task with no record left, so a run that went well
        // answered 70, "no task Porelo made".
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final FakeCommandRunner runner = new FakeCommandRunner();
        final PoreloContext context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .recognizingTasks();

        org.assertj.core.api.Assertions.assertThatCode(
                        () -> TaskLaunch.reapOrphans(context, "porelo-foo-project_all"))
                .as("a removed task's reaping asks podman nothing by its name")
                .doesNotThrowAnyException();
        assertThat(runner.invocations())
                .as("and nothing is done to a container of that name")
                .noneMatch(command -> command.arguments().contains("porelo-foo-project_all"));
    }
}
