package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.HelperStandIn;
import org.fuin.porelo.app.LegacyTaskFixture;
import org.fuin.porelo.app.StoppingCommandRunner;
import org.fuin.porelo.app.TaskProcessFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.app.base.TaskHelpers;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.container.TaskPid;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Resuming a task: what is answered before anything starts, and the commands a resume starts. */
class TaskResumerTest {

    private static final String CONTAINER = "porelo-uc-shell-1";

    private static final String ID = "a1b2c3d4e5f6";

    private final StoppingCommandRunner runner = new StoppingCommandRunner();

    @TempDir Path dir;

    /** A task of project {@code uc} in the given runtime state, recorded as a start records it. */
    private PoreloContext task(final String state) throws Exception {
        return task(state, org.fuin.porelo.runtime.TestRuntimes.HOLDING);
    }

    /** As {@link #task(String)}, its network block probed by the given probe. */
    private PoreloContext task(
            final String state, final org.fuin.porelo.runtime.container.TaskNetwork network)
            throws Exception {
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
        runner.answering("ps", CONTAINER + "\t" + state + "\t\t\tuc\tguarded\t\t\t" + ID + "\n");
        runner.answering("{{.Id}}", ID);
        final PoreloContext context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.probing(network))
                        .recognizingTasks();
        Sidecar.recordId(context.paths().tasks().containerState(CONTAINER), ID);
        LegacyTaskFixture.record(context, CONTAINER, "uc", ID);
        Files.copy(
                context.paths().tasks().taskRecord(CONTAINER).resolve("sidecar.json"),
                context.paths().tasks().containerState(CONTAINER).resolve("sidecar.json"));
        return context;
    }

    @Test
    void aNameOfNoTaskIsRefused() throws Exception {
        final PoreloContext context = task("Exited (0)");

        assertThat(new TaskResumer(context).resume("shell").outcome())
                .isEqualTo(TaskControl.Outcome.NOT_A_TASK);
    }

    @Test
    void aTaskWhoseContainerIsGoneHasNothingToResume() throws Exception {
        final PoreloContext context = task("Exited (0)");
        runner.answering("{{.Id}}", "");

        assertThat(new TaskResumer(context).resume(CONTAINER).outcome())
                .isEqualTo(TaskControl.Outcome.NO_CONTAINER);
    }

    @Test
    void aRunningTaskIsNotStartedTwice() throws Exception {
        final PoreloContext context = task("Up 4 minutes");
        final int asked = runner.lines().size();

        assertThat(new TaskResumer(context).resume(CONTAINER).outcome())
                .isEqualTo(TaskControl.Outcome.ALREADY_RUNNING);
        assertThat(runner.lines().subList(asked, runner.lines().size()))
                .as("no container start")
                .noneMatch(line -> line.contains("podman start"));
    }

    @Test
    void aRunningTaskIsProbedBeforeItIsHandedBackAndStoppedWhereItsBlockDoesNotHold()
            throws Exception {
        final List<String> probed = new java.util.ArrayList<>();
        final PoreloContext context =
                task(
                        "Up 4 minutes",
                        (container, target, listening) -> {
                            probed.add(container);
                            return new org.fuin.porelo.runtime.container.ProbeResult.Open(
                                    "169.254.1.2:41234");
                        });
        final int asked = runner.lines().size();

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(probed).containsExactly(CONTAINER);
        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.BLOCK_OPEN);
        assertThat(resumed.problems()).anyMatch(line -> line.contains("169.254.1.2:41234"));
        assertThat(runner.lines().subList(asked, runner.lines().size()))
                .as("stopped, never removed")
                .anyMatch(line -> line.contains("podman stop"))
                .noneMatch(line -> line.contains("podman rm"));
    }

    @Test
    void aResumedTaskIsProbedAsAStartIsAndHandedBackWhenItsBlockHolds() throws Exception {
        final List<String> probed = new java.util.ArrayList<>();
        final PoreloContext context =
                task(
                        "Exited (0)",
                        (container, target, listening) -> {
                            probed.add(container);
                            return new org.fuin.porelo.runtime.container.ProbeResult.Holds();
                        });

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(probed).as("outcome %s", resumed.outcome()).containsExactly(CONTAINER);
        assertThat(resumed.outcome())
                .isIn(TaskControl.Outcome.RESUMED, TaskControl.Outcome.NO_HELPERS_RECORDED);
    }

    @Test
    void aResumedTaskWhoseProbeShowsNothingIsStoppedAndRefusedAsUnreadable() throws Exception {
        final PoreloContext context =
                task(
                        "Exited (0)",
                        (container, target, listening) ->
                                new org.fuin.porelo.runtime.container.ProbeResult.Unreadable(
                                        "the probe did not end within 6 seconds"));
        final int asked = runner.lines().size();

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.BLOCK_UNREADABLE);
        assertThat(runner.lines().subList(asked, runner.lines().size()))
                .anyMatch(line -> line.contains("podman stop"))
                .noneMatch(line -> line.contains("podman rm"));
    }

    @Test
    void anAgentsSessionMadeAnewInARunningTaskIsProbedFirst() throws Exception {
        final List<String> probed = new java.util.ArrayList<>();
        final PoreloContext context =
                task(
                        "Up 4 minutes",
                        (container, target, listening) -> {
                            probed.add(container);
                            return new org.fuin.porelo.runtime.container.ProbeResult.Open(
                                    "169.254.1.2:41234");
                        });

        final TaskResumer.SessionRefusal refused =
                new TaskResumer(context).sessionRefused(CONTAINER);

        assertThat(probed).containsExactly(CONTAINER);
        assertThat(refused).isNotNull();
        assertThat(refused.lines()).anyMatch(line -> line.contains("does not hold"));
        assertThat(refused.stopped()).isTrue();
        assertThat(runner.lines()).anyMatch(line -> line.contains("podman stop"));
    }

    @Test
    void aSessionInARunningTaskWhoseProbeShowedNothingIsRefusedAndTheTaskKeepsRunning()
            throws Exception {
        // A session already at work there is not killed by a probe that could not read.
        final PoreloContext context = task("Up 4 minutes", UNREADABLE);
        final int asked = runner.lines().size();

        final TaskResumer.SessionRefusal refused =
                new TaskResumer(context).sessionRefused(CONTAINER);

        assertThat(refused).as("no new session").isNotNull();
        assertThat(refused.stopped()).isFalse();
        assertThat(refused.lines()).anyMatch(line -> line.contains("did not end within"));
        assertThat(runner.lines().subList(asked, runner.lines().size()))
                .as("neither its container nor a helper is stopped")
                .noneMatch(line -> line.contains("podman stop") || line.contains("podman kill"));
    }

    @Test
    void aRunningTaskWhoseProbeShowedNothingIsNotHandedBackAndKeepsRunning() throws Exception {
        final PoreloContext context = task("Up 4 minutes", UNREADABLE);
        final int asked = runner.lines().size();

        final TaskControl.Resumed resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.BLOCK_UNREADABLE_KEPT);
        assertThat(runner.lines().subList(asked, runner.lines().size()))
                .noneMatch(line -> line.contains("podman stop") || line.contains("podman kill"));
    }

    /** A probe that could not read anything. */
    private static final org.fuin.porelo.runtime.container.TaskNetwork UNREADABLE =
            (container, target, listening) ->
                    new org.fuin.porelo.runtime.container.ProbeResult.Unreadable(
                            "the probe did not end within 6 seconds");

    @Test
    void aTaskARestartTookAndNothingSavedIsSaidSo() throws Exception {
        final PoreloContext context = task("Exited (0)");
        TaskRecordArchive.deleteTree(context.paths().tasks().containerState(CONTAINER));

        assertThat(new TaskResumer(context).resume(CONTAINER).outcome())
                .isEqualTo(TaskControl.Outcome.PREDATES_RESTART);
    }

    @Test
    void theContainerIdentityReplacesThePidAndItsStartInstantTogether() {
        final TaskPid process = new TaskPid(42, java.time.Instant.EPOCH.plusNanos(123456789));
        assertThat(
                        TaskResumer.withPid(
                                List.of(
                                        "watch",
                                        "--pid",
                                        "11",
                                        "--pid-started",
                                        "old",
                                        "--log",
                                        "x"),
                                "--pid",
                                process))
                .containsExactly(
                        "watch", "--pid", "42", "--pid-started", process.format(), "--log", "x");
        final List<String> relay =
                List.of(
                        "wrapper",
                        "--target",
                        "11",
                        "relay",
                        "--bind-in",
                        "11",
                        "--pid-started",
                        "old");
        assertThat(
                        TaskResumer.withPid(
                                TaskResumer.withPid(relay, "--target", process),
                                "--bind-in",
                                process))
                .containsExactly(
                        "wrapper",
                        "--target",
                        "42",
                        "relay",
                        "--bind-in",
                        "42",
                        "--pid-started",
                        process.format());
        assertThatThrownBy(
                        () ->
                                TaskResumer.withPid(
                                        List.of("watch", "--pid", "11"), "--pid", process))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("fresh start");
    }

    @Test
    void recordedNamespaceHelpersWithoutAStartInstantRequireAFreshStart() throws Exception {
        final PoreloContext context = task("Exited (0)");
        final Path state = context.paths().tasks().containerState(CONTAINER);
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "watcher",
                                        List.of("unused", "--pid", "11"),
                                        Map.of(),
                                        TaskHelpers.AFTER)))
                .writeTo(state);
        final int before = runner.lines().size();

        final var resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.HELPERS_INCOMPLETE);
        assertThat(resumed.problems()).anyMatch(problem -> problem.contains("fresh start"));
        assertThat(runner.lines().subList(before, runner.lines().size()))
                .noneMatch(line -> line.contains("podman start"));
    }

    @Test
    void aSavedNamespaceHelperWithoutAStartInstantIsRefusedBeforeAnythingIsPutBack()
            throws Exception {
        // A restart emptied the runtime directory: the refusal comes before the saved files and
        // tokens are put back, so a task that cannot come back is left as the restart left it.
        final PoreloContext context = task("Exited (0)");
        final Path state = context.paths().tasks().containerState(CONTAINER);
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "watcher",
                                        List.of("unused", "--pid", "11"),
                                        Map.of(),
                                        TaskHelpers.AFTER)))
                .writeTo(state);
        new org.fuin.porelo.app.model.TaskState(context).save(CONTAINER);
        TaskRecordArchive.deleteTree(state);
        final int before = runner.lines().size();

        final var resumed = new TaskResumer(context).resume(CONTAINER);

        assertThat(resumed.outcome()).isEqualTo(TaskControl.Outcome.HELPERS_INCOMPLETE);
        assertThat(resumed.problems()).anyMatch(problem -> problem.contains("fresh start"));
        assertThat(state).as("nothing of the saved state was put back").doesNotExist();
        assertThat(runner.lines().subList(before, runner.lines().size()))
                .noneMatch(line -> line.contains("podman start"));
    }

    @Test
    void aResumeRefusesAReusedPidBeforeStartingAnyNamespaceHelper() throws Exception {
        resumedHelpers(false);
    }

    @Test
    void aResumeUsesOneIdentityForAllNamespaceHelpers() throws Exception {
        resumedHelpers(true);
    }

    private void resumedHelpers(final boolean holding) throws Exception {
        final PoreloContext base = task("Exited (0)");
        final var processes =
                new TaskProcessFixture(new TaskPid(4242, java.time.Instant.EPOCH), () -> holding);
        final PoreloContext context = processes.on(base);
        final Path state = context.paths().tasks().containerState(CONTAINER);
        final Path helpers = dir.resolve("helpers");
        final Path standIn = HelperStandIn.write(helpers, true);
        final List<TaskHelpers.Helper> recorded = new java.util.ArrayList<>();
        for (final String name : List.of("watcher", "relay", "repository-relay")) {
            recorded.add(
                    new TaskHelpers.Helper(
                            name,
                            List.of(
                                    standIn.toString(),
                                    "--pid",
                                    "11",
                                    "--target",
                                    "11",
                                    "--bind-in",
                                    "11",
                                    "--pid-started",
                                    "old",
                                    "--pid-file",
                                    state.resolve(name + ".pid").toString()),
                            Map.of(),
                            TaskHelpers.AFTER));
        }
        new TaskHelpers(recorded).writeTo(state);
        try {
            final var resumed = new TaskResumer(context).resume(CONTAINER);

            assertThat(resumed.outcome())
                    .as("%s", resumed.problems())
                    .isEqualTo(
                            holding
                                    ? TaskControl.Outcome.RESUMED
                                    : TaskControl.Outcome.HELPERS_INCOMPLETE);
            assertThat(HelperStandIn.started(helpers)).isEqualTo(holding ? 3 : 0);
            assertThat(processes.calls)
                    .containsExactly("processOf " + CONTAINER, "holds", "holds", "holds");
            if (!holding) {
                assertThat(resumed.problems()).anyMatch(problem -> problem.contains("no longer"));
            }
        } finally {
            HelperStandIn.stop(helpers);
        }
    }

    @Test
    void aTokenIsLostOnlyWhereASavedHelperNeedsIt() {
        final TaskHelpers gated =
                new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        "gate",
                                        List.of("echo", "marker"),
                                        Map.of(),
                                        TaskHelpers.AFTER)));

        assertThat(TaskResumer.tokensLost(gated, new TaskSecrets.Tokens(null, null))).isTrue();
        assertThat(TaskResumer.tokensLost(gated, new TaskSecrets.Tokens("marker", null))).isFalse();
        assertThat(
                        TaskResumer.tokensLost(
                                new TaskHelpers(List.of()), new TaskSecrets.Tokens(null, null)))
                .isFalse();
    }
}
