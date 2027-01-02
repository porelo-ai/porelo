package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.agent.api.AgentEnd;
import org.fuin.porelo.app.FixtureAgent;
import org.fuin.porelo.app.StoppingCommandRunner;
import org.fuin.porelo.app.TaskIdentityFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.AgentEnding;
import org.fuin.porelo.app.model.RunLimit;
import org.fuin.porelo.app.taskstate.TaskRepositories;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.wire.TaskMode;
import org.fuin.porelo.wire.TaskProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for {@link RunSettling}: a run whose waiter is gone gets its end, and only its own. Left
 * without one, a task's record said for good that it worked; given the wrong one, a run that a
 * restart of the machine interrupted, or a later one, was recorded as ended.
 */
class RunSettlingTest {

    private static final String ID = "c0ffee".repeat(10) + "abcd";

    private static final String TASK = "porelo-uc-all";

    private static final String BOOT = "12345678-1234-1234-1234-123456789abc";

    private static final String EARLIER = "87654321-1234-1234-1234-123456789abc";

    private static final RunLimit.Waiter GONE = new RunLimit.Waiter(4242, 1L);

    private static final RunLimit.Waiter CLIENT = new RunLimit.Waiter(4343, 17L);

    private static final RunLimit.Run RUN = new RunLimit.Run("aaaa", BOOT, true);

    @TempDir Path dir;

    private final StoppingCommandRunner runner = new StoppingCommandRunner();

    private final Set<RunLimit.Waiter> alive = new HashSet<>();

    private final List<String> said = new ArrayList<>();

    private final List<String> ended = new ArrayList<>();

    private Instant now = Instant.now();

    private String boot = BOOT;

    /** Whether the process dies as it stops or removes the task. */
    private boolean dying;

    private PoreloContext context() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final CommandRunner commands =
                command -> {
                    final String line = command.describe();
                    if (dying
                            && (line.startsWith("podman stop ") || line.startsWith("podman rm "))) {
                        throw new Died();
                    }
                    return runner.run(command);
                };
        return new PoreloContext(commands, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    private Path state() {
        return context().paths().tasks().containerState(TASK);
    }

    /** A task whose run is open, its waiter gone. */
    private RunLimitWatch task(final RunLimit.Run run, final boolean running) throws IOException {
        TaskIdentityFixture.running(context().paths(), TASK, "uc", "all", ID);
        runner.answering(
                "ps",
                TASK
                        + (running ? "\tUp 4 minutes" : "\tExited (0) 2 seconds ago")
                        + "\t1700000000\t0\tuc\tguarded\t\t\t"
                        + ID
                        + "\tall\n");
        runner.answering("systemctl is-system-running", "running\n");
        new TaskProfile(
                        TaskProfile.VERSION,
                        "an-agent",
                        TaskMode.UNATTENDED,
                        "do it",
                        null,
                        "2026-11-14T09:00:00Z",
                        "deny")
                .writeTo(state());
        new TaskRunRecords(context())
                .started(TASK, "uc", null, java.util.Map.of(), "an-agent", null, "default");
        RunLimit.started(state(), 30, now.minusSeconds(60), GONE, run);
        log("working\n", 60);
        return watch();
    }

    private RunLimitWatch watch() {
        return new RunLimitWatch(
                context().recognizingTasks(),
                Duration.ofMinutes(1),
                said::add,
                () -> now,
                alive::contains,
                (container, minutes) -> ended.add(container),
                () -> boot,
                new AgentEnding(
                        new org.fuin.porelo.runtime.Podman(runner),
                        Clock.systemUTC(),
                        (agent, lines) ->
                                lines.contains("finished")
                                        ? new AgentEnd(true, "", "agent", null)
                                        : lines.contains("refused")
                                                ? new AgentEnd(false, "402", "provider", 402)
                                                : null));
    }

    private void log(final String text, final long age) throws IOException {
        final Path log = Files.writeString(state().resolve("task.log"), text);
        Files.setLastModifiedTime(log, FileTime.from(Instant.now().minusSeconds(age)));
    }

    private void exit(final int code) throws IOException {
        Files.writeString(RunLimit.exitFile(state(), RUN.id()), code + "\n");
    }

    private Map<String, Object> record() throws IOException {
        return new TaskRunRecords(context()).since("uc", Instant.EPOCH).getFirst();
    }

    private boolean open() {
        return RunLimit.open(state()) != null;
    }

    @ParameterizedTest
    @CsvSource({
        "0, done, true",
        "3, failed, true",
        "0, done, false",
        "1, failed, false",
        "143, stopped, false"
    })
    void aRunThatKeptItsExitCodeGetsThatEnd(final int code, final String end, final boolean running)
            throws IOException {
        // porelod restarted during the run: nothing was left that read the code.
        final RunLimitWatch watch = task(RUN, running);
        exit(code);

        watch.passOnce();

        assertThat(record())
                .as("said: %s", said)
                .containsEntry("end", end)
                .containsEntry("toolCallsAsked", ToolCalls.CANNOT_SAY);
        assertThat(record().get("endedAt")).isNotNull();
        assertThat(open()).as("its limit is closed").isFalse();
        final Object first = record().get("endedAt");
        watch.passOnce();
        assertThat(record().get("endedAt")).as("once, not at every pass").isEqualTo(first);
        assertThat(runner.invocations())
                .as("kept, as its start asked")
                .noneMatch(command -> command.describe().startsWith("podman rm "));
    }

    @Test
    void aRunThatEndedIsSettledBeforeItsDeadlineEndsIt() throws IOException {
        final RunLimitWatch watch = task(RUN, true);
        exit(0);
        now = now.plusSeconds(7200);

        watch.passOnce();

        assertThat(record()).containsEntry("end", "done");
        assertThat(ended).as("nothing is left for its limit").isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aRunWhoseClientLivesIsLeftAndGetsItsEndAtAPassAfterIt(final boolean running)
            throws IOException {
        final RunLimitWatch watch = task(RUN, running);
        RunLimit.client(state(), RUN.id(), CLIENT);
        alive.add(CLIENT);

        watch.passOnce();

        assertThat(record().get("endedAt")).as("it works").isNull();
        assertThat(open()).isTrue();
        assertThat(ended).as("its limit has not passed").isEmpty();

        alive.remove(CLIENT);
        exit(0);
        watch.passOnce();

        assertThat(record()).containsEntry("end", "done");
    }

    @Test
    void aRunWhoseClientLivesIsEndedAtItsLimitAsToday() throws IOException {
        final RunLimitWatch watch = task(RUN, true);
        RunLimit.client(state(), RUN.id(), CLIENT);
        alive.add(CLIENT);
        now = now.plusSeconds(7200);

        watch.passOnce();

        assertThat(ended).containsExactly(TASK);
    }

    @Test
    void aRunStillWaitedOnIsLeftToItsWaiter() throws IOException {
        final RunLimitWatch watch = task(RUN, true);
        alive.add(GONE);
        exit(0);

        watch.passOnce();

        assertThat(record().get("endedAt")).isNull();
        assertThat(open()).isTrue();
    }

    @Test
    void aLaterRunIsNotSettledByAnEarlierOnesExitCode() throws IOException {
        final RunLimitWatch watch = task(RUN, true);
        exit(0);
        // Started again before any pass; its earlier client may still write its code after this.
        RunLimit.started(state(), 30, now, GONE, new RunLimit.Run("bbbb", BOOT, true));
        exit(0);

        watch.passOnce();

        assertThat(record().get("endedAt")).isNull();
        assertThat(open()).isTrue();
    }

    @Test
    void aRunStartedWhileAnEarlierOneIsSettledIsNotClosedForIt() throws IOException {
        task(new RunLimit.Run("cccc", BOOT, true), false);
        // Between the look at the first run and the task's lock, another begins.
        final RunLimitWatch watch =
                new RunLimitWatch(
                        context().recognizingTasks(),
                        Duration.ofMinutes(1),
                        said::add,
                        () -> now,
                        alive::contains,
                        (container, minutes) -> true,
                        () -> boot,
                        new AgentEnding(
                                new org.fuin.porelo.runtime.Podman(runner),
                                Clock.systemUTC(),
                                (agent, lines) -> {
                                    try {
                                        RunLimit.started(state(), 30, now, GONE, RUN);
                                    } catch (IOException ex) {
                                        throw new java.io.UncheckedIOException(ex);
                                    }
                                    return new AgentEnd(true, "", "agent", null);
                                }));

        watch.settleOnce();

        assertThat(record().get("endedAt")).isNull();
        assertThat(open()).as("the later run").isTrue();
    }

    /** Harm: the daemon grows with each run it settled, whose task is long removed. */
    @Test
    void aPassKeepsNothingOfTheEndOfATaskThatIsNoLongerThere() throws IOException {
        final List<String> read = new ArrayList<>();
        final AgentEnding ending =
                new AgentEnding(
                        new org.fuin.porelo.runtime.Podman(runner),
                        Clock.systemUTC(),
                        (agent, lines) -> {
                            read.add(agent);
                            return new AgentEnd(true, "", "agent", null);
                        });
        task(new RunLimit.Run("aaaa", EARLIER, true), false);
        final RunLimitWatch watch =
                new RunLimitWatch(
                        context().recognizingTasks(),
                        Duration.ofMinutes(1),
                        said::add,
                        () -> now,
                        alive::contains,
                        (container, minutes) -> true,
                        () -> boot,
                        ending);
        watch.passOnce();
        watch.passOnce();
        ending.about(TASK, false, "an-agent", state());
        assertThat(read).as("kept while the task is there").hasSize(1);

        runner.answering("ps", "");
        watch.passOnce();

        ending.about(TASK, false, "an-agent", state());
        assertThat(read).as("read anew").hasSize(2);
    }

    @Test
    void aStopOfATaskWhoseRunEndedByItselfKeepsHowItEnded() throws IOException {
        // The stop settles as the machine is, so the run belongs to this boot.
        task(new RunLimit.Run(RUN.id(), MachineBoot.current(), true), false);
        log("finished\n", 90);
        exit(0);

        final TaskControl.Stopped stopped =
                new TaskControl(context().recognizingTasks()).stop(TASK);

        assertThat(stopped.recorded()).isTrue();
        assertThat(record())
                .as("a run that ended done is not rewritten as a stop of it")
                .containsEntry("end", "done");
    }

    @Test
    void aRecordSomethingEndedAlreadyKeepsThatEnd() throws IOException {
        final RunLimitWatch watch = task(RUN, true);
        new TaskRunRecords(context()).stopped(TASK);
        exit(0);

        watch.passOnce();

        assertThat(record()).containsEntry("end", "stopped");
        assertThat(open()).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"finished, done", "refused, failed", "working, failed"})
    void aRunWhoseClientIsGoneWithoutACodeTakesItsAgentsEndFromTheLog(
            final String last, final String end) throws IOException {
        final RunLimitWatch watch = task(RUN, false);
        RunLimit.client(state(), RUN.id(), CLIENT);
        log(last + "\n", 60);

        watch.passOnce();

        assertThat(record()).containsEntry("end", end);
        assertThat(open()).isFalse();
    }

    @Test
    void aLogJustWrittenIsNotYetReadForTheEnd() throws IOException {
        final RunLimitWatch watch = task(RUN, false);
        RunLimit.client(state(), RUN.id(), CLIENT);
        log("finished\n", 0);

        watch.passOnce();

        assertThat(record().get("endedAt")).as("failed, read too soon").isNull();
        assertThat(open()).isTrue();
    }

    @Test
    void aRunWhoseClientIsGoneWhileItsAgentMayGoOnKeepsItsLimit() throws IOException {
        // Closed, nothing would end the agent any more. Its processes cannot be read here.
        final RunLimitWatch watch = task(RUN, true);
        RunLimit.client(state(), RUN.id(), CLIENT);

        watch.passOnce();
        assertThat(open()).isTrue();

        now = now.plusSeconds(7200);
        watch.passOnce();
        assertThat(ended).as("ended at its limit").containsExactly(TASK);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "137", "refused"})
    void aFailedClientWhoseAgentMayGoOnKeepsItsLimit(final String last) throws IOException {
        // The client alone was killed, or the agent hangs after its last word.
        final RunLimitWatch watch = task(RUN, true);
        RunLimit.client(state(), RUN.id(), CLIENT);
        if ("refused".equals(last)) {
            log("refused\n", 60);
        } else {
            exit(Integer.parseInt(last));
        }

        watch.passOnce();
        assertThat(open()).isTrue();

        now = now.plusSeconds(7200);
        watch.passOnce();
        assertThat(ended).as("ended at its limit").containsExactly(TASK);
    }

    // Harm: a run that went on without its client and finished is told as failed.
    @ParameterizedTest
    @ValueSource(ints = {1, 137})
    void aRunThatFinishedAfterItsClientWasEndedIsDone(final int code) throws IOException {
        final RunLimitWatch watch = task(RUN, false);
        exit(code);
        log("finished\n", 60);

        watch.passOnce();

        assertThat(record()).containsEntry("end", "done");
    }

    // Harm: a run whose connection was lost is told as failed once its agent has ended.
    @ParameterizedTest
    @ValueSource(strings = {"1", "137", "none"})
    void aRunThatWentOnWithoutItsClientIsNotToldAsFailedAtItsEnd(final String kept)
            throws IOException {
        final RunLimitWatch watch = task(RUN, true);
        RunLimit.client(state(), RUN.id(), CLIENT);
        if (!"none".equals(kept)) {
            exit(Integer.parseInt(kept));
        }
        watch.passOnce();
        assertThat(open()).as("open while its agent may go on").isTrue();
        runner.answering(
                "ps",
                TASK
                        + "\tExited (0) 2 seconds ago\t1700000000\t0\tuc\tguarded\t\t\t"
                        + ID
                        + "\tall\n");

        watch.passOnce();

        assertThat(record()).containsEntry("end", "stopped");
        assertThat(open()).isFalse();
        assertThat(said)
                .contains(
                        TASK
                                + ": the connection to its run was lost, and how the run ended is"
                                + " not known");
    }

    /** A task that runs on, its agent's process gone from it, its run's client recorded. */
    private RunLimitWatch agentGone() throws IOException {
        final RunLimitWatch watch = task(RUN, true);
        StartRunPinTest.installStub(context());
        new TaskProfile(
                        TaskProfile.VERSION,
                        FixtureAgent.name(),
                        TaskMode.UNATTENDED,
                        "do it",
                        null,
                        "2026-11-14T09:00:00Z",
                        "deny")
                .writeTo(state());
        RunLimit.client(state(), RUN.id(), CLIENT);
        runner.answering("top", "COMMAND\nsleep infinity\n");
        return watch;
    }

    // Harm: a task whose terminal was closed is told as failed, and one to be removed stays, when
    // its agent ends before any pass saw it go on alone.
    @Test
    void anAgentThatEndedBeforeAPassSawItGoOnWithoutItsClientIsNotToldAsFailed()
            throws IOException {
        final RunLimitWatch watch = agentGone();

        watch.passOnce();

        assertThat(record()).as("said: %s", said).containsEntry("end", "stopped");
        assertThat(open()).isFalse();
        assertThat(RunLimit.lastWasLost(state())).as("a task to be removed is removed").isTrue();
        assertThat(said)
                .contains(
                        TASK
                                + ": the connection to its run was lost, and how the run ended is"
                                + " not known");
    }

    // Harm: a task whose agent is known to have failed is removed with what says why.
    @ParameterizedTest
    @ValueSource(strings = {"1", "3", "137", "refused", "recorded"})
    void aRunKnownToHaveFailedStaysFailedThoughItsClientIsGone(final String known)
            throws IOException {
        final RunLimitWatch watch = agentGone();
        if ("refused".equals(known)) {
            log("refused\n", 60);
        } else if ("recorded".equals(known)) {
            // By the process that waited, which died before it closed the run.
            new TaskRunRecords(context()).runSettled(TASK, 1, false);
        } else {
            exit(Integer.parseInt(known));
        }

        watch.passOnce();

        assertThat(record()).as("said: %s", said).containsEntry("end", "failed");
        assertThat(open()).isFalse();
        assertThat(RunLimit.lastWasLost(state())).isFalse();
    }

    // Harm: a run that failed by itself holds its task until the limit, which then stops it.
    @Test
    void aRunWhoseAgentSaidThatItFailedIsOverAlthoughAnotherAgentMayRun() throws IOException {
        final RunLimitWatch watch = task(RUN, true);
        exit(1);
        log("refused\n", 60);

        watch.passOnce();

        assertThat(record()).containsEntry("end", "failed");
        assertThat(open()).isFalse();
    }

    @Test
    void aLaterRunsLogOfTheSameSizeIsReadAnew() throws IOException {
        final RunLimitWatch watch = task(RUN, false);
        RunLimit.client(state(), RUN.id(), CLIENT);
        log("finished\n", 90);
        watch.passOnce();
        assertThat(record()).containsEntry("end", "done");
        new TaskRunRecords(context()).runStarted(TASK);
        RunLimit.started(state(), 30, now, GONE, new RunLimit.Run("bbbb", BOOT, true));
        RunLimit.client(state(), "bbbb", CLIENT);
        log("working!\n", 60);

        watch.passOnce();

        assertThat(record()).as("not the earlier run's end").containsEntry("end", "failed");
    }

    @Test
    void aClientReadAfterItEndedIsNotTakenForAnotherProcessOfItsPid() throws IOException {
        task(RUN, true);
        RunLimit.client(state(), RUN.id(), new RunLimit.Waiter(1, null));

        assertThat(RunLimit.open(state()).client()).isNull();
    }

    @Test
    void aClientRecordedLateDoesNotOpenAClosedRun() throws IOException {
        task(RUN, true);
        RunLimit.closed(state());

        RunLimit.client(state(), RUN.id(), CLIENT);

        assertThat(open()).isFalse();
    }

    @Test
    void anEarlierRunsWaiterNeitherClosesNorLetsGoALaterOne() throws IOException {
        task(RUN, true);
        RunLimit.started(state(), 30, new RunLimit.Run("bbbb", BOOT, true));

        RunLimit.closed(state(), RUN.id());
        RunLimit.released(state(), RUN.id());

        assertThat(open()).as("the later run keeps its limit").isTrue();
        assertThat(RunLimit.open(state()).waited(state(), waiter -> false))
                .as("and its waiter")
                .isTrue();
        assertThat(RunLimit.superseded(state(), RUN.id())).isTrue();
        RunLimit.closed(state(), "bbbb");
        assertThat(open()).isFalse();
    }

    @Test
    void aFinishedRunWhoseBootIsUnknownIsNotEndedAtItsLimit() throws IOException {
        final RunLimitWatch watch = task(new RunLimit.Run("aaaa", null, true), true);
        log("finished\n", 60);
        now = now.plusSeconds(7200);

        watch.passOnce();

        assertThat(record()).containsEntry("end", "done");
        assertThat(ended).isEmpty();
    }

    @Test
    void aRunWhoseLimitsStopDidNotGoThroughIsLeftToTheLimit() throws IOException {
        final RunLimitWatch watch = task(RUN, true);
        RunLimit.ended(state(), 30, now);
        exit(137);
        now = now.plusSeconds(7200);

        watch.passOnce();

        assertThat(ended).as("its stop is tried again").containsExactly(TASK);
        assertThat(record().get("endedAt")).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"none", "143", "0"})
    void anEarlierBootsRunIsLeftOpenWhateverCodeIsThere(final String code) throws IOException {
        // A shutdown ends the client and the agent too.
        final RunLimitWatch watch = task(new RunLimit.Run("aaaa", EARLIER, true), false);
        if (!"none".equals(code)) {
            exit(Integer.parseInt(code));
        }

        watch.passOnce();
        watch.passOnce();

        assertThat(record().get("endedAt")).isNull();
        assertThat(open()).isTrue();
    }

    @ParameterizedTest
    @CsvSource({"finished, true", "refused, false"})
    void anEarlierBootsRunIsSettledOnlyWhereItsAgentSaidItFinished(
            final String last, final boolean settled) throws IOException {
        final RunLimitWatch watch = task(new RunLimit.Run("aaaa", EARLIER, true), false);
        exit(143);
        log(last + "\n", 60);

        watch.passOnce();

        assertThat(record().get("end")).isEqualTo(settled ? "done" : null);
        assertThat(open()).isEqualTo(!settled);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aRunOrAMachineWhoseBootIsUnknownIsLeftOpen(final boolean ofTheRun) throws IOException {
        final RunLimitWatch watch =
                task(new RunLimit.Run("aaaa", ofTheRun ? null : BOOT, true), false);
        if (!ofTheRun) {
            boot = null;
        }
        exit(0);

        watch.passOnce();

        assertThat(record().get("endedAt")).isNull();
        assertThat(open()).isTrue();
    }

    @Test
    void nothingIsSettledWhileTheMachineGoesDown() throws IOException {
        final RunLimitWatch watch = task(RUN, false);
        exit(143);
        runner.answering("systemctl is-system-running", "stopping\n");

        watch.passOnce();

        assertThat(record().get("endedAt")).isNull();
        assertThat(open()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aTaskThatReadItsProjectIsStoppedOrRemovedAsItsStartAsked(final boolean kept)
            throws IOException {
        final RunLimitWatch watch = task(new RunLimit.Run("aaaa", BOOT, kept), true);
        Files.createDirectories(new TaskRepositories(context().paths(), TASK).directory(false));
        exit(0);

        watch.passOnce();

        assertThat(runner.invocations().stream().map(command -> command.describe()))
                .as("said: %s", said)
                .anyMatch(line -> line.startsWith(kept ? "podman stop " : "podman rm "));
        assertThat(record())
                .as("the run's end, not its stop's or removal's")
                .containsEntry("end", "done");
    }

    // Harm: the clean-up at the run's end removes a comment nobody decided or sent yet.
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aTaskThatEndsWhenSettledIsLeftAtItsRunsEndWithItsEndRecorded(final boolean kept)
            throws IOException {
        final RunLimitWatch watch = task(new RunLimit.Run("aaaa", BOOT, kept), true);
        Files.createDirectories(new TaskRepositories(context().paths(), TASK).directory(false));
        final Path profile = state().resolve(TaskProfile.FILE);
        final String recorded = Files.readString(profile);
        assertThat(recorded).contains("\"whenSettled\":\"\"");
        Files.writeString(
                profile,
                recorded.replace(
                        "\"whenSettled\":\"\"",
                        "\"whenSettled\":\"" + (kept ? "stop" : "remove") + "\""));
        exit(0);

        watch.passOnce();

        assertThat(cleanUps()).as("said: %s", said).isZero();
        assertThat(record()).as("the run's end").containsEntry("end", "done");
        assertThat(open()).as("the run is closed").isFalse();
        assertThat(RunLimit.cleanUp(state())).as("nothing is left to clean up").isNull();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aCleanUpItsProcessDiedInIsDoneAtTheNextPass(final boolean kept) throws IOException {
        // Left undone, a task that read its project ran on with nobody watching.
        task(new RunLimit.Run("aaaa", BOOT, kept), true);
        Files.createDirectories(new TaskRepositories(context().paths(), TASK).directory(false));
        exit(0);
        dying = true;
        assertThatThrownBy(() -> watch().passOnce()).isInstanceOf(Died.class);
        assertThat(open()).as("closed before it died").isFalse();
        dying = false;

        watch().passOnce();

        assertThat(runner.invocations().stream().map(command -> command.describe()))
                .as("said: %s", said)
                .anyMatch(line -> line.startsWith(kept ? "podman stop " : "podman rm "));
        assertThat(record()).containsEntry("end", "done");
        final int asked = cleanUps();
        watch().passOnce();
        assertThat(cleanUps()).as("once").isEqualTo(asked);
    }

    @Test
    void aCleanUpWhoseStopFailedIsTriedAgain() throws IOException {
        task(RUN, true);
        Files.createDirectories(new TaskRepositories(context().paths(), TASK).directory(false));
        exit(0);
        runner.afterStop("running");
        watch().passOnce();
        final int asked = cleanUps();
        runner.afterStop(null);

        watch().passOnce();

        assertThat(cleanUps()).as("said: %s", said).isGreaterThan(asked);
    }

    @Test
    void aCleanUpStillToComeIsNotDoneToATaskBroughtBackOrStartedAgain() throws IOException {
        task(RUN, true);
        Files.createDirectories(new TaskRepositories(context().paths(), TASK).directory(false));
        exit(0);
        dying = true;
        assertThatThrownBy(() -> watch().passOnce()).isInstanceOf(Died.class);
        dying = false;
        final int asked = cleanUps();
        RunLimit.started(state(), 30, now, GONE, new RunLimit.Run("bbbb", BOOT, true));
        RunLimit.client(state(), "bbbb", CLIENT);
        alive.add(CLIENT);

        watch().passOnce();

        assertThat(cleanUps()).as("the later run's task is left").isEqualTo(asked);
    }

    @Test
    void aKnownEndThatCannotBeKeptIsLeftToTheNextPassNotToTheLimit() throws IOException {
        final RunLimitWatch watch = task(RUN, true);
        exit(0);
        now = now.plusSeconds(7200);
        final Path record = context().paths().tasks().workRecord(TASK);
        final String kept = Files.readString(record);
        Files.writeString(record, "{");

        watch.passOnce();

        assertThat(ended).as("said: %s", said).isEmpty();
        assertThat(open()).isTrue();
        assertThat(said).anyMatch(line -> line.contains("could not settle its run"));
        Files.writeString(record, kept);

        watch.passOnce();

        assertThat(record()).containsEntry("end", "done");
        assertThat(ended).isEmpty();
    }

    @Test
    void aPersonGoingInTakesTheCleanUpBackAndLeavesARunThatGoesOnItsLimit() throws IOException {
        task(RUN, true);
        RunLimit.goneInto(state());
        assertThat(open()).as("the run that goes on").isTrue();
        RunLimit.closing(state(), RUN.id(), 0);

        RunLimit.goneInto(state());
        watch().passOnce();

        assertThat(cleanUps()).isZero();
        assertThat(RunLimit.cleanUp(state())).isNull();
    }

    private int cleanUps() {
        return (int)
                runner.invocations().stream()
                        .map(command -> command.describe())
                        .filter(
                                line ->
                                        line.startsWith("podman stop ")
                                                || line.startsWith("podman rm "))
                        .count();
    }

    /** The process ends here: nothing catches it. */
    private static final class Died extends Error {
        private static final long serialVersionUID = 1L;
    }

    @Test
    void aRunIsRecordedWithWhatSettlesIt() throws IOException {
        task(RUN, true);
        RunLimit.client(state(), "another", new RunLimit.Waiter(1, null));
        assertThat(RunLimit.open(state()).client()).as("another run's client").isNull();

        RunLimit.client(state(), RUN.id(), CLIENT);

        final RunLimit.Open open = RunLimit.open(state());
        assertThat(open).isNotNull();
        assertThat(open.run()).isEqualTo(RUN);
        assertThat(open.waiter()).isEqualTo(GONE);
        assertThat(open.client()).isEqualTo(CLIENT);
    }
}
