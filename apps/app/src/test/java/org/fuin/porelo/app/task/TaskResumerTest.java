package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.LegacyTaskFixture;
import org.fuin.porelo.app.StoppingCommandRunner;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.app.base.TaskHelpers;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.core.config.XdgPaths;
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
    void theContainerPidReplacesOnlyTheValueAfterItsOption() {
        assertThat(TaskResumer.withPid(List.of("watch", "--pid", "11", "--log", "x"), "--pid", 42))
                .containsExactly("watch", "--pid", "42", "--log", "x");
        assertThat(TaskResumer.withPid(List.of("relay", "--pid"), "--pid", 42))
                .as("an option with no value after it is left")
                .containsExactly("relay", "--pid");
        assertThat(TaskResumer.withPid(List.of("relay"), "--target", 42)).containsExactly("relay");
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
