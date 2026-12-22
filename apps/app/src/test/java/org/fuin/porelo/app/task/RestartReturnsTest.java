package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

/**
 * Pins what the person's Go on after a restart of the host brings back: the unattended tasks the
 * restart interrupted, once each, and nothing a person stopped, ended or drives.
 */
@ExtendWith({OwnPorelo.class, NoPodman.class})
class RestartReturnsTest {

    private static final String OTHER_BOOT = "66666666-7777-8888-9999-000000000000";

    static final String UNATTENDED = "porelo-p-night";

    static final String DRIVEN = "porelo-p-day";

    static final String STOPPED = "porelo-p-stopped";

    private static final String SECOND = "porelo-p-late";

    private final FakeCommandRunner runner = new FakeCommandRunner();

    /** Starts a task again as a fake, counting the calls. */
    private static final class Starts implements RestartReturns.Starter {

        private final List<String> started = Collections.synchronizedList(new ArrayList<>());

        private final RestartReturns.Outcome outcome;

        Starts(final RestartReturns.Outcome outcome) {
            this.outcome = outcome;
        }

        @Override
        public RestartReturns.Outcome start(final TaskInventory.Task task) {
            started.add(task.name());
            return outcome;
        }
    }

    @Test
    void goOnBringsBackTheInterruptedUnattendedTaskAloneAndOnce(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = restarted(dir);
        final StartsHolds holds = new StartsHolds(context);
        final String id = holds.holds().getFirst().id();

        assertThat(holds.lift(StartsHolds.RESTART, id, "test"))
                .isEqualTo(StartsHolds.Lifted.LIFTED);
        assertThat(holds.listed())
                .as("the stopped task is not listed")
                .containsExactlyInAnyOrder(UNATTENDED, DRIVEN);

        final Starts starts = new Starts(new RestartReturns.Outcome(true, ""));
        new RestartReturns(context).bringBack(starts);
        new RestartReturns(context).bringBack(starts);

        assertThat(starts.started)
                .as("the driven one waits for its person")
                .containsExactly(UNATTENDED);
        final Map<String, RestartReturns.Standing> standings =
                new RestartReturns(context)
                        .standings(new TaskInventory(TaskInventory.Parts.of(context)).tasks());
        assertThat(standings.get(UNATTENDED).state()).isEqualTo(RestartReturns.State.BACK);
        assertThat(standings.get(UNATTENDED).resumedAt()).isNotNull();
        assertThat(standings.get(DRIVEN).state()).isEqualTo(RestartReturns.State.PERSON);
        assertThat(standings).doesNotContainKey(STOPPED);
        assertThat(org.fuin.porelo.app.base.EventLog.of(context).entries(null))
                .as("the event of a task back names the task")
                .anyMatch(
                        event ->
                                org.fuin.porelo.app.base.EventLog.TASK_BACK.equals(
                                                event.get("kind"))
                                        && UNATTENDED.equals(event.get("task")));
        assertThat(new TaskRunRecords(context).current(UNATTENDED))
                .as("the record keeps it, through a restart of porelod")
                .containsEntry("afterRestart", "BACK")
                .containsKey("resumedAt")
                .doesNotContainKey("endedAt");
    }

    @Test
    void beforeGoOnTheInterruptedTaskIsHeldAndTheDrivenOneThePersons(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = restarted(dir);

        final Map<String, RestartReturns.Standing> standings =
                new RestartReturns(context)
                        .standings(new TaskInventory(TaskInventory.Parts.of(context)).tasks());

        assertThat(standings.get(UNATTENDED).state()).isEqualTo(RestartReturns.State.HELD);
        assertThat(standings.get(DRIVEN).state()).isEqualTo(RestartReturns.State.PERSON);
        assertThat(standings).doesNotContainKey(STOPPED);
    }

    @Test
    void aTaskStoppedAfterTheRestartAndBeforeGoOnDoesNotComeBack(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = restarted(dir);
        new TaskRunRecords(context).stopped(UNATTENDED);

        final StartsHolds holds = new StartsHolds(context);
        holds.lift(StartsHolds.RESTART, holds.holds().getFirst().id(), "test");
        final Starts starts = new Starts(new RestartReturns.Outcome(true, ""));
        new RestartReturns(context).bringBack(starts);

        assertThat(holds.listed()).doesNotContain(UNATTENDED);
        assertThat(starts.started).isEmpty();
    }

    @Test
    void aTaskStoppedWhileItWaitsLeavesTheListAndDoesNotComeBack(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = restarted(dir);
        final StartsHolds holds = new StartsHolds(context);
        holds.lift(StartsHolds.RESTART, holds.holds().getFirst().id(), "test");
        new TaskRunRecords(context).stopped(UNATTENDED);

        final Starts starts = new Starts(new RestartReturns.Outcome(true, ""));
        new RestartReturns(context).bringBack(starts);

        assertThat(starts.started).isEmpty();
        assertThat(new RestartReturns(context).waiting()).isFalse();
    }

    @Test
    void twoPassesAtOnceBringEachTaskBackOnce(@TempDir Path dir) throws Exception {
        final PoreloContext context = restarted(dir);
        final StartsHolds holds = new StartsHolds(context);
        holds.lift(StartsHolds.RESTART, holds.holds().getFirst().id(), "test");
        final Starts starts = new Starts(new RestartReturns.Outcome(true, ""));
        final CountDownLatch together = new CountDownLatch(4);
        final ExecutorService threads = Executors.newFixedThreadPool(4);
        try {
            final List<Future<List<String>>> passes = new ArrayList<>();
            for (int each = 0; each < 4; each++) {
                passes.add(
                        threads.submit(
                                () -> {
                                    together.countDown();
                                    together.await();
                                    return new RestartReturns(context).bringBack(starts);
                                }));
            }
            for (final Future<List<String>> pass : passes) {
                pass.get();
            }
        } finally {
            threads.shutdownNow();
        }

        assertThat(starts.started).containsExactly(UNATTENDED);
    }

    @Test
    void aTaskThatCannotComeBackIsNamedWithItsReasonAndNotTriedAgain(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = restarted(dir);
        final StartsHolds holds = new StartsHolds(context);
        holds.lift(StartsHolds.RESTART, holds.holds().getFirst().id(), "test");
        final Starts starts = new Starts(new RestartReturns.Outcome(false, "its image is gone"));

        new RestartReturns(context).bringBack(starts);
        new RestartReturns(context).bringBack(starts);

        assertThat(starts.started).containsExactly(UNATTENDED);
        assertThat(
                        new RestartReturns(context)
                                .standings(
                                        new TaskInventory(TaskInventory.Parts.of(context)).tasks())
                                .get(UNATTENDED))
                .isEqualTo(
                        new RestartReturns.Standing(
                                RestartReturns.State.NOT_BACK, "its image is gone", null));
    }

    @Test
    void aTaskWhoseCertificateEndedIsNotBackWithThatReason(@TempDir Path dir) throws Exception {
        final PoreloContext context = restarted(dir);
        org.fuin.porelo.app.model.TaskState.certifiedUntil(
                context.paths().tasks().taskRecord(UNATTENDED),
                Instant.parse("2026-01-01T00:00:00Z"));
        final StartsHolds holds = new StartsHolds(context);
        holds.lift(StartsHolds.RESTART, holds.holds().getFirst().id(), "test");
        final Starts starts = new Starts(new RestartReturns.Outcome(true, ""));

        new RestartReturns(context).bringBack(starts);

        assertThat(starts.started).isEmpty();
        final RestartReturns.Standing standing =
                new RestartReturns(context)
                        .standings(new TaskInventory(TaskInventory.Parts.of(context)).tasks())
                        .get(UNATTENDED);
        assertThat(standing.state()).isEqualTo(RestartReturns.State.NOT_BACK);
        assertThat(standing.why()).contains("certificate ended at 2026-01-01T00:00:00Z");
    }

    @Test
    void aTaskStoppedWhileAnEarlierOneComesBackIsNeverStarted(@TempDir Path dir) throws Exception {
        final PoreloContext context = restarted(dir);
        second(context);
        final StartsHolds holds = new StartsHolds(context);
        holds.lift(StartsHolds.RESTART, holds.holds().getFirst().id(), "test");
        final List<String> started = new ArrayList<>();

        new RestartReturns(context)
                .bringBack(
                        task -> {
                            started.add(task.name());
                            try {
                                // The person stops the other one while this one comes back.
                                new TaskRunRecords(context).stopped(SECOND);
                            } catch (IOException ex) {
                                throw new java.io.UncheckedIOException(ex);
                            }
                            return new RestartReturns.Outcome(true, "");
                        });

        assertThat(started)
                .as("the stopped one is read again before it is claimed")
                .containsExactly(UNATTENDED);
        assertThat(new TaskRunRecords(context).current(SECOND))
                .as("it left the list, so its record keeps no waiting")
                .doesNotContainKey("afterRestart");
    }

    @Test
    void aSymlinkInPlaceOfTheListIsRefused(@TempDir Path dir) throws Exception {
        final PoreloContext context = restarted(dir);
        final StartsHolds holds = new StartsHolds(context);
        holds.lift(StartsHolds.RESTART, holds.holds().getFirst().id(), "test");
        final Path list = context.paths().tasks().afterRestart();
        final Path elsewhere = Files.move(list, dir.resolve("elsewhere.json"));
        Files.createSymbolicLink(list, elsewhere);
        final Starts starts = new Starts(new RestartReturns.Outcome(true, ""));

        assertThatThrownBy(() -> new RestartReturns(context).bringBack(starts))
                .isInstanceOf(IOException.class);

        assertThat(starts.started).isEmpty();
    }

    @Test
    void aListOfAnotherBootBringsNothingBack(@TempDir Path dir) throws Exception {
        final PoreloContext context = restarted(dir);
        final StartsHolds holds = new StartsHolds(context);
        holds.lift(StartsHolds.RESTART, holds.holds().getFirst().id(), "test");
        edited(context, list -> list.put("boot", OTHER_BOOT));
        final Starts starts = new Starts(new RestartReturns.Outcome(true, ""));

        new RestartReturns(context).bringBack(starts);

        assertThat(starts.started).isEmpty();
        assertThat(new RestartReturns(context).waiting()).isFalse();
    }

    @Test
    void aListedTaskThatTheRestartDidNotInterruptIsNotStarted(@TempDir Path dir) throws Exception {
        final PoreloContext context = restarted(dir);
        final StartsHolds holds = new StartsHolds(context);
        holds.lift(StartsHolds.RESTART, holds.holds().getFirst().id(), "test");
        // A crafted list names a driven task, whose record is open, as waiting.
        edited(context, list -> entry(list, DRIVEN).put("state", "WAITING"));
        final Starts starts = new Starts(new RestartReturns.Outcome(true, ""));

        new RestartReturns(context).bringBack(starts);

        assertThat(starts.started).containsExactly(UNATTENDED);
    }

    @Test
    void aLiftThatCannotBeKeptLeavesNoListAndNoStanding(@TempDir Path dir) throws Exception {
        final PoreloContext context = restarted(dir);
        final StartsHolds holds = new StartsHolds(context);
        final String id = holds.holds().getFirst().id();
        final Path kept = context.paths().tasks().startsLetGo();
        // The lift's own file cannot be staged: a directory stands where it would be written.
        Files.createDirectories(kept.resolveSibling(kept.getFileName() + ".new"));

        assertThatThrownBy(() -> holds.lift(StartsHolds.RESTART, id, "test"))
                .isInstanceOf(IOException.class);

        assertThat(context.paths().tasks().afterRestart()).doesNotExist();
        assertThat(new TaskRunRecords(context).current(UNATTENDED))
                .doesNotContainKey("afterRestart");
        assertThat(new StartsHolds(context).holds()).as("the hold stands").hasSize(1);
    }

    @Test
    void recordsAnswerTheStandingListDoesWhileTheHoldStands(@TempDir Path dir) throws Exception {
        final PoreloContext context = restarted(dir);

        final List<Map<String, Object>> records =
                new TaskRunRecords(context).since("p", Instant.EPOCH);

        assertThat(records)
                .filteredOn(record -> UNATTENDED.equals(record.get("task")))
                .singleElement()
                .satisfies(record -> assertThat(record).containsEntry("afterRestart", "HELD"));
        assertThat(records)
                .filteredOn(record -> DRIVEN.equals(record.get("task")))
                .singleElement()
                .satisfies(record -> assertThat(record).containsEntry("afterRestart", "PERSON"));
        assertThat(records)
                .filteredOn(record -> STOPPED.equals(record.get("task")))
                .singleElement()
                .satisfies(record -> assertThat(record).doesNotContainKey("afterRestart"));
    }

    @Test
    void aClaimantThatIsGoneAndATaskThatRunsSettleAsBackAndStayOnTheList(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = restarted(dir);
        final StartsHolds holds = new StartsHolds(context);
        holds.lift(StartsHolds.RESTART, holds.holds().getFirst().id(), "test");
        edited(
                context,
                list -> {
                    final Map<String, Object> entry = entry(list, UNATTENDED);
                    entry.put("state", "BRINGING");
                    entry.put("pid", "2147483646");
                    entry.put("processStart", "");
                });
        // The claimant died after the container came up.
        runner.answering(
                "ps",
                row(UNATTENDED, "1").replace("Exited (137)", "Up 2 minutes")
                        + row(DRIVEN, "2")
                        + row(STOPPED, "3"));
        final Starts starts = new Starts(new RestartReturns.Outcome(true, ""));

        new RestartReturns(context).bringBack(starts);

        assertThat(starts.started).as("it is not started a second time").isEmpty();
        final RestartReturns.Standing standing =
                new RestartReturns(context)
                        .standings(new TaskInventory(TaskInventory.Parts.of(context)).tasks())
                        .get(UNATTENDED);
        assertThat(standing).isNotNull();
        assertThat(standing.state()).isEqualTo(RestartReturns.State.BACK);
        assertThat(standing.resumedAt()).isNotNull();
    }

    @Test
    void aTaskRemovedWhileItWaitsDoesNotComeBack(@TempDir Path dir) throws Exception {
        final PoreloContext context = restarted(dir);
        final StartsHolds holds = new StartsHolds(context);
        holds.lift(StartsHolds.RESTART, holds.holds().getFirst().id(), "test");
        new TaskRunRecords(context).removed(UNATTENDED);
        runner.answering("ps", row(DRIVEN, "2") + row(STOPPED, "3"));
        final Starts starts = new Starts(new RestartReturns.Outcome(true, ""));

        new RestartReturns(context).bringBack(starts);

        assertThat(starts.started).isEmpty();
        assertThat(new RestartReturns(context).waiting()).isFalse();
    }

    @Test
    void aTaskWithNoRecordIsNotBackWithItsReasonAndItsEvent(@TempDir Path dir) throws Exception {
        final PoreloContext context = restarted(dir);
        Files.delete(context.paths().tasks().workRecord(UNATTENDED));
        assertThat(
                        new RestartReturns(context)
                                .standings(
                                        new TaskInventory(TaskInventory.Parts.of(context)).tasks())
                                .get(UNATTENDED)
                                .state())
                .as("before Go on it reads as it will after")
                .isEqualTo(RestartReturns.State.NOT_BACK);

        final StartsHolds holds = new StartsHolds(context);
        holds.lift(StartsHolds.RESTART, holds.holds().getFirst().id(), "test");

        final RestartReturns.Standing standing =
                new RestartReturns(context)
                        .standings(new TaskInventory(TaskInventory.Parts.of(context)).tasks())
                        .get(UNATTENDED);
        assertThat(standing.state()).isEqualTo(RestartReturns.State.NOT_BACK);
        assertThat(standing.why()).contains("nothing recorded its run");
        assertThat(org.fuin.porelo.app.base.EventLog.of(context).entries(null))
                .as("the event of a task not brought back")
                .anyMatch(
                        event ->
                                org.fuin.porelo.app.base.EventLog.TASK_NOT_BACK.equals(
                                                event.get("kind"))
                                        && UNATTENDED.equals(event.get("task")));
    }

    @Test
    void aTaskThatNeedsTheVaultWaitsWithItsReasonAndComesBackAfterTheUnlock(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = restarted(dir);
        new org.fuin.porelo.app.taskstate.TaskHelpers(
                        List.of(
                                new org.fuin.porelo.app.taskstate.TaskHelpers.Helper(
                                        "gate",
                                        List.of("echo", "marker"),
                                        Map.of(),
                                        org.fuin.porelo.app.taskstate.TaskHelpers.BEFORE)))
                .writeTo(context.paths().tasks().taskRecord(UNATTENDED));
        // A vault that is there and that nothing opens.
        final Path vault = context.paths().vault().vaultFile();
        Files.createDirectories(vault.getParent());
        context.vault().write(Map.of(), "test passphrase".toCharArray());
        final StartsHolds holds = new StartsHolds(context);
        holds.lift(StartsHolds.RESTART, holds.holds().getFirst().id(), "test");
        final Starts starts = new Starts(new RestartReturns.Outcome(true, ""));

        new RestartReturns(context).bringBack(starts);

        assertThat(starts.started).as("the vault is locked").isEmpty();
        final RestartReturns.Standing waiting =
                new RestartReturns(context)
                        .standings(new TaskInventory(TaskInventory.Parts.of(context)).tasks())
                        .get(UNATTENDED);
        assertThat(waiting.state()).isEqualTo(RestartReturns.State.WAITING);
        assertThat(waiting.why()).contains("vault");
        assertThat(new TaskRunRecords(context).current(UNATTENDED))
                .as("the record keeps the reason too")
                .containsEntry("afterRestart", "WAITING")
                .extractingByKey("afterRestartWhy")
                .asString()
                .contains("vault");
        assertThat(new RestartReturns(context).waiting()).isTrue();

        // The unlock: nothing keeps the vault shut for the task any more.
        Files.delete(vault);
        new RestartReturns(context).bringBack(starts);

        assertThat(starts.started).containsExactly(UNATTENDED);
    }

    @Test
    void aSecondRestartKeepsTheTasksWaitingAndNothingComesBack(@TempDir Path dir) throws Exception {
        final PoreloContext context = restarted(dir);
        final StartsHolds holds = new StartsHolds(context);
        holds.lift(StartsHolds.RESTART, holds.holds().getFirst().id(), "test");
        // Another restart before the pass: this boot is none the person let go on.
        Files.writeString(
                context.paths().tasks().startsLetGo(),
                "{\"boot\": \"" + OTHER_BOOT + "\", \"initStart\": 1}");
        assertThat(new StartsHolds(context).holds()).hasSize(1);
        final Starts starts = new Starts(new RestartReturns.Outcome(true, ""));

        new RestartReturns(context).bringBack(starts);

        assertThat(starts.started).isEmpty();
        assertThat(new RestartReturns(context).waiting())
                .as("no pass is worth starting while the hold stands")
                .isFalse();
    }

    @Test
    void twoLiftsAtOnceLiftTheHoldOnceAndBringEachTaskBackOnce(@TempDir Path dir) throws Exception {
        final PoreloContext context = restarted(dir);
        final String id = new StartsHolds(context).holds().getFirst().id();
        final Starts starts = new Starts(new RestartReturns.Outcome(true, ""));
        final CountDownLatch together = new CountDownLatch(2);
        final ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            final List<Future<StartsHolds.Lifted>> lifts = new ArrayList<>();
            for (int each = 0; each < 2; each++) {
                lifts.add(
                        threads.submit(
                                () -> {
                                    together.countDown();
                                    together.await();
                                    final StartsHolds mine = new StartsHolds(context);
                                    final StartsHolds.Lifted lifted =
                                            mine.lift(StartsHolds.RESTART, id, "test");
                                    new RestartReturns(context).bringBack(starts);
                                    return lifted;
                                }));
            }
            final List<StartsHolds.Lifted> results = new ArrayList<>();
            for (final Future<StartsHolds.Lifted> lift : lifts) {
                results.add(lift.get());
            }
            assertThat(results)
                    .containsExactlyInAnyOrder(
                            StartsHolds.Lifted.LIFTED, StartsHolds.Lifted.NOT_HELD);
        } finally {
            threads.shutdownNow();
        }

        assertThat(starts.started).containsExactly(UNATTENDED);
    }

    @Test
    void aPassBlockedInsideAStartIsNotJoinedByAnotherAndTheTaskIsBroughtBackOnce(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = restarted(dir);
        final StartsHolds holds = new StartsHolds(context);
        holds.lift(StartsHolds.RESTART, holds.holds().getFirst().id(), "test");
        final CountDownLatch inside = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final List<String> started = Collections.synchronizedList(new ArrayList<>());
        final RestartReturns.Starter blocking =
                task -> {
                    started.add(task.name());
                    inside.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                    return new RestartReturns.Outcome(true, "");
                };
        final ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            final Future<List<String>> first =
                    threads.submit(() -> new RestartReturns(context).bringBack(blocking));
            inside.await();

            // The first pass sits inside its start, its claim written: a second finds it claimed.
            final Starts second = new Starts(new RestartReturns.Outcome(true, ""));
            new RestartReturns(context).bringBack(second);
            assertThat(second.started).isEmpty();

            release.countDown();
            assertThat(first.get()).containsExactly(UNATTENDED);
        } finally {
            release.countDown();
            threads.shutdownNow();
        }

        assertThat(started).containsExactly(UNATTENDED);
    }

    /** Rewrites the list the lift kept, as a crash or another hand might have left it. */
    private static void edited(
            final PoreloContext context,
            final java.util.function.Consumer<Map<String, Object>> edit)
            throws IOException {
        final Path file = context.paths().tasks().afterRestart();
        @SuppressWarnings("unchecked")
        final Map<String, Object> list =
                (Map<String, Object>)
                        org.fuin.porelo.contracts.base.Json.parseExact(Files.readString(file));
        edit.accept(list);
        Files.writeString(file, org.fuin.porelo.contracts.base.Json.write(list));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> entry(final Map<String, Object> list, final String task) {
        return (Map<String, Object>) ((Map<String, Object>) list.get("tasks")).get(task);
    }

    /** A second unattended task that the restart interrupted, listed after the first. */
    private void second(final PoreloContext context) throws IOException {
        runner.answering(
                "ps",
                row(UNATTENDED, "1") + row(SECOND, "4") + row(DRIVEN, "2") + row(STOPPED, "3"));
        saved(context, SECOND, "unattended");
        record(context, SECOND, false);
    }

    /**
     * An account after a restart of the host: one unattended task and one driven task were running
     * (records open), one was stopped before; none of their containers runs, and the runtime
     * directory is gone.
     */
    private PoreloContext restarted(final Path dir) throws IOException {
        return restarted(runner, dir);
    }

    static PoreloContext restarted(final FakeCommandRunner runner, final Path dir)
            throws IOException {
        final PoreloContext context = StartRunPinTest.context(runner, dir);
        runner.answering("ps", row(UNATTENDED, "1") + row(DRIVEN, "2") + row(STOPPED, "3"));
        saved(context, UNATTENDED, "unattended");
        saved(context, DRIVEN, "agent");
        saved(context, STOPPED, "unattended");
        record(context, UNATTENDED, false);
        record(context, DRIVEN, false);
        record(context, STOPPED, true);
        final Path kept = context.paths().tasks().startsLetGo();
        Files.createDirectories(kept.getParent());
        Files.writeString(kept, "{\"boot\": \"" + OTHER_BOOT + "\", \"initStart\": 1}");
        return context;
    }

    static String row(final String name, final String id) {
        return name + "\tExited (137)\t\t\tp\tguarded\tr\t\t" + id.repeat(12) + "\n";
    }

    static void saved(final PoreloContext context, final String name, final String mode)
            throws IOException {
        final Path saved = context.paths().tasks().taskRecord(name);
        Files.createDirectories(saved);
        Files.writeString(
                saved.resolve(org.fuin.porelo.wire.TaskProfile.FILE),
                "{\"version\": 1, \"mode\": \""
                        + mode
                        + "\", \"startedAt\": \"2026-01-01T00:00:00Z\"}");
    }

    static void record(final PoreloContext context, final String name, final boolean ended)
            throws IOException {
        final Path file = context.paths().tasks().workRecord(name);
        Files.createDirectories(file.getParent());
        Files.writeString(
                file,
                "{\"task\": \""
                        + name
                        + "\", \"project\": \"p\", \"startedAt\": \"2026-01-01T00:00:00Z\""
                        + (ended
                                ? ", \"endedAt\": \"2026-01-01T01:00:00Z\", \"end\": \"stopped\""
                                : "")
                        + "}");
    }
}
