package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.model.WorkOrigin;
import org.fuin.porelo.app.project.DefaultAddition;
import org.fuin.porelo.app.taskstate.TaskLifecycle;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.core.process.CalledOff;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.runtime.container.ProbeResult;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.testing.GitCalls;
import org.fuin.porelo.wire.TaskMode;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

/** A task a person stops while its start, listed already, still prepares it. */
@ExtendWith({OwnPorelo.class, NoPodman.class})
@Timeout(120)
class StopWhileStartingTest {

    private static final String CONTAINER = "porelo-default_t1";

    @TempDir Path dir;

    private final RecordingRuntime runtime = new RecordingRuntime();

    private final StringWriter said = new StringWriter();

    /** Open once the start's container is up and its helpers run. */
    private final CountDownLatch preparing = new CountDownLatch(1);

    /** Lets a start go on that no stop called off. */
    private final CountDownLatch goOn = new CountDownLatch(1);

    /** What a start that was called off waits for before it ends. */
    private java.util.function.BooleanSupplier endsOnly = () -> true;

    private final List<ProcessHandle> helpers = new ArrayList<>();

    /** What each stop was told of the task itself. */
    private final List<TaskControl.Stopped> told =
            java.util.Collections.synchronizedList(new ArrayList<>());

    /** The start {@link #listed} runs. */
    private @Nullable StartUnderWay underWay;

    private PoreloContext context;

    private Path checkout;

    @BeforeEach
    void aCheckoutInDefault() throws Exception {
        context =
                StartRunPinTest.context(new RealGit(), dir)
                        .withRuntimes(settings -> runtime)
                        .withEnforcement(org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of);
        checkout = Files.createDirectories(dir.resolve("work/shop")).toRealPath();
        git("init", "-q", "-b", "main");
        git("config", "user.name", "Test");
        git("config", "user.email", "test@example.org");
        git("config", "commit.gpgsign", "false");
        git("commit", "-q", "--allow-empty", "-m", "first");
        new DefaultAddition(DefaultAddition.Parts.of(context)).addCheckout(checkout, null);
    }

    // Harm: the person sees the task, presses Stop and is refused for as long as it is prepared.
    @Test
    void aStopEndsTheStartThatPreparesTheTaskAndLeavesNothingOfIt() throws Exception {
        waitWhilePreparing();
        final AtomicBoolean interrupted = new AtomicBoolean();
        final CompletableFuture<StartResult> start =
                inItsOwnThread(
                        () -> {
                            final StartResult result = launch(running -> 0);
                            interrupted.set(Thread.currentThread().isInterrupted());
                            return result;
                        });
        await(preparing);

        final TaskControl.Stopped stopped =
                new TaskControl(context).stopStarting(CONTAINER, told::add);

        assertThat(stopped.outcome()).isEqualTo(TaskControl.Outcome.STOPPED);
        assertThat(stopped.surviving()).isEmpty();
        endedAsStopped(start.get(30, TimeUnit.SECONDS));
        assertThat(interrupted).as("the thread serves its next call").isFalse();
        assertThat(helpers).as("the start had helpers").isNotEmpty();
        assertThat(helpers).as("none of them is left").noneMatch(ProcessHandle::isAlive);
        assertThat(runtime.state().tasks.values()).noneMatch(task -> task.running);

        // The name is free again: what is left is removed as after any failed start.
        new TaskControl(context).remove(CONTAINER, false, true);
        assertThat(runtime.state().tasks).isEmpty();
        runtime.state().probing = null;
        assertThat(launch(running -> 0)).as("%s", said).isInstanceOf(StartResult.Started.class);
    }

    // Harm: Stop ends nothing for a start of another process, or leaves its container behind.
    @Test
    void aStopOfTheStartByItsIdTakesAwayAllItMade() throws Exception {
        waitWhilePreparing();
        final CompletableFuture<StartResult> start = inItsOwnThread(() -> listed(this::launchTask));
        await(preparing);
        final StartEntry under = StartsUnderWay.of(context).list().getFirst();
        assertThat(under.container()).isEqualTo(CONTAINER);

        assertThat(StartsUnderWay.of(context).stop(under.id()).outcome())
                .isEqualTo(StartsUnderWay.Outcome.STOPPED);

        assertThat(start.get(30, TimeUnit.SECONDS))
                .isInstanceOfSatisfying(
                        StartResult.Failed.class,
                        failed ->
                                assertThat(failed.reason()).isEqualTo(StartRefusal.START_STOPPED));
        assertThat(helpers).isNotEmpty().noneMatch(ProcessHandle::isAlive);
        assertThat(runtime.state().tasks).isEmpty();
        assertThat(StartsUnderWay.of(context).list()).isEmpty();
    }

    // Harm: ending the bringing back of a task throws away the work in it, or lets it run on.
    @Test
    void aStopOfABringBackByItsIdKeepsTheTaskAndStopsIt() throws Exception {
        assertThat(launch(running -> 0)).as("%s", said).isInstanceOf(StartResult.Started.class);
        new TaskControl(context).stop(CONTAINER);
        waitWhilePreparing();
        final CompletableFuture<@Nullable LaunchExisting> start =
                inItsOwnThread(() -> listed(steps -> task(steps).startExisting(notices(), false)));
        await(preparing);

        final String id = StartsUnderWay.of(context).list().getFirst().id();
        assertThat(StartsUnderWay.of(context).stop(id).outcome())
                .isEqualTo(StartsUnderWay.Outcome.STOPPED);

        final LaunchExisting back = start.get(30, TimeUnit.SECONDS);
        assertThat(back).isNotNull();
        assertThat(back.reason()).isEqualTo(StartRefusal.START_STOPPED);
        assertThat(runtime.state().tasks.get(CONTAINER).running).isFalse();
        assertThat(helpers).isNotEmpty().noneMatch(ProcessHandle::isAlive);
    }

    // Harm: a container whose start was ended once it ran is kept, as a task nobody asked for.
    @Test
    void aStopOnceTheContainerRunsTakesItAwayToo() {
        runtime.state().during.put("start", this::callOff);

        final StartResult result = listed(this::launchTask);

        assertThat(result)
                .as("%s", said)
                .isInstanceOfSatisfying(
                        StartResult.Failed.class,
                        failed ->
                                assertThat(failed.reason()).isEqualTo(StartRefusal.START_STOPPED));
        assertThat(runtime.state().tasks).isEmpty();
        assertThat(StartsUnderWay.of(context).list()).isEmpty();
    }

    // Harm: Stop says stopped, and the task it was bringing back runs on.
    @Test
    void aStopOnceATaskIsBackStopsItAgain() {
        assertThat(launch(running -> 0)).as("%s", said).isInstanceOf(StartResult.Started.class);
        new TaskControl(context).stop(CONTAINER);

        final LaunchExisting back =
                listed(steps -> task(steps).startExisting(callingOffOnceItRuns(), false));

        assertThat(back).isNotNull();
        assertThat(back.reason()).isEqualTo(StartRefusal.START_STOPPED);
        assertThat(runtime.state().tasks.get(CONTAINER).running).isFalse();
        assertThat(StartsUnderWay.of(context).list()).isEmpty();
    }

    // Harm: ending a start that found its task running stops the task somebody works in.
    @Test
    void aStopOfAStartThatFoundItsTaskRunningLeavesItRunning() {
        assertThat(launch(running -> 0)).as("%s", said).isInstanceOf(StartResult.Started.class);

        listed(
                steps -> {
                    final TaskLaunch launch = task(steps);
                    callOff();
                    return launch.startExisting(notices(), true);
                });

        assertThat(runtime.state().tasks.get(CONTAINER).running).isTrue();
    }

    /** Asks the start under way to end, as its own look for a request does. */
    private void callOff() {
        java.util.Objects.requireNonNull(underWay, "a start is listed").callOff();
    }

    private StartNotices callingOffOnceItRuns() {
        final PrintedNotices printed = notices();
        return new StartNotices() {
            @Override
            public void notice(final Notice notice) {
                printed.notice(notice);
                if (runtime.state().tasks.get(CONTAINER).running) {
                    callOff();
                }
            }

            @Override
            public void ended(final StartResult result) {
                printed.ended(result);
            }
        };
    }

    // Harm: a start whose task runs is still listed, or a task's own failure makes it a failed one.
    @Test
    void aStartEndsWellOnceItsTaskIsHandedOver() {
        final List<StartEntry> during = new ArrayList<>();
        final StartResult result =
                listed(
                        steps ->
                                task(steps)
                                        .launch(
                                                notices(),
                                                running -> {
                                                    during.addAll(
                                                            StartsUnderWay.of(context).list());
                                                    return 1;
                                                }));

        assertThat(result).as("%s", said).isInstanceOf(StartResult.Started.class);
        assertThat(during).isEmpty();
        assertThat(StartsUnderWay.of(context).list()).isEmpty();
    }

    private StartResult launchTask(final StartSteps steps) {
        return task(steps).launch(notices(), running -> 0);
    }

    /** Runs a start that is listed, as the command line and the daemon have it. */
    private <T extends @Nullable Object> T listed(
            final java.util.function.Function<StartSteps, T> start) {
        try (StartUnderWay accepted =
                        StartsUnderWay.of(context)
                                .begin(
                                        new StartEntry.Described(
                                                "default", "t1", "t1", "", "SHELL", ""));
                StartSteps.Whole whole = StartSteps.Whole.begin().listedAt(accepted)) {
            underWay = accepted;
            return start.apply(steps().within(whole));
        }
    }

    // Harm: a second click is refused, or interrupts the clean-up the first one began.
    @Test
    void twoStopsBothAnswerThatTheTaskIsStopped() throws Exception {
        waitWhilePreparing();
        endsOnly = () -> waitingStops() == 2;
        final CompletableFuture<StartResult> start = inItsOwnThread(() -> launch(running -> 0));
        await(preparing);

        final Supplier<TaskControl.Stopped> stop =
                () -> new TaskControl(context).stopStarting(CONTAINER, told::add);
        final CompletableFuture<TaskControl.Stopped> one = inItsOwnThread(stop);
        final CompletableFuture<TaskControl.Stopped> two = inItsOwnThread(stop);

        assertThat(one.get(60, TimeUnit.SECONDS).outcome()).isEqualTo(TaskControl.Outcome.STOPPED);
        assertThat(two.get(60, TimeUnit.SECONDS).outcome()).isEqualTo(TaskControl.Outcome.STOPPED);
        endedAsStopped(start.get(30, TimeUnit.SECONDS));
        assertThat(helpers).noneMatch(ProcessHandle::isAlive);
    }

    // Harm: the interrupt meant for the start ends the wait for the agent's run on that thread.
    @Test
    void aStopOnceTheTaskIsHandedOverStopsItAsAnyTaskAndInterruptsNobody() throws Exception {
        final AtomicBoolean interrupted = new AtomicBoolean();

        final StartResult result =
                launch(
                        running -> {
                            final TaskControl.Stopped stopped =
                                    inItsOwnThread(
                                                    () ->
                                                            new TaskControl(context)
                                                                    .stopStarting(
                                                                            CONTAINER, told::add))
                                            .join();
                            assertThat(stopped.outcome()).isEqualTo(TaskControl.Outcome.STOPPED);
                            interrupted.set(Thread.currentThread().isInterrupted());
                            return 0;
                        });

        assertThat(result).as("%s", said).isInstanceOf(StartResult.Started.class);
        assertThat(interrupted).isFalse();
        assertThat(runtime.state().tasks.get(CONTAINER).running).isFalse();
    }

    // Harm: a time limit or a settled task ends the start somebody just made.
    @Test
    void aStopNobodyAskedForLeavesTheStartAloneAndSaysItIsStillBeingStarted() throws Exception {
        waitWhilePreparing();
        final CompletableFuture<StartResult> start = inItsOwnThread(() -> launch(running -> 0));
        await(preparing);

        assertThatThrownBy(() -> new TaskControl(context).stop(CONTAINER))
                .isInstanceOf(TaskReservations.ContainerNameTaken.class)
                .hasMessageContaining("is still being started")
                .hasMessageNotContaining("choose another task name");
        goOn.countDown();

        assertThat(start.get(60, TimeUnit.SECONDS))
                .as("%s", said)
                .isInstanceOf(StartResult.Started.class);
    }

    // Harm: the task somebody started anew, while a stop of the last start waited, is stopped.
    @Test
    void aStartThatTookTheNameAndLetGoOfItWhileTheStopWaitedKeepsItsTask() throws Exception {
        final TaskReservations reservations = new TaskReservations(context);
        final CountDownLatch held = new CountDownLatch(1);
        final CompletableFuture<StartResult> later =
                inItsOwnThread(
                        () -> {
                            try {
                                final var lease = reservations.start("default", "t1", CONTAINER);
                                held.countDown();
                                calledOff(lease);
                                // The stop awaits the first start's end, and then this lock.
                                return reservations.locked(
                                        () -> {
                                            lease.close();
                                            return launch(running -> 0);
                                        });
                            } catch (final java.io.IOException ex) {
                                throw new java.io.UncheckedIOException(ex);
                            }
                        });
        await(held);

        final TaskControl.Stopped stopped =
                new TaskControl(context).stopStarting(CONTAINER, told::add);

        assertThat(stopped.outcome()).isEqualTo(TaskControl.Outcome.STOPPED);
        assertThat(told).as("nothing was done to the task there now").isEmpty();
        assertThat(later.get(60, TimeUnit.SECONDS))
                .as("%s", said)
                .isInstanceOf(StartResult.Started.class);
        assertThat(runtime.state().tasks.get(CONTAINER).running).isTrue();
    }

    // Harm: Stop says stopped, and the task runs on, since its helpers were looked after meanwhile.
    @Test
    void aStopFindsWhatItsStartLeftAfterTheTasksHelpersWereKept() throws Exception {
        assertThat(launch(running -> 0)).as("%s", said).isInstanceOf(StartResult.Started.class);
        final TaskReservations reservations = new TaskReservations(context);
        final CountDownLatch held = new CountDownLatch(1);
        final CompletableFuture<Boolean> start =
                inItsOwnThread(
                        () -> {
                            try {
                                final var lease = reservations.start("default", "t1", CONTAINER);
                                held.countDown();
                                calledOff(lease);
                                return reservations.locked(
                                        () -> {
                                            lease.close();
                                            reservations.keep(CONTAINER).orElseThrow().close();
                                            return true;
                                        });
                            } catch (final java.io.IOException ex) {
                                throw new java.io.UncheckedIOException(ex);
                            }
                        });
        await(held);

        final TaskControl.Stopped stopped =
                new TaskControl(context).stopStarting(CONTAINER, told::add);

        start.get(60, TimeUnit.SECONDS);
        assertThat(stopped.outcome()).isEqualTo(TaskControl.Outcome.STOPPED);
        assertThat(told).hasSize(1);
        assertThat(runtime.state().tasks.get(CONTAINER).running).isFalse();
    }

    // Harm: a start that takes the name right after the stop has its review counted as over.
    @Test
    void aPlainStopIsToldBeforeAnotherStartCanTakeTheName() throws Exception {
        assertThat(launch(running -> 0)).as("%s", said).isInstanceOf(StartResult.Started.class);
        final AtomicBoolean locked = new AtomicBoolean();

        new TaskControl(context)
                .stopStarting(
                        CONTAINER,
                        stopped -> locked.set(new TaskReservations(context).holdsLock()));

        assertThat(locked).as("the name lock is held").isTrue();
    }

    /** Waits for the stop that calls the calling thread's start off. */
    private void calledOff(final TaskReservations.Lease lease) {
        try {
            goOn.await();
        } catch (final InterruptedException ex) {
            assertThat(lease.settle()).isTrue();
        }
    }

    // Harm: the caller of Stop waits for good on a start that does not hear it.
    @Test
    void aStartThatDoesNotEndInTimeIsSaid() throws Exception {
        final CountDownLatch held = new CountDownLatch(1);
        final CompletableFuture<Boolean> start =
                inItsOwnThread(
                        () -> {
                            try (var lease =
                                    new TaskReservations(context)
                                            .start("default", "t1", CONTAINER)) {
                                held.countDown();
                                while (goOn.getCount() > 0) {
                                    // Hears no interrupt: the last one is still there at the end.
                                    Thread.onSpinWait();
                                }
                                return lease.calledOff();
                            } catch (final java.io.IOException ex) {
                                throw new java.io.UncheckedIOException(ex);
                            }
                        });
        await(held);

        final TaskControl.Stopped stopped =
                new TaskStopper(context, HostPerson::new)
                        .stopStarting(CONTAINER, told::add, Duration.ZERO);

        assertThat(stopped.outcome()).isEqualTo(TaskControl.Outcome.STILL_RUNNING);
        assertThat(stopped.detail()).contains("was still being started", "stop it again");
        goOn.countDown();
        assertThat(start.get(30, TimeUnit.SECONDS)).as("it was told to end").isTrue();
    }

    // Harm: a review that is run again, or any task brought back, is refused its stop as well.
    @Test
    void aStopEndsTheStartThatBringsATaskBack() throws Exception {
        assertThat(launch(running -> 0)).as("%s", said).isInstanceOf(StartResult.Started.class);
        assertThat(new TaskControl(context).stop(CONTAINER).outcome())
                .isEqualTo(TaskControl.Outcome.STOPPED);
        waitWhilePreparing();
        final AtomicBoolean interrupted = new AtomicBoolean();
        final CompletableFuture<@Nullable LaunchExisting> start =
                inItsOwnThread(
                        () -> {
                            final LaunchExisting back = task().startExisting(notices(), false);
                            interrupted.set(Thread.currentThread().isInterrupted());
                            return back;
                        });
        await(preparing);

        final TaskControl.Stopped stopped =
                new TaskControl(context).stopStarting(CONTAINER, told::add);

        assertThat(stopped.outcome()).isEqualTo(TaskControl.Outcome.STOPPED);
        assertThat(stopped.surviving()).isEmpty();
        final LaunchExisting back = start.get(30, TimeUnit.SECONDS);
        assertThat(back).as("%s", said).isNotNull();
        assertThat(back.container()).isEqualTo(CONTAINER);
        assertThat(back.reason()).isEqualTo(StartRefusal.START_FAILED);
        assertThat(said.toString()).contains("t1 was stopped while it was being started");
        assertThat(interrupted).isFalse();
        assertThat(helpers).isNotEmpty().noneMatch(ProcessHandle::isAlive);
        assertThat(runtime.state().tasks.get(CONTAINER).running).isFalse();
    }

    private void endedAsStopped(final StartResult result) {
        assertThat(result)
                .as("%s", said)
                .isInstanceOfSatisfying(
                        StartResult.Failed.class,
                        failed -> {
                            assertThat(failed.reason()).isEqualTo(StartRefusal.START_FAILED);
                            assertThat(failed.detail())
                                    .containsExactly("t1 was stopped while it was being started");
                        });
        assertThat(said.toString())
                .containsOnlyOnce("porelo: t1 was stopped while it was being started");
    }

    /** Has the start wait inside its last step before the hand-over, as for a slow machine. */
    private void waitWhilePreparing() {
        runtime.state().probing =
                () -> {
                    helpers.addAll(
                            TaskLifecycle.running(
                                    context.paths().tasks().containerState(CONTAINER)));
                    preparing.countDown();
                    try {
                        goOn.await();
                    } catch (final InterruptedException ex) {
                        while (!endsOnly.getAsBoolean()) {
                            Thread.onSpinWait();
                        }
                        Thread.currentThread().interrupt();
                        throw new CalledOff(ex);
                    }
                    return new ProbeResult.Holds();
                };
    }

    /** How many stops wait for a start's end now. */
    private static long waitingStops() {
        return Thread.getAllStackTraces().values().stream()
                .filter(
                        stack ->
                                java.util.Arrays.stream(stack)
                                        .anyMatch(call -> call.getMethodName().equals("awaitEnd")))
                .count();
    }

    private static void await(final CountDownLatch latch) throws InterruptedException {
        assertThat(latch.await(60, TimeUnit.SECONDS)).isTrue();
    }

    private static <T extends @Nullable Object> CompletableFuture<T> inItsOwnThread(
            final Supplier<T> work) {
        final CompletableFuture<T> done = new CompletableFuture<>();
        Thread.ofPlatform()
                .daemon()
                .start(
                        () -> {
                            try {
                                done.complete(work.get());
                            } catch (final Throwable ex) {
                                done.completeExceptionally(ex);
                            }
                        });
        return done;
    }

    private StartResult launch(final TaskLaunch.AfterStart after) {
        return task().launch(notices(), after);
    }

    private PrintedNotices notices() {
        final PrintWriter out = new PrintWriter(said, true);
        return new PrintedNotices(out, out);
    }

    private StartSteps steps() {
        return new StartSteps(step -> {}, new PrintWriter(said, true));
    }

    private TaskLaunch task() {
        return task(steps());
    }

    private TaskLaunch task(final StartSteps steps) {
        return new TaskLaunch(
                context,
                LaunchRequest.builder()
                        .task("t1")
                        .projectFile(new DefaultProject(context).file())
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .tokenHours(8)
                        .upstream(null)
                        .noGate(false)
                        .dryRun(false)
                        .clearance("deny")
                        .keep(true)
                        .mode(TaskMode.SHELL)
                        .repository(WorkOrigin.fromCheckout(context, checkout).repository())
                        .build(),
                steps,
                new HostPerson(context),
                null);
    }

    private void git(final String... arguments) {
        final List<String> line = new ArrayList<>(List.of("git", "-C", checkout.toString()));
        line.addAll(List.of(arguments));
        new ProcessCommandRunner().runOrFail(Command.of(line));
    }

    /** This machine's git; every other program is answered by a fake. */
    private static final class RealGit extends FakeCommandRunner {

        private final ProcessCommandRunner real = new ProcessCommandRunner();

        @Override
        public CommandResult run(final Command command) {
            return GitCalls.isGit(command) ? real.run(command) : super.run(command);
        }
    }
}
