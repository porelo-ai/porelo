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
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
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
