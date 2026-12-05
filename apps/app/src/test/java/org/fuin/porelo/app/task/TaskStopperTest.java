package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.app.LegacyTaskFixture;
import org.fuin.porelo.app.StoppingCommandRunner;
import org.fuin.porelo.app.base.Mailbox;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.app.base.TaskReservations;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.messaging.MessageRecord;
import org.fuin.porelo.app.model.TaskState;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Stopping and removing a task: what is refused before anything is touched, and what a removal
 * leaves when its record cannot be kept. That a {@code hosts} set on {@link TaskControl} after its
 * construction is the one a removal tells is {@code
 * TaskStopSurvivorsTest.aRemovalEndsTheHostsRecordWithoutTheVault}.
 */
class TaskStopperTest {

    private static final String CONTAINER = "porelo-uc-shell-1";

    private static final String ID = "a1b2c3d4e5f6";

    private final StoppingCommandRunner runner = new StoppingCommandRunner();

    @TempDir Path dir;

    /** A running task of project {@code uc}, recorded as a start records it. */
    private PoreloContext running() throws Exception {
        return running(false);
    }

    /** As {@link #running()}, its name reserved and its container recorded as a start does. */
    private PoreloContext running(final boolean reserved) throws Exception {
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
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                        .recognizingTasks();
        final TaskReservations.Lease claim =
                reserved
                        ? new TaskReservations(context).reserve("uc", "shell-1", CONTAINER, "first")
                        : null;
        runner.answering("ps", CONTAINER + "\tUp 4 minutes\t\t\tuc\tguarded\t\t\t" + ID + "\n");
        Sidecar.recordId(context.paths().tasks().containerState(CONTAINER), ID);
        LegacyTaskFixture.record(context, CONTAINER, "uc", ID);
        Files.copy(
                context.paths().tasks().taskRecord(CONTAINER).resolve("sidecar.json"),
                context.paths().tasks().containerState(CONTAINER).resolve("sidecar.json"));
        if (claim != null) {
            claim.created(ID);
            claim.close();
        }
        new TaskState(context).save(CONTAINER);
        return context;
    }

    private TaskStopper stopper(final PoreloContext context) {
        return new TaskStopper(context, HostPerson::new);
    }

    @Test
    void aNameOfNoTaskIsRefusedAndTheRuntimeIsNotAsked() throws Exception {
        final PoreloContext context = running();
        final TaskStopper stopper = stopper(context);
        final int asked = runner.lines().size();

        assertThat(stopper.stop("shell").outcome()).isEqualTo(TaskControl.Outcome.NOT_A_TASK);
        assertThat(stopper.remove("shell", false, true).outcome())
                .isEqualTo(TaskControl.Outcome.NOT_A_TASK);

        final int refused = runner.lines().size();
        assertThat(runner.lines().subList(asked, refused))
                .noneMatch(line -> line.contains("podman"));
        stopper.stop(CONTAINER);
        assertThat(runner.lines().subList(refused, runner.lines().size()))
                .as("the same stopper asks the runtime of a task, so the check above sees it")
                .anyMatch(line -> line.contains("podman"));
    }

    @Test
    void aRunningTaskIsNotRemovedAsASideEffect() throws Exception {
        final PoreloContext context = running();
        final int asked = runner.lines().size();

        final TaskControl.Stopped refused = stopper(context).remove(CONTAINER, false, false);

        assertThat(refused.outcome()).isEqualTo(TaskControl.Outcome.STILL_RUNNING);
        assertThat(refused.removed()).isFalse();
        assertThat(runner.lines().subList(asked, runner.lines().size()))
                .as("nothing stopped and nothing removed")
                .noneMatch(line -> line.contains("podman stop") || line.contains("podman rm"));
        assertThat(context.paths().tasks().containerState(CONTAINER)).isDirectory();
    }

    @Test
    void whatComesFirstIsDoneOnlyByTheStopThatStopsItRunning() throws Exception {
        final PoreloContext context = running();
        final AtomicInteger first = new AtomicInteger();

        final TaskControl.Stopped stopped =
                stopper(context).stopRunning(CONTAINER, first::incrementAndGet);
        final TaskControl.Stopped again =
                stopper(context).stopRunning(CONTAINER, first::incrementAndGet);

        assertThat(stopped.outcome()).isEqualTo(TaskControl.Outcome.STOPPED);
        assertThat(again.outcome())
                .as("stopping a stopped task is done, not an error")
                .isEqualTo(TaskControl.Outcome.STOPPED);
        assertThat(first).as("once, by the stop that found it running").hasValue(1);
    }

    @Test
    void aRemovalWhoseRecordCannotBeKeptLeavesTheTaskAsItWas() throws Exception {
        final PoreloContext context = running(true);
        runner.answering("ps", CONTAINER + "\tExited (0)\t\t\tuc\tguarded\t\t\t" + ID + "\n");
        runner.answering("{{.Names}}", CONTAINER + "\n");
        final Mailbox mailbox = new Mailbox(context.paths().messaging().mailbox(CONTAINER));
        mailbox.create();
        new MessageRecord(mailbox).append(MessageRecord.TAKEN, "m-1.json", "m-1", "signed");
        final Path journal = context.paths().tasks().clearanceJournal(CONTAINER);
        Files.createDirectories(journal.getParent());
        Files.writeString(journal, "{\"granted\":\"marker\"}\n");
        final Path archive = context.paths().messaging().archive();
        final Path elsewhere = Files.createDirectories(dir.resolve("elsewhere"));
        Files.createDirectories(archive.getParent());
        Files.createSymbolicLink(archive, elsewhere);
        final Map<Path, String> before = files();

        assertThatThrownBy(() -> stopper(context).remove(CONTAINER, false, true))
                .isInstanceOf(java.io.UncheckedIOException.class)
                .hasMessageStartingWith("Could not copy the mail record of " + CONTAINER);

        assertThat(context.paths().tasks().containerState(CONTAINER))
                .as("its state directory")
                .isDirectory();
        assertThat(journal).as("its journal, where its next resume reads it").exists();
        assertThat(context.paths().tasks().taskRecord(CONTAINER))
                .as("its record, which the reservation reads")
                .isDirectory();
        assertThat(files())
                .as("every file of the task, its reservation's among them, as it was")
                .isEqualTo(before);
    }

    /** Every file under the test's directory but locks and the link's target, with its text. */
    private Map<Path, String> files() throws Exception {
        final Map<Path, String> files = new TreeMap<>();
        try (var walked = Files.walk(dir)) {
            for (final Path path : walked.toList()) {
                if (Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                        && !path.getFileName().toString().endsWith(".lock")
                        && !path.startsWith(dir.resolve("elsewhere"))) {
                    files.put(dir.relativize(path), Files.readString(path));
                }
            }
        }
        return files;
    }
}
