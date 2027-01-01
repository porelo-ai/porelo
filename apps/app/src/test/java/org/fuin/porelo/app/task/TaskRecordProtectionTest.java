package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.taskstate.TaskProtection;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests that a task's record keeps how the task was held, past its removal and a later task of its
 * name. Harm: the work of a task without a gate reads as an ordinary task's once it is gone.
 */
class TaskRecordProtectionTest {

    private static final String TASK = "porelo-uc-fix";

    private static final TaskProtection NO_GATE = TaskProtection.of("standard", List.of("gate"));

    @TempDir Path dir;

    private PoreloPaths paths() {
        return new PoreloPaths(
                new XdgPaths(
                        dir.resolve("config"),
                        dir.resolve("data"),
                        dir.resolve("state"),
                        dir.resolve("run"),
                        dir),
                dir.resolve("bin"));
    }

    private void started(final TaskRunRecords records, final TaskProtection held) throws Exception {
        records.started(
                TASK,
                "uc",
                null,
                Map.of(),
                null,
                null,
                "default",
                null,
                null,
                TaskParts.ownWork(),
                null,
                held);
    }

    @Test
    void aTasksRecordSaysHowItWasHeldAfterItsRemovalAndALaterTaskOfItsName() throws Exception {
        final TaskRunRecords records =
                new TaskRunRecords(new PoreloContext(new FakeCommandRunner(), paths(), a -> 0));
        started(records, NO_GATE);

        records.removed(TASK);

        assertThat(records.since("uc", Instant.EPOCH).getFirst())
                .as("the removed task's record")
                .containsEntry("runtime", "standard")
                .containsEntry("lacks", List.of("gate"))
                .containsEntry("weaker", true);
        assertThat(TaskProtection.recorded(paths(), TASK)).isEqualTo(NO_GATE);

        java.nio.file.Files.createDirectories(paths().tasks().containerState(TASK));
        assertThat(TaskProtection.recorded(paths(), TASK))
                .as("a task of its name that has no record of its own")
                .isEqualTo(TaskProtection.UNKNOWN);

        started(records, TaskProtection.of("standard", List.of()));
        assertThat(TaskProtection.recorded(paths(), TASK).weaker()).as("the task of now").isFalse();
        assertThat(records.since("uc", Instant.EPOCH).getFirst())
                .as("the removed one's record stays as it was")
                .containsEntry("weaker", true);
    }

    // Harm: after a reboot a task reads as well protected as a removed one that had its name.
    @Test
    void aTaskWhoseRuntimeFolderIsGoneNeverTakesItsPredecessorsRecord() throws Exception {
        final TaskRunRecords records =
                new TaskRunRecords(new PoreloContext(new FakeCommandRunner(), paths(), a -> 0));
        started(records, TaskProtection.of("standard", List.of()));
        records.removed(TASK);
        assertThat(TaskProtection.recorded(paths(), TASK).weaker()).as("the removed one").isFalse();

        java.nio.file.Files.createDirectories(paths().tasks().taskRecord(TASK));

        assertThat(paths().tasks().containerState(TASK)).doesNotExist();
        assertThat(TaskProtection.recorded(paths(), TASK)).isEqualTo(TaskProtection.UNKNOWN);
    }

    @Test
    void aResumeKeepsHowItHoldsTheTaskNowAndARecordThatSaysNothingIsWeaker() throws Exception {
        final TaskRunRecords records =
                new TaskRunRecords(new PoreloContext(new FakeCommandRunner(), paths(), a -> 0));
        records.started(TASK, "uc", null, Map.of(), null, null, "default");
        assertThat(records.since("uc", Instant.EPOCH).getFirst())
                .as("nothing known")
                .containsEntry("weaker", true)
                .doesNotContainKeys("runtime", "lacks");

        records.heldAnew(TASK, TaskProtection.of("gvisor", List.of("security_label")));

        assertThat(records.since("uc", Instant.EPOCH).getFirst())
                .containsEntry("runtime", "gvisor")
                .containsEntry("lacks", List.of("security_label"))
                .containsEntry("weaker", false);
    }
}
