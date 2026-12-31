package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.app.LegacyTaskFixture;
import org.fuin.porelo.app.StoppingCommandRunner;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.messaging.MessageRecord;
import org.fuin.porelo.app.model.TaskState;
import org.fuin.porelo.app.taskstate.TaskReservations;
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

    /** From which question about the task's state on podman fails; below zero, it never does. */
    private int failingFrom = -1;

    /** What the process that waits for the task's run does as the runtime ends its container. */
    private Runnable asItEnds = () -> {};

    private org.fuin.porelo.core.process.CommandResult unanswered(
            final org.fuin.porelo.core.process.Command command) {
        failingFrom = 0;
        return new org.fuin.porelo.core.process.CommandResult(
                command, 125, "", "Error: the runtime does not answer");
    }

    /** Podman is a stand-in; the git that reads the gate's mirror is the real one. */
    private final org.fuin.porelo.core.process.CommandRunner gitIsReal =
            new org.fuin.porelo.core.process.CommandRunner() {
                private final org.fuin.porelo.core.process.CommandRunner real =
                        new org.fuin.porelo.core.process.ProcessCommandRunner();

                @Override
                public org.fuin.porelo.core.process.CommandResult run(
                        final org.fuin.porelo.core.process.Command command) {
                    if (command.describe().contains("{{.State.Status}}") && failingFrom >= 0) {
                        // The runtime says the task stopped, and fails from this question on.
                        return --failingFrom > 0
                                ? new org.fuin.porelo.core.process.CommandResult(
                                        command, 0, "exited", "")
                                : unanswered(command);
                    }
                    if (failingFrom == 0
                            && (command.describe().contains(" exec ")
                                    || command.describe().contains("{{.State.Pid}}"))) {
                        return unanswered(command);
                    }
                    if (command.describe().startsWith("podman stop ")
                            || command.describe().startsWith("podman rm ")) {
                        final Runnable now = asItEnds;
                        asItEnds = () -> {};
                        now.run();
                    }
                    return command.program().equals("git")
                            ? real.run(command)
                            : runner.run(command);
                }
            };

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
                new PoreloContext(
                                gitIsReal, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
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

    /** The task's work record, as a start writes it, and its container as a restart left it. */
    private void restartedWithOpenRecord(final PoreloContext context) throws Exception {
        new TaskRunRecords(context)
                .started(CONTAINER, "uc", null, Map.of(), "an-agent", null, "default");
        runner.answering("ps", CONTAINER + "\tExited (0)\t\t\tuc\tguarded\t\t\t" + ID + "\n");
        runner.answering("{{.State.Status}} " + ID, "exited");
    }

    private Map<String, Object> record(final PoreloContext context) throws Exception {
        return new TaskRunRecords(context).since("uc", java.time.Instant.EPOCH).getFirst();
    }

    // Harm: the agent keeps its rights in a person's directory after the task is removed, or the
    // files go with it.
    @Test
    void aRemovalTakesBackTheTasksRightsInADirectoryOfTheHostAndAStopDoesNot() throws Exception {
        final PoreloContext context = running();
        final Path shared = Files.createDirectory(dir.toRealPath().resolve("shared"));
        final Path file = Files.writeString(shared.resolve("notes"), "marker");
        runner.answering("GraphRoot", dir.resolve("storage/overlay").toString());
        runner.answering("RunRoot", dir.resolve("running").toString());
        try (var pinned =
                org.fuin.porelo.app.taskstate.HostDirectories.of(context).open(shared.toString())) {
            pinned.take(231000, CONTAINER, java.time.Instant.EPOCH).made(ID);
        }

        stopper(context).stop(CONTAINER);
        assertThat(named(shared)).as("a stopped task can come back").isTrue();

        assertThat(stopper(context).remove(CONTAINER, false, true).removed()).isTrue();
        assertThat(named(shared)).as("the removed task's rights").isFalse();
        assertThat(file).hasContent("marker");
    }

    private static boolean named(final Path directory) throws java.io.IOException {
        try (var open = org.fuin.porelo.core.hardening.LinuxReadDescriptor.open(directory, true)) {
            final var list =
                    org.fuin.porelo.core.hardening.DirectoryAccess.ofSystem()
                            .read(open, org.fuin.porelo.core.hardening.DirectoryAccess.Kind.ACCESS);
            return list != null
                    && list.entry(org.fuin.porelo.core.hardening.AccessList.Tag.USER, 231000)
                            != null;
        }
    }

    @Test
    void aStopOfATaskWhoseContainerARestartStoppedWritesItsEnd() throws Exception {
        final PoreloContext context = running();
        restartedWithOpenRecord(context);

        final TaskControl.Stopped stopped = stopper(context).stop(CONTAINER);

        assertThat(stopped.outcome()).isEqualTo(TaskControl.Outcome.STOPPED);
        assertThat(stopped.clean()).isTrue();
        assertThat(record(context))
                .containsEntry("end", "stopped")
                .doesNotContainEntry("endedAt", null);
    }

    @Test
    void aStopOfARestartStoppedTaskWhoseRecordEndedKeepsThatEnd() throws Exception {
        final PoreloContext context = running();
        restartedWithOpenRecord(context);
        final TaskRunRecords records = new TaskRunRecords(context);
        records.runStarted(CONTAINER);
        records.runSettled(CONTAINER, 0, false);
        assertThat(record(context)).containsEntry("end", "done");

        stopper(context).stop(CONTAINER);

        assertThat(record(context)).containsEntry("end", "done");
    }

    /** A running task with an open run, whose waiting process ends it as its container goes. */
    private PoreloContext waitedOn() throws Exception {
        final PoreloContext context = running();
        final TaskRunRecords records = new TaskRunRecords(context);
        records.started(CONTAINER, "uc", null, Map.of(), "an-agent", null, "default");
        asItEnds =
                () -> {
                    try {
                        records.runEnded(
                                CONTAINER,
                                new ToolCalls(CONTAINER, new CommandMask(List.of())),
                                137);
                    } catch (java.io.IOException ex) {
                        throw new java.io.UncheckedIOException(ex);
                    }
                };
        return context;
    }

    private static List<String> told(final PoreloContext context) throws Exception {
        return org.fuin.porelo.app.base.EventLog.of(context).entries(null).stream()
                .map(
                        line ->
                                line.get("kind")
                                        + (line.get("values") instanceof Map<?, ?> values
                                                ? " " + values.get("outcome")
                                                : ""))
                .toList();
    }

    /** Harm: a run a person stopped is counted as one that failed. */
    @Test
    void aRunItsWaiterEndsDuringAStopIsToldOnceAsStopped() throws Exception {
        final PoreloContext context = waitedOn();

        assertThat(stopper(context).stop(CONTAINER).outcome())
                .isEqualTo(TaskControl.Outcome.STOPPED);
        stopper(context).stop(CONTAINER);

        assertThat(told(context))
                .containsExactly(
                        "task-created",
                        "run-started",
                        "run-ended stopped",
                        "run-numbers stopped",
                        "task-stopped");
    }

    @Test
    void aRunItsWaiterEndsDuringARemovalIsToldOnceAsRemoved() throws Exception {
        final PoreloContext context = waitedOn();

        assertThat(stopper(context).remove(CONTAINER, false, true).removed()).isTrue();

        assertThat(told(context))
                .containsExactly(
                        "task-created",
                        "run-started",
                        "run-ended removed",
                        "run-numbers removed",
                        "task-removed");
    }

    /** Harm: a run that goes on after a failed stop would later be told as stopped. */
    @Test
    void aStopThatFailsLeavesTheRunToEndAsItDoes() throws Exception {
        final PoreloContext context = waitedOn();
        final Runnable waiter = asItEnds;
        asItEnds = () -> failingFrom = 0;

        stopper(context).stop(CONTAINER);
        waiter.run();

        assertThat(told(context))
                .containsExactly(
                        "task-created", "run-started", "run-ended failed", "run-numbers failed");
    }

    @Test
    void aStopThatThrowsLeavesTheRunToEndAsItDoes() throws Exception {
        final PoreloContext context = waitedOn();
        final Runnable waiter = asItEnds;
        asItEnds =
                () -> {
                    throw new IllegalStateException("the stop was cut short");
                };

        assertThatThrownBy(() -> stopper(context).stop(CONTAINER))
                .hasMessageContaining("the stop was cut short");
        waiter.run();

        assertThat(told(context))
                .containsExactly(
                        "task-created", "run-started", "run-ended failed", "run-numbers failed");
    }

    @Test
    void aRemovalThatThrowsLeavesTheRunToEndAsItDoes() throws Exception {
        final PoreloContext context = waitedOn();
        final Runnable waiter = asItEnds;
        asItEnds =
                () -> {
                    throw new IllegalStateException("the removal was cut short");
                };

        assertThatThrownBy(() -> stopper(context).remove(CONTAINER, false, true))
                .hasMessageContaining("the removal was cut short");
        waiter.run();

        assertThat(told(context))
                .containsExactly(
                        "task-created", "run-started", "run-ended failed", "run-numbers failed");
    }

    @Test
    void aStopWhoseEndCannotBeWrittenSaysSoAndIsNotClean() throws Exception {
        final PoreloContext context = running();
        restartedWithOpenRecord(context);
        final Path file = context.paths().tasks().workRecord(CONTAINER);
        // Where the write stages its file: a directory there cannot be written, whoever runs this.
        Files.createDirectory(file.resolveSibling(file.getFileName() + ".new"));

        final TaskControl.Stopped stopped = stopper(context).stop(CONTAINER);

        assertThat(stopped.surviving()).isEmpty();
        assertThat(stopped.clean()).as("nothing survived").isTrue();
        assertThat(stopped.recorded()).isFalse();
        assertThat(stopped.unrecorded())
                .contains("the end of " + CONTAINER + "'s work record was not written");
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

    @org.junit.jupiter.params.ParameterizedTest(name = "from question {0} on")
    @org.junit.jupiter.params.provider.CsvSource({
        "1, STILL_RUNNING, it is running",
        "2, NOTHING_KNOWS, what it holds could not be read",
        "3, HOLDS_WORK, 2 commits and 3 changed files"
    })
    void aStoppedTaskThatHoldsWorkStaysWhenTheRuntimeFailsDuringItsRemoval(
            final int from, final String outcome, final String why) throws Exception {
        final PoreloContext context = running();
        runner.answering("ps", CONTAINER + "\tExited (0)\t\t\tuc\tguarded\t\t\t" + ID + "\n");
        for (final Path folder :
                java.util.List.of(
                        context.paths().tasks().containerState(CONTAINER),
                        context.paths().tasks().taskRecord(CONTAINER))) {
            org.fuin.porelo.app.model.UnhandedWork.note(
                    folder, new org.fuin.porelo.app.model.UnhandedWork.Held(true, 3, 2, null));
        }
        failingFrom = from;

        final TaskControl.Stopped refused = stopper(context).remove(CONTAINER, false, false);

        assertThat(refused.outcome().name()).isEqualTo(outcome);
        assertThat(refused.why()).contains(why);
        assertThat(refused.removed()).isFalse();
        assertThat(runner.lines()).noneMatch(line -> line.startsWith("podman rm "));
        assertThat(context.paths().tasks().containerState(CONTAINER)).isDirectory();
    }

    /** Ends, well, a session of a task started with {@code --rm}, and returns what is said. */
    private String sessionEnded(final PoreloContext context) {
        final java.io.StringWriter said = new java.io.StringWriter();
        final java.io.PrintWriter out = new java.io.PrintWriter(said, true);
        final LaunchCleanup cleanup = new LaunchCleanup(context, new Removing());
        cleanup.begin();
        cleanup.created(ID);
        cleanup.handOver();
        cleanup.cleanUp(CONTAINER, 0, false, new PrintedNotices(out, out));
        out.flush();
        return said.toString();
    }

    private void assertKept(final PoreloContext context, final String said) {
        assertThat(runner.lines())
                .as("the container, which holds the only copy, stays: %s", said)
                .noneMatch(line -> line.startsWith("podman rm "));
        assertThat(context.paths().tasks().containerState(CONTAINER)).isDirectory();
        assertThat(said)
                .contains(
                        "kept      "
                                + CONTAINER
                                + " - what it holds could not be read, so nothing was removed");
    }

    @Test
    void aSessionsEndKeepsATaskWhoseWorkGitCannotCount() throws Exception {
        final PoreloContext context = running();
        runner.answering("{{.State.Pid}}", "4711 a1b2c3d4e5f6");
        runner.failing("git status --porcelain", 3, "");

        assertKept(context, sessionEnded(context));
    }

    @Test
    void aSessionsEndKeepsATaskAndSaysWhyWhenTheRuntimeDoesNotAnswer() throws Exception {
        final PoreloContext context = running();
        failingFrom = 1;

        assertKept(context, sessionEnded(context));
    }

    @Test
    void aSessionsEndKeepsATaskThatStoppedWithoutANoteOfWhatItHolds() throws Exception {
        final PoreloContext context = running();
        runner.answering("{{.State.Status}} " + ID, "exited");

        assertKept(context, sessionEnded(context));
    }

    @Test
    void aSessionsEndRemovesATaskThatHoldsNothing() throws Exception {
        final PoreloContext context = running();
        runner.answering("{{.State.Pid}}", "4711 a1b2c3d4e5f6");
        runner.answering("git status --porcelain", "0 0");

        final String said = sessionEnded(context);

        assertThat(runner.lines())
                .as("removed as ever: %s", said)
                .anyMatch(line -> line.startsWith("podman rm "));
        assertThat(said).doesNotContain("kept ");
    }

    // Harm: the folder alone keeps the name taken, and the next start of the task is refused.
    @Test
    void aRemovalTakesTheTasksOwnHandInFolderAndNoOther() throws Exception {
        final PoreloContext context = running();
        runner.answering("{{.State.Pid}}", "4711 a1b2c3d4e5f6");
        runner.answering("git status --porcelain", "0 0");
        final Path folders = context.paths().xdg().runtime().resolve("hand-in");
        Files.createDirectories(folders.resolve(CONTAINER).resolve("fetched"));
        Files.writeString(folders.resolve(CONTAINER).resolve("spec.txt.part"), "half");
        final Path other = Files.createDirectories(folders.resolve(CONTAINER + "0"));

        final String said = sessionEnded(context);

        assertThat(folders.resolve(CONTAINER)).as("after a removal: %s", said).doesNotExist();
        assertThat(other).as("another task's folder").isDirectory();
    }

    private final List<Process> helpers = new java.util.ArrayList<>();

    @org.junit.jupiter.api.AfterEach
    void endTheHelpers() {
        helpers.forEach(Process::destroyForcibly);
    }

    /** Starts a helper and records it in the task's state, as a start does. */
    private Path helper(final PoreloContext context) throws Exception {
        final Process helper = new ProcessBuilder("sleep", "600").start();
        helpers.add(helper);
        final Path file = context.paths().tasks().containerState(CONTAINER).resolve("watch.pid");
        org.fuin.porelo.wire.HelperPid.record(file, helper.toHandle());
        return file;
    }

    /** Ends a start that failed before it was handed on, and returns what is said. */
    private String startFailed(final PoreloContext context, final String made) {
        final java.io.StringWriter said = new java.io.StringWriter();
        final java.io.PrintWriter out = new java.io.PrintWriter(said, true);
        final LaunchCleanup cleanup = new LaunchCleanup(context, new Removing());
        cleanup.begin();
        cleanup.created(made);
        cleanup.cleanUp(CONTAINER, 1, false, new PrintedNotices(out, out));
        out.flush();
        return said.toString();
    }

    // Harm in the three below: helpers stopped, and the pid files that name them forgotten, while
    // a container the runtime cannot say has ended may still run, without them and with nothing
    // to stop them later.

    @Test
    void aSessionsEndWhileTheRuntimeDoesNotAnswerStopsNoHelper() throws Exception {
        final PoreloContext context = running();
        final Path file = helper(context);
        failingFrom = 1;

        final String said = sessionEnded(context);

        assertThat(helpers.getFirst().isAlive()).as("kept: %s", said).isTrue();
        assertThat(file).exists();
    }

    @Test
    void aFailedStartWhoseRuntimeDoesNotAnswerStopsNoHelper() throws Exception {
        final PoreloContext context = running();
        final Path file = helper(context);
        failingFrom = 1;

        final String said = startFailed(context, ID);

        assertThat(helpers.getFirst().isAlive()).as("kept: %s", said).isTrue();
        assertThat(file).exists();
        assertThat(said).contains("still running: the helpers of " + CONTAINER);
    }

    @Test
    void aFailedStartsUnrecordedContainerTheRuntimeCannotSayIsGoneKeepsItsHelpers()
            throws Exception {
        final PoreloContext context = running();
        final Path file = helper(context);
        // The id record failed after the create: no record names the container it made.
        Files.delete(
                context.paths().tasks().containerState(CONTAINER).resolve(Sidecar.RECORDED_ID));
        Files.delete(context.paths().tasks().taskRecord(CONTAINER).resolve(Sidecar.RECORDED_ID));
        failingFrom = 1;

        final String said = startFailed(context, "b2c3d4e5f6a1");

        assertThat(helpers.getFirst().isAlive()).as("kept: %s", said).isTrue();
        assertThat(file).exists();
        assertThat(said).contains("still running: the helpers of " + CONTAINER);
    }

    @Test
    void aFailedStartWhoseContainerStillRunsStopsNoHelper() throws Exception {
        final PoreloContext context = running();
        final Path file = helper(context);
        // The stop failed, and the runtime says the container runs: its helpers serve it still.
        runner.failing("podman stop", 125, "Error: the container would not stop");
        runner.failing("podman rm", 125, "Error: the container would not go");
        runner.answering("{{.State.Pid}}", ProcessHandle.current().pid() + " " + ID);

        final String said = startFailed(context, ID);

        assertThat(helpers.getFirst().isAlive()).as("kept: %s", said).isTrue();
        assertThat(file).exists();
        assertThat(said).contains("still running: the helpers of " + CONTAINER + ", since it");
    }

    @Test
    void aSessionsEndWhoseStopSucceededButWhoseRunCannotBeAskedIsNoCleanEnd() throws Exception {
        final PoreloContext context = running();
        runner.answering("ps", CONTAINER + "\tExited (0)\t\t\tuc\tguarded\t\t\t" + ID + "\n");
        for (final Path folder :
                java.util.List.of(
                        context.paths().tasks().containerState(CONTAINER),
                        context.paths().tasks().taskRecord(CONTAINER))) {
            org.fuin.porelo.app.model.UnhandedWork.note(
                    folder, new org.fuin.porelo.app.model.UnhandedWork.Held(true, 3, 2, null));
        }
        // Every question before it is answered; only the one the reaping asks fails.
        runner.failing("{{.State.Pid}}", 125, "Error: the runtime does not answer");
        final java.io.StringWriter said = new java.io.StringWriter();
        final java.io.PrintWriter out = new java.io.PrintWriter(said, true);
        final LaunchCleanup cleanup = new LaunchCleanup(context, new Removing());
        cleanup.begin();
        cleanup.created(ID);
        cleanup.handOver();

        final int code = cleanup.cleanUp(CONTAINER, 0, false, new PrintedNotices(out, out));

        out.flush();
        assertThat(said.toString())
                .as("kept and stopped")
                .contains("kept      " + CONTAINER)
                .contains("go back in with");
        assertThat(said.toString())
                .contains(
                        "still running: the helpers of "
                                + CONTAINER
                                + ", since "
                                + TaskControl.UNASKED);
        assertThat(code).as("no clean end: %s", said).isNotZero();
        assertThat(context.paths().tasks().containerState(CONTAINER)).isDirectory();
    }

    /**
     * A start that reserved its name and made no container, on a runtime that asks of a task by its
     * name.
     */
    private PoreloContext unmade() throws Exception {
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
                                gitIsReal, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        new TaskReservations(context).reserve("uc", "shell-1", CONTAINER, "first").close();
        return context;
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "{0}")
    @org.junit.jupiter.params.provider.CsvSource({
        "the runtime does not answer, NOTHING_KNOWS, true",
        "it runs, STILL_RUNNING, false"
    })
    void aRemovalOfAnUnmadeTaskTheRuntimeDoesNotSayHasEndedChangesNothing(
            final String runtime, final String outcome, final boolean unasked) throws Exception {
        final PoreloContext context = unmade();
        if (unasked) {
            runner.failing("{{.State.Pid}}", 125, "Error: the runtime does not answer");
        } else {
            runner.answering("{{.State.Pid}}", "4711 " + ID);
        }
        final Map<Path, String> before = files();

        final TaskControl.Stopped refused = stopper(context).remove(CONTAINER, false, false);

        assertThat(refused.outcome().name()).as(String.valueOf(refused.why())).isEqualTo(outcome);
        assertThat(refused.unasked()).isEqualTo(unasked);
        assertThat(refused.removed()).isFalse();
        assertThat(files()).as("every file of the start, as it was").isEqualTo(before);
    }

    @Test
    void aRemoveCommandSaysTheRuntimeCouldNotBeAskedAndExitsUnavailable() throws Exception {
        final PoreloContext context = unmade();
        runner.failing("{{.State.Pid}}", 125, "Error: the runtime does not answer");
        final java.io.StringWriter err = new java.io.StringWriter();
        final java.io.StringWriter out = new java.io.StringWriter();

        final int code =
                org.fuin.porelo.app.PoreloCli.commandLine(context)
                        .setOut(new java.io.PrintWriter(out, true))
                        .setErr(new java.io.PrintWriter(err, true))
                        .execute("task", "remove", CONTAINER, "--force", "--no-input");

        assertThat(code).as("said: %s", err).isEqualTo(69);
        assertThat(err.toString())
                .contains("refusing to remove " + CONTAINER + ": " + TaskControl.UNASKED)
                .as("force changes nothing here, so it is not offered")
                .doesNotContain("--force discards");
    }

    /** A launch asked to remove its task at the session's end. */
    private static final class Removing implements LaunchCleanup.Port {

        @Override
        public boolean keep() {
            return false;
        }

        @Override
        public boolean reads(final String container) {
            return false;
        }

        @Override
        public boolean discarding() {
            return false;
        }

        @Override
        public org.fuin.porelo.core.project.@org.jspecify.annotations.Nullable Project
                enrolledIn() {
            return null;
        }

        @Override
        public boolean enrolledInConversations() {
            return false;
        }

        @Override
        public void cleanUpFailed() {}

        @Override
        public void forgotten(final boolean all) {}

        @Override
        public void writeResumeRecord(final String container, final StartNotices notices) {}
    }

    /** Answers what a rescue asks the container, the push itself as the agent's git reports it. */
    private void rescuable(final String pushAnswer) {
        runner.answering("agent: uncommitted work", pushAnswer);
        runner.answering("PORELO_TASK_REF", "refs/porelo/incoming/shell");
        runner.answering("git status --porcelain", "3 2");
    }

    private static final String PUSHED = "a".repeat(40);

    private Path mirror(final PoreloContext context) throws Exception {
        final Path mirror = context.paths().xdg().data().resolve("mirrors/uc.git");
        Files.createDirectories(mirror.getParent());
        gitIsReal.runOrFail(
                org.fuin.porelo.core.process.Command.of(
                        java.util.List.of("git", "init", "-q", "--bare", mirror.toString())));
        return mirror;
    }

    @Test
    void aRescuePushThatNeverReachedTheGatesMirrorIsNotARescue() throws Exception {

        // The agent's own configuration (a pushInsteadOf, a pushurl, a pre-push hook that exits
        // zero) can have its push succeed somewhere else, and the container holding the only copy
        // is removed on success: the ref is asked of the mirror, which only Porelo writes.
        final PoreloContext context = running();
        mirror(context);
        rescuable(PUSHED);

        final TaskControl.Stopped stopped = stopper(context).remove(CONTAINER, true, false);

        assertThat(stopped.outcome()).isEqualTo(TaskControl.Outcome.RESCUE_FAILED);
        assertThat(stopped.removed()).isFalse();
        assertThat(stopped.detail()).contains("did not reach the gate");
        assertThat(runner.lines()).noneMatch(line -> line.startsWith("podman rm"));
    }

    /** Puts one commit in the mirror under the rescue ref and returns its id. */
    private String refAt(final Path mirror, final String message) throws Exception {
        final Path source = Files.createDirectories(dir.resolve("source-" + message));
        final var git = new org.fuin.porelo.core.process.ProcessCommandRunner();
        git.runOrFail(
                org.fuin.porelo.core.process.Command.of(
                        java.util.List.of("git", "init", "-q", "-b", "main", source.toString())));
        git.runOrFail(
                org.fuin.porelo.core.process.Command.of(
                        java.util.List.of(
                                "git",
                                "-C",
                                source.toString(),
                                "-c",
                                "user.name=t",
                                "-c",
                                "user.email=t@example.com",
                                "commit",
                                "-q",
                                "--allow-empty",
                                "-m",
                                message)));
        git.runOrFail(
                org.fuin.porelo.core.process.Command.of(
                        java.util.List.of(
                                "git",
                                "-C",
                                source.toString(),
                                "push",
                                "-q",
                                mirror.toString(),
                                "HEAD:refs/porelo/rescued/shell")));
        return git.runOrFail(
                        org.fuin.porelo.core.process.Command.of(
                                java.util.List.of(
                                        "git", "-C", source.toString(), "rev-parse", "HEAD")))
                .trimmedOutput();
    }

    @Test
    void aRescuePushThatArrivedInTheGatesMirrorIsARescue() throws Exception {
        final PoreloContext context = running();
        final String commit = refAt(mirror(context), "work");
        rescuable(commit);

        final TaskControl.Stopped stopped = stopper(context).remove(CONTAINER, true, false);

        assertThat(stopped.outcome()).isNotEqualTo(TaskControl.Outcome.RESCUE_FAILED);
        assertThat(stopped.rescuedRef()).isEqualTo("refs/porelo/rescued/shell");
    }

    @Test
    void aStaleRefAtAnotherCommitAndARedirectedPushIsNotARescue() throws Exception {

        // A ref left or planted earlier is in the mirror, the push went elsewhere and said it
        // sent another commit: the ref existing is not the work having arrived.
        final PoreloContext context = running();
        refAt(mirror(context), "stale");
        rescuable(PUSHED);

        final TaskControl.Stopped stopped = stopper(context).remove(CONTAINER, true, false);

        assertThat(stopped.outcome()).isEqualTo(TaskControl.Outcome.RESCUE_FAILED);
        assertThat(stopped.detail()).contains("another commit");
        assertThat(runner.lines()).noneMatch(line -> line.startsWith("podman rm"));
    }

    @Test
    void aMirrorThatCannotBeAskedIsSaidSo() throws Exception {
        final PoreloContext context = running();
        rescuable(PUSHED);

        final TaskControl.Stopped stopped = stopper(context).remove(CONTAINER, true, false);

        assertThat(stopped.outcome()).isEqualTo(TaskControl.Outcome.RESCUE_FAILED);
        assertThat(stopped.detail())
                .contains("could not be asked")
                .doesNotContain("has no refs/porelo");
    }

    @Test
    void aPushThatSaidNoCommitIsNotARescue() throws Exception {
        final PoreloContext context = running();
        mirror(context);
        rescuable("pushed");

        assertThat(stopper(context).remove(CONTAINER, true, false).outcome())
                .isEqualTo(TaskControl.Outcome.RESCUE_FAILED);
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
