package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.fuin.porelo.app.model.AgentWaiting.Screen;
import org.fuin.porelo.app.model.TaskInventory.Activity;
import org.fuin.porelo.app.model.TaskInventory.Looked;
import org.fuin.porelo.core.process.StepLog;
import org.fuin.porelo.runtime.ContainerSummary;
import org.fuin.porelo.runtime.container.RunMark;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Tests {@link ActivityWatch}. Harm: a change nobody can read afterwards, one written twice or
 * invented, a question that never ends, or a pass that costs a program at every look.
 */
class ActivityWatchTest {

    private static final String TASK = "porelo-p_work";

    private final List<String> lines = Collections.synchronizedList(new ArrayList<>());

    private final StepLog.Installed installed = StepLog.install(StepLog.of("porelod", lines::add));

    private final Tasks tasks = new Tasks();

    private long nanos = Long.MAX_VALUE - 1_000;

    private final ActivityWatch watch =
            new ActivityWatch(new ActivityWatch.Parts(tasks, LimitFactors.DEFAULT, () -> nanos));

    @AfterEach
    void putBack() {
        installed.close();
    }

    /** Looks, a pass's interval after the look before. */
    private void look(final int times) {
        for (int i = 0; i < times; i++) {
            nanos += ActivityWatch.INTERVAL.toNanos();
            watch.look();
        }
    }

    private void look(final Activity activity, final Screen screen) {
        tasks.found.put(TASK, new Looked(activity, screen, false));
        look(1);
    }

    /** The lines from the event on. */
    private List<String> written() {
        synchronized (lines) {
            return lines.stream().map(line -> line.substring(line.indexOf("event="))).toList();
        }
    }

    private static String activity(final String state) {
        return "event=agent-activity task=" + TASK + " " + state;
    }

    private static String question(final String state) {
        return "event=agent-question task=" + TASK + " " + state;
    }

    @Test
    void eachChangeIsWrittenOnceHoweverOftenItIsLookedAt() {
        tasks.up(TASK, "aaa", 1);
        look(Activity.WORKING, Screen.NOT_WAITING);
        look(20);
        look(Activity.AT_REST, Screen.NOT_WAITING);
        look(20);
        look(Activity.WORKING, Screen.NOT_WAITING);

        assertThat(written())
                .containsExactly(activity("working"), activity("at rest"), activity("working"));
    }

    @ParameterizedTest
    @EnumSource(Activity.class)
    void everyActivityIsWrittenInTheWordsOfTaskStatus(final Activity activity) {
        tasks.up(TASK, "aaa", 1);
        look(activity, Screen.UNDECLARED);

        final String word =
                switch (activity) {
                    case WORKING -> "working";
                    case IDLE -> "idle";
                    case AT_REST -> "at rest";
                    case WAITING -> "waiting";
                    case DONE -> "done";
                    case ENDED -> "ended";
                    case DEAD -> "dead";
                    case UNKNOWN -> "unknown";
                };
        assertThat(written()).containsExactly(activity(word));
    }

    @Test
    void restSeenOnceIsNotYetWrittenAndNothingIsInventedBeforeIt() {
        tasks.up(TASK, "aaa", 1);
        tasks.found.put(TASK, new Looked(Activity.WORKING, Screen.NOT_WAITING, true));
        look(1);
        assertThat(written()).isEmpty();

        look(Activity.AT_REST, Screen.NOT_WAITING);
        assertThat(written()).containsExactly(activity("at rest"));
    }

    @Test
    void aTaskThatStandsStillAtTheFirstLookIsRememberedAndWritesNothing() {
        tasks.held.put(TASK, "aaa");
        tasks.stopped = Activity.DEAD;
        look(3);

        assertThat(written()).isEmpty();
    }

    @Test
    void aStoppedTaskEndsAsAListingSaysAndItsReturnIsFoundByItsFiles() {
        tasks.up(TASK, "aaa", 1);
        look(Activity.WORKING, Screen.UNDECLARED);
        tasks.down(TASK);
        look(2);
        tasks.up(TASK, "aaa", 2);
        tasks.changed.put(TASK, FileTime.fromMillis(2));
        look(1);

        assertThat(written())
                .containsExactly(activity("working"), activity("dead"), activity("working"));
    }

    @Test
    void aStoppedTaskWhoseFilesDidNotChangeIsFoundRunningWithinAMinute() {
        tasks.held.put(TASK, "aaa");
        look(1);
        tasks.up(TASK, "aaa", 2);
        tasks.found.put(TASK, new Looked(Activity.WORKING, Screen.UNDECLARED, false));
        look(18);
        assertThat(written()).isEmpty();

        look(3);
        assertThat(written()).containsExactly(activity("working"));
    }

    @Test
    void aTaskGoneIsDeadUnlessItsLastLineSaidDeadOrDone() {
        for (final Activity last : List.of(Activity.IDLE, Activity.DONE, Activity.DEAD)) {
            tasks.up(TASK, "aaa", 1);
            look(last, Screen.UNDECLARED);
            tasks.gone(TASK);
            look(2);
        }

        assertThat(written())
                .containsExactly(
                        activity("idle"), activity("dead"), activity("done"), activity("dead"));
        assertThat(tasks.forgotten).containsExactly(TASK, TASK, TASK);
    }

    @Test
    void aTaskMadeAgainUnderItsNameBetweenTwoLooksIsAnotherOne() {
        tasks.up(TASK, "aaa", 1);
        look(Activity.WORKING, Screen.WAITING);
        tasks.up(TASK, "bbb", 2);
        look(1);

        assertThat(written())
                .containsExactly(
                        activity("working"),
                        question("waiting"),
                        question("over"),
                        activity("dead"),
                        activity("working"),
                        question("waiting"));
    }

    @Test
    void aQuestionBeginsAndEndsOnceAndAnUnseenScreenEndsNone() {
        tasks.up(TASK, "aaa", 1);
        look(Activity.UNKNOWN, Screen.NOT_WAITING);
        look(Activity.UNKNOWN, Screen.WAITING);
        look(5);
        look(Activity.UNKNOWN, Screen.UNSEEN);
        look(Activity.UNKNOWN, Screen.UNDECLARED);
        look(Activity.UNKNOWN, Screen.WAITING);
        look(Activity.UNKNOWN, Screen.UNSEEN);
        look(Activity.UNKNOWN, Screen.NOT_WAITING);
        look(5);

        assertThat(written())
                .containsExactly(activity("unknown"), question("waiting"), question("over"));
    }

    @Test
    void aTaskThatAsksAtTheFirstLookIsWaitingAndAChangeOfBothIsTwoLines() {
        tasks.up(TASK, "aaa", 1);
        look(Activity.UNKNOWN, Screen.WAITING);
        look(Activity.WORKING, Screen.NOT_WAITING);

        assertThat(written())
                .containsExactly(
                        activity("unknown"),
                        question("waiting"),
                        activity("working"),
                        question("over"));
    }

    @Test
    void aTaskWithoutAScreenToReadNeverWritesAQuestion() {
        tasks.up(TASK, "aaa", 1);
        look(Activity.WORKING, Screen.UNDECLARED);
        look(Activity.IDLE, Screen.UNSEEN);
        tasks.down(TASK);
        look(1);

        assertThat(written()).noneMatch(line -> line.contains("agent-question"));
    }

    @Test
    void aQuestionEndsWithItsTaskHoweverThatEnds() {
        final Map<String, Runnable> ends =
                new TreeMap<>(
                        Map.of(
                                "stopped", () -> tasks.down(TASK),
                                "gone", () -> tasks.gone(TASK),
                                "run ended",
                                        () ->
                                                tasks.found.put(
                                                        TASK,
                                                        new Looked(
                                                                Activity.ENDED,
                                                                Screen.WAITING,
                                                                false))));
        ends.forEach(
                (how, end) -> {
                    tasks.gone(TASK);
                    look(1);
                    tasks.up(TASK, "aaa", 1);
                    look(Activity.UNKNOWN, Screen.WAITING);
                    lines.clear();
                    end.run();
                    look(3);
                    assertThat(written())
                            .as(how)
                            .filteredOn(line -> line.contains("agent-question"))
                            .containsExactly(question("over"));
                });
    }

    @Test
    void aScreenUnreadForOneLookChangesNothingAndForTwoIsUnknown() {
        tasks.up(TASK, "aaa", 1);
        look(Activity.AT_REST, Screen.NOT_WAITING);
        look(Activity.UNKNOWN, Screen.UNSEEN);
        look(Activity.AT_REST, Screen.NOT_WAITING);
        assertThat(written()).containsExactly(activity("at rest"));

        look(Activity.UNKNOWN, Screen.UNSEEN);
        look(1);
        assertThat(written()).containsExactly(activity("at rest"), activity("unknown"));
    }

    @Test
    void aScreenNotTriedAgainIsNoSecondUnreadLook() {
        tasks.up(TASK, "aaa", 1);
        look(Activity.AT_REST, Screen.NOT_WAITING);
        look(Activity.UNKNOWN, Screen.UNSEEN);
        tasks.found.put(TASK, new Looked(Activity.UNKNOWN, Screen.UNSEEN, true));
        look(10);
        assertThat(written()).containsExactly(activity("at rest"));

        look(Activity.UNKNOWN, Screen.UNSEEN);
        assertThat(written())
                .as("the next one tried is the second")
                .containsExactly(activity("at rest"), activity("unknown"));
    }

    @Test
    void aLookThatFailsWritesNoChangeAndTheNextOneGoesOn() {
        tasks.up(TASK, "aaa", 1);
        look(Activity.WORKING, Screen.WAITING);
        final List<String> before = written();
        for (final Throwable failure :
                List.of(
                        new IOException("no directory"),
                        new IllegalStateException("no answer"),
                        new StackOverflowError())) {
            tasks.failing = failure;
            look(2);
            assertThat(written()).as(failure.toString()).isEqualTo(before);
        }
        tasks.failing = null;
        look(Activity.IDLE, Screen.WAITING);

        assertThat(written()).hasSize(3).endsWith(activity("idle"));
    }

    @Test
    void aRuntimeThatDoesNotAnswerEndsNoTaskAndIsSoonAskedOnlyOnceAMinute() {
        tasks.up(TASK, "aaa", 1);
        look(Activity.WORKING, Screen.WAITING);
        final List<String> before = written();
        tasks.programs = 0;
        tasks.listing =
                () -> {
                    throw new IllegalStateException("no answer");
                };
        tasks.down(TASK);
        look(60);

        assertThat(written()).as("a failed listing ends nothing").isEqualTo(before);
        assertThat(tasks.programs).as("listings in three minutes").isBetween(3, 5);

        tasks.listing = () -> Map.of();
        look(21);
        assertThat(written()).endsWith(question("over"), activity("dead"));
    }

    @Test
    void aTaskWithoutAnAnswerSlowsOnlyItself() {
        tasks.up("porelo-p_lost", "bbb", 1);
        tasks.unanswered = "porelo-p_lost";
        look(4);
        tasks.up(TASK, "aaa", 2);
        look(1);
        assertThat(written()).as("a new one is found at once").containsExactly(activity("working"));
        tasks.down(TASK);
        look(1);
        assertThat(written()).as("and so is its end").endsWith(activity("dead"));

        tasks.gone(TASK);
        look(1);
        tasks.programs = 0;
        look(60);
        assertThat(tasks.programs).as("two for each try, in three minutes").isBetween(4, 8);
    }

    @Test
    void stoppedTasksShareOneListingAMinute() {
        for (int i = 0; i < 5; i++) {
            tasks.held.put("porelo-p_t" + i, "aa" + i);
            look(3);
        }
        tasks.programs = 0;
        look(200);

        assertThat(tasks.programs).as("in ten minutes").isBetween(9, 11);
    }

    @Test
    void aTaskMadeAgainWhileTheRuntimeIsAskedIsLeftForTheNextLook() {
        tasks.held.put(TASK, "aaa");
        tasks.listing =
                () -> {
                    tasks.up(TASK, "bbb", 2);
                    return tasks.listed();
                };
        look(1);
        assertThat(written()).as("not the one that was listed").isEmpty();

        look(3);
        assertThat(written()).containsExactly(activity("working"));
    }

    @Test
    void whereTasksAreNoProcessesOfThisMachineTheyAreLookedAtAndAskedAboutOnceAMinute() {
        tasks.processes = false;
        tasks.up(TASK, "aaa", 1);
        look(Activity.WORKING, Screen.NOT_WAITING);
        look(Activity.WORKING, Screen.WAITING);
        look(Activity.AT_REST, Screen.NOT_WAITING);
        assertThat(written())
                .containsExactly(
                        activity("working"),
                        question("waiting"),
                        activity("at rest"),
                        question("over"));

        tasks.programs = 0;
        look(200);
        assertThat(tasks.programs).as("a listing and a run, in ten minutes").isBetween(18, 22);

        tasks.down(TASK);
        look(21);
        assertThat(written()).endsWith(activity("dead"));
    }

    @ParameterizedTest
    @EnumSource(
            value = Activity.class,
            names = {"WORKING", "IDLE", "DONE"})
    void aScreenUnreadForOneLookChangesNothingThoughTheLogTellsMore(final Activity log) {
        tasks.up(TASK, "aaa", 1);
        look(Activity.AT_REST, Screen.NOT_WAITING);
        look(log, Screen.UNSEEN);
        look(Activity.AT_REST, Screen.NOT_WAITING);
        assertThat(written()).containsExactly(activity("at rest"));
    }

    @Test
    void oneTaskTheRuntimeCannotTellAboutHidesNoOther() {
        for (int i = 0; i < 5; i++) {
            tasks.up("porelo-p_t" + i, "aa" + i, i);
        }
        tasks.unanswered = "porelo-p_t2";
        look(1);

        assertThat(written())
                .hasSize(4)
                .noneMatch(line -> line.contains("porelo-p_t2"))
                .allMatch(line -> line.endsWith("working"));
    }

    @Test
    void theProcessTableIsAskedOnceALookForAllTasksAndNoProgramRunsForTasksThatStay() {
        for (int i = 0; i < 5; i++) {
            tasks.up("porelo-p_t" + i, "aa" + i, i);
        }
        look(1);
        assertThat(tasks.programs).as("one listing, and each new task's run").isEqualTo(6);
        assertThat(tasks.tableReads).as("no run is known yet").isZero();

        tasks.programs = 0;
        look(200);

        assertThat(tasks.tableReads).as("one for all, each look").isEqualTo(200);
        assertThat(tasks.programs).as("ten minutes of tasks that stay").isZero();
    }

    @Test
    void withoutATaskNothingIsAskedOfTheRuntimeOrTheProcessTable() {
        look(200);

        assertThat(tasks.programs + tasks.tableReads).isZero();
    }

    @Test
    void theEndOfTheDaemonWaitsForTheLookAndCutsOffWhatItWouldWrite() throws Exception {
        tasks.up(TASK, "aaa", 1);
        look(Activity.WORKING, Screen.WAITING);
        final List<String> before = written();
        final CountDownLatch reached = new CountDownLatch(1);
        tasks.listing =
                () -> {
                    reached.countDown();
                    try {
                        Thread.sleep(Duration.ofMinutes(1));
                    } catch (final InterruptedException ex) {
                        // As the runner leaves it: the thread interrupted, and nothing listed.
                        Thread.currentThread().interrupt();
                    }
                    return Map.of();
                };
        tasks.down(TASK);
        watch.start();
        assertThat(reached.await(30, TimeUnit.SECONDS)).as("it looks").isTrue();
        final Thread looking = tasks.looking;

        watch.close();

        assertThat(looking.isAlive()).as("the look has ended").isFalse();
        assertThat(written()).as("the daemon's end is no task's").isEqualTo(before);
    }

    @Test
    void anInterruptWhileTheDaemonRunsEndsNoWatch() throws Exception {
        tasks.up(TASK, "aaa", 1);
        final ActivityWatch started =
                new ActivityWatch(
                        new ActivityWatch.Parts(tasks, LimitFactors.DEFAULT, System::nanoTime));
        final CountDownLatch looks = new CountDownLatch(2);
        tasks.looks = looks;
        started.start();
        try {
            while (looks.getCount() == 2) {
                Thread.onSpinWait();
            }
            tasks.looking.interrupt();
            assertThat(looks.await(30, TimeUnit.SECONDS)).as("it looks again").isTrue();
        } finally {
            started.close();
        }
    }

    @Test
    void theEndWaitsForALookAsLongAsTheMachinesFactorSays() throws Exception {
        final CountDownLatch reached = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        tasks.up(TASK, "aaa", 1);
        tasks.listing =
                () -> {
                    reached.countDown();
                    boolean released = false;
                    while (!released) {
                        try {
                            release.await();
                            released = true;
                        } catch (final InterruptedException ex) {
                            // A look that does not heed the interrupt.
                            continue;
                        }
                    }
                    return Map.of();
                };
        final ActivityWatch quick =
                new ActivityWatch(
                        new ActivityWatch.Parts(
                                tasks,
                                LimitFactors.parse(
                                        "services=1.0,machines=0.1,polling=1.0,retries=1.0"),
                                System::nanoTime));
        quick.start();
        try {
            assertThat(reached.await(30, TimeUnit.SECONDS)).isTrue();
            final long began = System.nanoTime();
            quick.close();
            assertThat(Duration.ofNanos(System.nanoTime() - began))
                    .as("half a second, not five")
                    .isLessThan(Duration.ofSeconds(4));
            assertThat(tasks.looking.isAlive()).as("the look goes on").isTrue();
        } finally {
            release.countDown();
        }
    }

    @Test
    void anEndDuringTheStartWaitsUntilTheLookIsKnown() throws Exception {
        final Thread closing = Thread.ofPlatform().daemon().unstarted(watch::close);
        // The start holds the watch from before its thread runs until it is known.
        synchronized (watch) {
            closing.start();
            while (closing.getState() != Thread.State.BLOCKED && closing.isAlive()) {
                Thread.onSpinWait();
            }
            assertThat(closing.isAlive()).as("the end waits for the start").isTrue();
        }
        closing.join();
    }

    @Test
    void aStartAfterTheEndLooksAtNothing() throws Exception {
        watch.close();
        watch.start();

        Thread.sleep(200);
        assertThat(tasks.looking).as("no look began").isNull();
    }

    /** Tasks as a test sets them, counting what each look asks. */
    private static final class Tasks implements ActivityWatch.Machine {

        private final Map<String, String> held = new TreeMap<>();

        private final Map<String, RunMark> runs = new HashMap<>();

        private final Map<String, FileTime> changed = new HashMap<>();

        private final Map<String, Looked> found = new HashMap<>();

        private final List<String> forgotten = new ArrayList<>();

        private Activity stopped = Activity.DEAD;

        private Supplier<Map<String, ContainerSummary>> listing = this::listed;

        private String unanswered = "";

        private Throwable failing;

        private int programs;

        private int tableReads;

        private boolean processes = true;

        private volatile Thread looking;

        private volatile CountDownLatch looks = new CountDownLatch(0);

        void up(final String task, final String id, final int run) {
            held.put(task, id);
            runs.put(task, new RunMark(id + "/" + run));
        }

        void down(final String task) {
            runs.remove(task);
        }

        void gone(final String task) {
            held.remove(task);
            runs.remove(task);
        }

        private Map<String, ContainerSummary> listed() {
            final Map<String, ContainerSummary> listed = new HashMap<>();
            held.keySet()
                    .forEach(
                            task ->
                                    listed.put(
                                            task,
                                            new ContainerSummary(
                                                    task,
                                                    runs.containsKey(task) ? "Up" : "Exited (0)",
                                                    "",
                                                    "p",
                                                    "guarded",
                                                    null,
                                                    null,
                                                    null,
                                                    held.get(task))));
            return listed;
        }

        @Override
        public Map<String, String> held() throws IOException {
            looking = Thread.currentThread();
            looks.countDown();
            return switch (failing) {
                case null -> new TreeMap<>(held);
                case IOException ex -> throw ex;
                case RuntimeException ex -> throw ex;
                case Error ex -> throw ex;
                default -> throw new AssertionError(failing);
            };
        }

        @Override
        public FileTime changed(final String container) {
            return changed.get(container);
        }

        @Override
        public Optional<Set<RunMark>> goingOn(final Collection<RunMark> asked) {
            if (!processes) {
                return Optional.empty();
            }
            tableReads++;
            final Set<RunMark> goingOn = new HashSet<>(asked);
            goingOn.retainAll(runs.values());
            return Optional.of(goingOn);
        }

        @Override
        public Map<String, ContainerSummary> containers() {
            programs++;
            return listing.get();
        }

        @Override
        public Optional<RunMark> run(final String container) {
            programs++;
            if (container.equals(unanswered)) {
                throw new IllegalStateException("no answer");
            }
            return Optional.ofNullable(runs.get(container));
        }

        @Override
        public Set<String> sessionsEnded(final List<ContainerSummary> running) {
            return Set.of();
        }

        @Override
        public Looked look(final ContainerSummary running, final boolean sessionEnded) {
            return found.getOrDefault(
                    running.name(), new Looked(Activity.WORKING, Screen.UNDECLARED, false));
        }

        @Override
        public Activity stopped(final String container) {
            return stopped;
        }

        @Override
        public void forget(final String container) {
            forgotten.add(container);
        }

        @Override
        public void forgetGone() {}
    }
}
