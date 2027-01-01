package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.fuin.porelo.app.TaskIdentityFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.GatePaths;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.RunLimit;
import org.fuin.porelo.app.model.SourceReleases;
import org.fuin.porelo.app.model.TaskSources;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.gate.review.Body;
import org.fuin.porelo.gate.review.Decision;
import org.fuin.porelo.gate.review.Direction;
import org.fuin.porelo.gate.review.Held;
import org.fuin.porelo.gate.review.HoldJournal;
import org.fuin.porelo.gate.review.Pinned;
import org.fuin.porelo.gate.review.Push;
import org.fuin.porelo.gate.review.ReviewReply;
import org.fuin.porelo.gate.review.Run;
import org.fuin.porelo.gate.review.WriteOutcome;
import org.fuin.porelo.runtime.container.AgentExit;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.Sidecar;
import org.fuin.porelo.wire.TaskMode;
import org.fuin.porelo.wire.TaskProfile;
import org.fuin.porelo.wire.WhenSettled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for {@link SettledWatch}: a task started to end by itself ends once its agent has ended and
 * nothing of it is held or waiting, and no sooner. Ended early it takes a comment nobody decided or
 * sent yet with it, since removing a task deletes its journal and its mailbox.
 */
class SettledWatchTest {

    private static final String ID = "c0ffee".repeat(10) + "abcd";

    private static final String TASK = "porelo-uc-all";

    private static final String PLACE = "https://forge.example/uc/shop/pull/7";

    private static final String REF = "refs/porelo/incoming/all";

    /** When the task's container started, as the runtime lists it. */
    private static final Instant UP_SINCE = Instant.ofEpochSecond(1_700_000_000L);

    private static final RunLimit.Waiter WAITER = new RunLimit.Waiter(4242, 1L);

    private static final RunLimit.Run RUN = new RunLimit.Run("aaaa", null, true);

    @TempDir Path dir;

    /** What runs on the host beside the tasks. */
    private final FakeCommandRunner runner = new FakeCommandRunner();

    private final RecordingRuntime runtime = new RecordingRuntime();

    /** The task's container. */
    private final RecordingRuntime.Task container = new RecordingRuntime.Task(TASK, ID);

    private final Set<RunLimit.Waiter> alive = new HashSet<>();

    private final List<String> said = new ArrayList<>();

    /** Whether the agent's process may still run in the container. */
    private boolean agentRuns;

    /** What happens after the watch looked and before it acts. */
    private Runnable between = () -> {};

    private PoreloContext context() {
        final XdgPaths xdg =
                new XdgPaths(
                        dir.resolve("config"),
                        dir.resolve("data"),
                        dir.resolve("state"),
                        dir.resolve("run"),
                        dir);
        final CommandRunner commands =
                command -> {
                    final String line = command.describe();
                    if (line.equals("systemctl is-system-running")) {
                        final Runnable now = between;
                        between = () -> {};
                        now.run();
                    }
                    return runner.run(command);
                };
        return new PoreloContext(commands, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                .withRuntimes(settings -> runtime)
                .recognizingTasks();
    }

    private Path state() {
        return context().paths().tasks().containerState(TASK);
    }

    private HoldJournal holds() {
        return new HoldJournal(context().paths().gate().reviewHolds());
    }

    private Mailbox mailbox() {
        return new Mailbox(context().paths().messaging().mailbox(TASK));
    }

    /** A running task without a session, whose choice is recorded and whose workspace is empty. */
    private SettledWatch task(final TaskMode mode, final WhenSettled whenSettled)
            throws IOException {
        TaskIdentityFixture.running(context().paths(), TASK, "uc", "all", ID);
        container.running = true;
        container.since = UP_SINCE.toString();
        container.labels.put(Sidecar.PROJECT_LABEL, "uc");
        container.labels.put(Sidecar.CLASS_LABEL, "guarded");
        container.labels.put(Sidecar.TASK_LABEL, "all");
        workspace("0 0");
        runtime.state().tasks.put(TASK, container);
        runner.answering("systemctl is-system-running", "running\n");
        profile(mode, null, whenSettled);
        mailbox().create();
        return watch();
    }

    /** A task whose prompt run ended. */
    private SettledWatch ended(final WhenSettled whenSettled) throws IOException {
        final SettledWatch watch = task(TaskMode.UNATTENDED, whenSettled);
        runs(RUN, Instant.now().minusSeconds(60));
        Files.writeString(RunLimit.exitFile(state(), RUN.id()), "0");
        RunLimit.closed(state(), RUN.id());
        return watch;
    }

    private void runs(final RunLimit.Run run, final Instant began) throws IOException {
        RunLimit.started(state(), 30, began, WAITER, run);
    }

    /** What the shell in the task's workspace answers: its commits and its changed files. */
    private void workspace(final String commitsAndChanges) {
        container.answers.put("sh", new RecordingRuntime.Reply(0, commitsAndChanges));
    }

    private void profile(final TaskMode mode, final String branch, final WhenSettled whenSettled)
            throws IOException {
        new TaskProfile(
                        TaskProfile.VERSION,
                        "an-agent",
                        mode,
                        null,
                        branch,
                        "2026-11-14T09:00:00Z",
                        "deny",
                        null,
                        null,
                        null,
                        null,
                        0,
                        null,
                        TaskProfile.FROM_AGENT,
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        false,
                        null,
                        whenSettled,
                        null,
                        null)
                .writeTo(state());
    }

    private SettledWatch watch() {
        return new SettledWatch(
                context(), said::add, alive::contains, (container, agent) -> agentRuns);
    }

    private Held held() {
        final HoldJournal holds = holds();
        final Push push = new Push("uc", "shop", "pr-7", "a".repeat(40), null, "0123456789ab");
        return holds.hold(
                new Run(PLACE, new Pinned(push, null), holds.startRun(TASK, PLACE)),
                TASK,
                Direction.OUTGOING,
                new ReviewReply("t-1", new Body("why")),
                null,
                null);
    }

    private long asked(final String command) {
        return runtime.state().asked.stream().filter(line -> line.startsWith(command)).count();
    }

    /** How often a removal of the task was asked, by either way the runtime has. */
    private long removals() {
        return asked("remove ") + asked("forceRemove ");
    }

    private void assertEnded(final WhenSettled whenSettled) {
        assertThat(asked("stop ")).as("stopped; said: %s", said).isEqualTo(1);
        assertThat(removals())
                .as("removed only when asked; said: %s", said)
                .isEqualTo(whenSettled == WhenSettled.REMOVE ? 1 : 0);
        assertThat(runner.lines())
                .as("a removal by itself never discards work")
                .noneMatch(line -> line.contains("task remove") && line.contains("--force"));
    }

    private void assertKept(final String why) {
        assertThat(asked("stop ")).as("%s; said: %s", why, said).isZero();
        assertThat(removals()).as("%s; said: %s", why, said).isZero();
    }

    @ParameterizedTest
    @EnumSource(WhenSettled.class)
    void aTaskWhoseAgentEndedAndHoldsNothingEndsAsItsStartAsked(final WhenSettled whenSettled)
            throws IOException {
        final SettledWatch watch = ended(whenSettled);

        watch.passOnce();
        watch.passOnce();

        assertEnded(whenSettled);
        assertThat(Files.isDirectory(mailbox().root()))
                .as("a stopped task keeps its mailbox")
                .isEqualTo(whenSettled == WhenSettled.STOP);
    }

    // Harm: with nobody there, the daemon removes a result that no one has.
    @Test
    void aTaskWhoseResultCouldNotBeFetchedIsStoppedAndKeptAndSaidOnce() throws IOException {
        final SettledWatch watch = ended(WhenSettled.REMOVE);
        final var result = new org.fuin.porelo.app.taskstate.TaskResult(context().paths());
        result.prepare(TASK, "answer.txt");
        // Its box is in the container.
        Files.createFile(context().paths().tasks().result(TASK).resolve("fetched"));
        runtime.state().refusing.put("read", "the runtime is busy");

        watch.passOnce();
        watch.passOnce();
        watch.passOnce();

        assertThat(asked("stop ")).isEqualTo(1);
        assertThat(removals()).as("said: %s", said).isZero();
        assertThat(said)
                .filteredOn(line -> line.contains("not removed"))
                .singleElement()
                .asString()
                .contains("its result", "the runtime is busy", "porelo task remove " + TASK);
    }

    @Test
    void aTaskStartedWithoutTheChoiceIsLeft() throws IOException {
        ended(null).passOnce();

        assertKept("it was not asked to end by itself");
    }

    @ParameterizedTest
    @EnumSource(WhenSettled.class)
    void anUndecidedItemKeepsTheTaskAndItsDecisionEndsIt(final WhenSettled whenSettled)
            throws Exception {
        final SettledWatch watch = ended(whenSettled);
        final Held held = held();

        watch.passOnce();

        assertKept("one item is undecided");
        holds().decide(TASK, held.id(), held.digest(), Decision.REFUSE);

        watch.passOnce();

        assertEnded(whenSettled);
    }

    // Harm: the removal takes the workspace and the log that say why the agent failed.
    @ParameterizedTest
    @ValueSource(strings = {"1", "137", ""})
    void aTaskWhoseAgentFailedOrWhoseEndNothingTellsIsStoppedAndNotRemoved(final String code)
            throws IOException {
        final SettledWatch watch = ended(WhenSettled.REMOVE);
        Files.writeString(RunLimit.exitFile(state(), RUN.id()), code);

        watch.passOnce();
        watch.passOnce();

        assertEnded(WhenSettled.STOP);
        assertThat(said)
                .as("why it is still there, once")
                .singleElement()
                .asString()
                .contains("not removed", "porelo task remove " + TASK);
    }

    // Harm: a task whose terminal was closed while its agent worked is never removed.
    @ParameterizedTest
    @ValueSource(strings = {"1", "129", ""})
    void aTaskWhoseTerminalWasClosedIsRemovedOnceItsAgentEnded(final String code)
            throws IOException {
        final SettledWatch watch = ended(WhenSettled.REMOVE);
        Files.writeString(RunLimit.exitFile(state(), RUN.id()), code);
        RunLimit.lost(state(), RUN.id());

        watch.passOnce();
        watch.passOnce();

        assertEnded(WhenSettled.REMOVE);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void anAttendedTaskIsRemovedOnlyWhenItsAgentReturnedWithoutAFailure(final int code)
            throws IOException {
        final SettledWatch watch = task(TaskMode.AGENT, WhenSettled.REMOVE);
        container.session = true;
        container.exit = new AgentExit(code, UP_SINCE.plusSeconds(60));

        watch.passOnce();

        assertEnded(code == 0 ? WhenSettled.REMOVE : WhenSettled.STOP);
    }

    // Harm: the task ends while a source of it still lacks the work a person approved.
    @Test
    void anApprovedReleaseNotEverySourceHasYetKeepsTheTask() throws IOException {
        final SettledWatch watch = ended(WhenSettled.REMOVE);
        final Path mirror = GateSupport.mirror(context(), "uc", null);
        final TaskSources sources =
                new TaskSources(
                        "c".repeat(40),
                        List.of(
                                new TaskSources.Source(
                                        "lib",
                                        "/srv/lib.git",
                                        "porelo/t",
                                        true,
                                        "a".repeat(40),
                                        "b".repeat(40))));
        sources.writeTo(state());
        sources.writeForGate(mirror, "all");
        SourceReleases.prepare(mirror, "all", "d".repeat(40));

        watch.passOnce();

        assertKept("a commit is not at every source");
        final Path record = GatePaths.taskStart(mirror, "all").resolve(SourceReleases.FILE);
        final String kept = Files.readString(record);
        Files.writeString(record, "no record");

        watch.passOnce();

        assertKept("what the sources got cannot be read");
        assertThat(said).as("it is said").hasSize(1);
        Files.writeString(record, kept);
        SourceReleases.prepare(mirror, "all", "");

        watch.passOnce();

        assertEnded(WhenSettled.REMOVE);
    }

    // Harm: the task goes, its journal with it, and the comment a person released is never sent.
    @Test
    void aReleasedCommentTheForgeDidNotTakeYetKeepsTheTaskUntilItIsSent() throws Exception {
        final SettledWatch watch = ended(WhenSettled.REMOVE);
        final Held held = held();
        holds().decide(TASK, held.id(), held.digest(), Decision.RELEASE);

        watch.passOnce();
        assertKept("released and not yet handed to the forge");
        holds().sending(TASK, held.id());
        watch.passOnce();
        assertKept("being sent");
        final Instant now = Instant.now();
        holds().mark(TASK, held.id(), new WriteOutcome.RateLimited(Duration.ofHours(1)), now);
        assertThat(holds().due(now)).as("not due for an hour").isEmpty();
        watch.passOnce();
        assertKept("sent again only in an hour");

        final Instant later = now.plus(Duration.ofHours(2));
        final HoldJournal sender =
                new HoldJournal(
                        context().paths().gate().reviewHolds(),
                        java.time.Clock.fixed(later, java.time.ZoneOffset.UTC));
        assertThat(sender.due(later)).as("still there to be sent").hasSize(1);
        sender.sending(TASK, held.id());
        sender.mark(TASK, held.id(), new WriteOutcome.Delivered("t-1"), later);
        watch.passOnce();

        assertEnded(WhenSettled.REMOVE);
    }

    // Harm: the comment lies in the mailbox, no item of it exists yet, and the removal deletes it.
    @ParameterizedTest
    @ValueSource(strings = {"outbox/new", "incoming", "accepted", "hold", "queue/t/active"})
    void aMessageOfTheTaskStillOnItsWayKeepsTheTask(final String where) throws IOException {
        final SettledWatch watch = ended(WhenSettled.REMOVE);
        final Mailbox mailbox = mailbox();
        final Path folder =
                switch (where) {
                    case "outbox/new" -> mailbox.outboxNew();
                    case "incoming" -> mailbox.incoming();
                    case "accepted" -> mailbox.accepted();
                    case "hold" -> mailbox.hold();
                    default -> mailbox.queueActive("t");
                };
        final Path message =
                Files.writeString(Files.createDirectories(folder).resolve("m-1.json"), "{}");

        watch.passOnce();

        assertKept("a message lies in " + where);
        Files.delete(message);

        watch.passOnce();

        assertEnded(WhenSettled.REMOVE);
    }

    // Harm: the task is stopped under the agent an attach is just starting in it again.
    @Test
    void aSessionThatIsBeingStartedKeepsTheTask() throws Exception {
        final SettledWatch watch = ended(WhenSettled.REMOVE);

        whileHeld(state().resolve(".session.lock"), watch::passOnce);

        assertKept("a session is being started");
        watch.passOnce();
        assertEnded(WhenSettled.REMOVE);
    }

    // Harm: the work the agent just pushed is lost, since nothing at the gate shows it yet.
    @ParameterizedTest
    @ValueSource(strings = {"guarded", "online"})
    void aPushThatIsBeingTakenKeepsTheTask(final String securityClass) throws Exception {
        final SettledWatch watch = ended(WhenSettled.REMOVE);
        profile(TaskMode.UNATTENDED, REF, WhenSettled.REMOVE);
        container.labels.put(Sidecar.CLASS_LABEL, securityClass);
        final Path mirror = Files.createDirectories(GateSupport.mirror(context(), "uc", null));
        runner.answering("for-each-ref", "");

        whileHeld(mirror.resolve("porelo-pushes").resolve("all.lock"), watch::passOnce);

        assertKept("its gate is taking a push");
        watch.passOnce();
        assertEnded(WhenSettled.REMOVE);
    }

    /** Runs something while another thread holds a lock, as another process does. */
    private static void whileHeld(final Path lock, final Runnable run) throws Exception {
        final java.util.concurrent.CountDownLatch holds =
                new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch through =
                new java.util.concurrent.CountDownLatch(1);
        final Thread other =
                Thread.ofPlatform()
                        .start(
                                () -> {
                                    try {
                                        org.fuin.porelo.app.account.FileLocks.holding(
                                                lock,
                                                () -> {
                                                    holds.countDown();
                                                    try {
                                                        through.await();
                                                    } catch (final InterruptedException ex) {
                                                        Thread.currentThread().interrupt();
                                                    }
                                                    return Boolean.TRUE;
                                                });
                                    } catch (final IOException ex) {
                                        throw new java.io.UncheckedIOException(ex);
                                    }
                                });
        try {
            assertThat(holds.await(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            run.run();
        } finally {
            through.countDown();
            other.join();
        }
    }

    // Harm: the task's folder is deleted under the pass that is just sending its comment.
    @Test
    void aPassThatMovesTheTasksMessagesNowKeepsTheTask() throws Exception {
        final SettledWatch watch = ended(WhenSettled.REMOVE);
        final java.util.concurrent.CountDownLatch holds =
                new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch through =
                new java.util.concurrent.CountDownLatch(1);
        final Thread pass =
                Thread.ofVirtual()
                        .start(
                                () -> {
                                    try {
                                        org.fuin.porelo.app.account.FileLocks.holding(
                                                mailbox().root().resolve(".pass.lock"),
                                                () -> {
                                                    holds.countDown();
                                                    try {
                                                        through.await();
                                                    } catch (final InterruptedException ex) {
                                                        Thread.currentThread().interrupt();
                                                    }
                                                    return Boolean.TRUE;
                                                });
                                    } catch (final Exception ex) {
                                        throw new IllegalStateException(ex);
                                    }
                                });
        assertThat(holds.await(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();

        watch.passOnce();

        assertKept("a pass has its mailbox");
        through.countDown();
        pass.join();

        watch.passOnce();

        assertEnded(WhenSettled.REMOVE);
    }

    @Test
    void aPushWaitingAtTheGateKeepsTheTaskAndAGateThatCannotBeReadDoesToo() throws IOException {
        final SettledWatch watch = ended(WhenSettled.REMOVE);
        profile(TaskMode.UNATTENDED, REF, WhenSettled.REMOVE);
        Files.createDirectories(GateSupport.mirror(context(), "uc", null));
        runner.answering("for-each-ref", REF + "\n");

        watch.passOnce();

        assertKept("its push waits");
        runner.failing("for-each-ref", 128, "fatal: not a git repository");

        watch.passOnce();
        watch.passOnce();

        assertKept("nobody could read the gate");
        assertThat(said).as("said once").hasSize(1).first().asString().contains(TASK);
        runner.answering("for-each-ref", "refs/porelo/incoming/other\n");

        watch.passOnce();

        assertEnded(WhenSettled.REMOVE);
    }

    @Test
    void aJournalThatCannotBeReadKeepsTheTask() throws IOException {
        final SettledWatch watch = ended(WhenSettled.REMOVE);
        held();
        try (var files = Files.walk(context().paths().gate().reviewHolds())) {
            final Path journal =
                    files.filter(file -> file.getFileName().toString().equals("holds"))
                            .filter(Files::isRegularFile)
                            .findFirst()
                            .orElseThrow();
            Files.writeString(journal, "no journal\n");
        }

        watch.passOnce();

        assertKept("what it holds cannot be read");
        assertThat(said).as("it is said").hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"no record", "{}", "{\"closed\":true,\"minutes\":30,\"until\":\"soon\"}"})
    void aRunsRecordThatCannotBeReadKeepsTheTask(final String record) throws IOException {
        final SettledWatch watch = ended(WhenSettled.REMOVE);
        Files.writeString(state().resolve(RunLimit.GIVEN), record);

        watch.passOnce();

        assertKept("whether its run ended cannot be read");
        assertThat(said).as("it is said").hasSize(1);
    }

    // Harm: a task that should have ended runs on for good, and nobody is told why.
    @ParameterizedTest
    @ValueSource(strings = {"", "no record", "[]"})
    void aRecordOfTheStartThatDoesNotReadKeepsTheTaskAndIsSaidOnce(final String record)
            throws IOException {
        final SettledWatch watch = ended(WhenSettled.REMOVE);
        final Path file = state().resolve(TaskProfile.FILE);
        final String kept = Files.readString(file);
        Files.writeString(file, record);

        watch.passOnce();
        watch.passOnce();

        assertKept("what its start asked for cannot be read");
        assertThat(said)
                .as("it is said")
                .singleElement()
                .asString()
                .contains(TASK, "the record of its start does not read");
        Files.writeString(file, kept);

        watch.passOnce();

        assertEnded(WhenSettled.REMOVE);
    }

    @Test
    void unpushedWorkKeepsTheStoppedTaskUnremovedAndIsSaidOnce() throws IOException {
        final SettledWatch watch = ended(WhenSettled.REMOVE);
        workspace("1 2");

        watch.passOnce();
        watch.passOnce();

        assertThat(asked("stop ")).as("stopped; said: %s", said).isEqualTo(1);
        assertThat(removals()).as("not removed; said: %s", said).isZero();
        assertThat(said)
                .as("what it holds, and how to go on, once")
                .filteredOn(line -> line.contains("2 commits and 1 changed file"))
                .singleElement()
                .asString()
                .contains("porelo task remove " + TASK);
    }

    @Test
    void aRunThatGoesOnOrIsStillShownKeepsTheTask() throws IOException {
        final SettledWatch watch = task(TaskMode.UNATTENDED, WhenSettled.STOP);
        runs(RUN, Instant.now().minusSeconds(60));

        watch.passOnce();
        assertKept("its run goes on");
        RunLimit.closed(state(), RUN.id());
        alive.add(WAITER);
        watch.passOnce();
        assertKept("the start still shows its run");
        alive.clear();
        agentRuns = true;
        watch.passOnce();
        assertKept("a process of the agent may still run");
        agentRuns = false;
        watch.passOnce();

        assertEnded(WhenSettled.STOP);
    }

    // Harm: a task a person starts again to go on in it is stopped at once for its earlier run.
    @Test
    void anEndFromBeforeTheContainerStartedSaysNothingOfThisRun() throws IOException {
        final SettledWatch watch = task(TaskMode.UNATTENDED, WhenSettled.STOP);
        runs(RUN, UP_SINCE.minusSeconds(600));
        RunLimit.closed(state(), RUN.id());
        watch.passOnce();
        assertKept("the run ended before the task was started again");

        container.exit = new AgentExit(0, UP_SINCE.minusSeconds(5));
        watch.passOnce();
        assertKept("the session's agent ended before the task was started again");
    }

    @Test
    void anAttendedTaskEndsOnceItsAgentReturnedThoughItsShellIsStillOpen() throws IOException {
        final SettledWatch watch = task(TaskMode.AGENT, WhenSettled.STOP);
        watch.passOnce();
        assertKept("no agent ran in it yet");
        container.session = true;
        watch.passOnce();
        assertKept("its agent goes on");
        container.exit = new AgentExit(0, UP_SINCE.plusSeconds(60));
        watch.passOnce();

        assertEnded(WhenSettled.STOP);
    }

    @Test
    void aSessionThatCannotBeAskedKeepsTheTask() throws IOException {
        final SettledWatch watch = ended(WhenSettled.STOP);
        container.unanswered = true;

        watch.passOnce();

        assertKept("whether its session goes on is not known");
    }

    @Test
    void aSessionSomebodyOpenedInAFinishedPromptTaskKeepsIt() throws IOException {
        final SettledWatch watch = ended(WhenSettled.STOP);
        container.session = true;

        watch.passOnce();

        assertKept("somebody is in it");
    }

    // Harm: a start that won between the look and the stop has its new run ended.
    @ParameterizedTest
    @EnumSource(WhenSettled.class)
    void aRunBegunAfterTheLookIsNotEnded(final WhenSettled whenSettled) throws IOException {
        final SettledWatch watch = ended(whenSettled);
        between =
                () -> {
                    try {
                        runs(new RunLimit.Run("bbbb", null, true), Instant.now());
                    } catch (final IOException ex) {
                        throw new java.io.UncheckedIOException(ex);
                    }
                };

        watch.passOnce();

        assertKept("another run began");
    }

    @Test
    void anItemHeldAfterTheLookKeepsTheTask() throws IOException {
        final SettledWatch watch = ended(WhenSettled.REMOVE);
        between = this::held;

        watch.passOnce();

        assertKept("an item was held meanwhile");
    }

    @Test
    void aMachineGoingDownEndsNoTask() throws IOException {
        final SettledWatch watch = ended(WhenSettled.REMOVE);
        runner.answering("systemctl is-system-running", "stopping\n");

        watch.passOnce();

        assertKept("the machine goes down");
    }

    @Test
    void aRemovalItsProcessDiedInIsDoneAtTheNextPass() throws IOException {
        ended(WhenSettled.REMOVE);
        final Runnable dying =
                () -> {
                    throw new Died();
                };
        runtime.state().during.put("remove", dying);
        runtime.state().during.put("forceRemove", dying);
        assertThatThrownBy(() -> watch().passOnce()).isInstanceOf(Died.class);
        runtime.state().during.clear();
        assertThat(asked("stop ")).as("stopped before it died").isPositive();
        final long before = removals();

        watch().passOnce();

        assertThat(removals() - before).as("said: %s", said).isEqualTo(1);
        assertThat(runtime.state().tasks).as("said: %s", said).isEmpty();
    }

    @Test
    void aTaskAPersonStoppedIsNotRemovedByItself() throws IOException {
        final SettledWatch watch = ended(WhenSettled.REMOVE);
        container.running = false;

        watch.passOnce();

        assertKept("a person stopped it");
    }

    /** The process ends here: nothing catches it. */
    private static final class Died extends Error {
        private static final long serialVersionUID = 1L;
    }
}
