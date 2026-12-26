package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.agent.api.ToolEvent;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A task's life in the event log: when it was made, when each of its runs began and ended and with
 * which numbers, and when it was stopped and removed. Harm: a run told twice, or with its task's
 * totals, is counted and paid twice by whoever reads the log.
 */
class TaskLifeTest {

    private static final String TASK = "porelo-uc-work";

    @TempDir Path dir;

    private PoreloContext context() {
        return new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(
                                new XdgPaths(
                                        dir.resolve("config"),
                                        dir.resolve("data"),
                                        dir.resolve("state"),
                                        dir.resolve("run"),
                                        dir),
                                dir.resolve("bin")),
                        arguments -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    private TaskRunRecords started() throws Exception {
        final TaskRunRecords records = new TaskRunRecords(context());
        Files.createDirectories(context().paths().tasks().containerState(TASK));
        records.started(TASK, "uc", "work", Map.of(), "worker-one", null, "agent");
        return records;
    }

    /** One request the broker recorded; a kind given as {@code null} was not reported. */
    private void request(final long input, final Long cacheRead, final long output)
            throws Exception {
        final Path file = context().paths().tasks().usageRecord(TASK);
        Files.createDirectories(file.getParent());
        Files.writeString(
                file,
                "{\"time\":\"2026-01-01T22:30:00Z\",\"agent\":\"worker-one\","
                        + "\"model_answered\":\"model-a\",\"input\":"
                        + input
                        + ",\"cache_read\":"
                        + cacheRead
                        + ",\"cache_write\":null,\"output\":"
                        + output
                        + ",\"reasoning\":null,\"end\":\"complete\"}\n",
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
    }

    private static ToolCalls calls(final int count) {
        final ToolCalls calls = new ToolCalls(TASK, new CommandMask(List.of()));
        calls.read(Optional.of(List.of()), Instant.now());
        for (int i = 0; i < count; i++) {
            calls.read(
                    Optional.of(
                            List.of(
                                    new ToolEvent(
                                            0,
                                            "call-" + i,
                                            ToolEvent.Phase.START,
                                            "Bash",
                                            ToolEvent.Kind.SHELL,
                                            null,
                                            false,
                                            null,
                                            null))),
                    Instant.now());
        }
        return calls;
    }

    private List<Map<String, Object>> lines() throws Exception {
        return EventLog.of(context()).entries(null);
    }

    private List<Map<String, Object>> lines(final String kind) throws Exception {
        return lines().stream().filter(line -> kind.equals(line.get("kind"))).toList();
    }

    private List<Object> kinds() throws Exception {
        return lines().stream().map(line -> line.get("kind")).toList();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> values(final Map<String, Object> line) {
        return (Map<String, Object>) line.getOrDefault("values", Map.of());
    }

    @Test
    void aTasksLifeIsInTheLogInTheOrderItHappenedAndOutlivesTheTask() throws Exception {
        final TaskRunRecords records = started();
        records.runStarted(TASK);
        request(70, 30L, 20);
        records.runEnded(TASK, calls(2), 0);
        records.stopped(TASK);
        records.stopped(TASK);
        new TaskUsage(context()).archive(TASK);
        Files.delete(context().paths().tasks().containerState(TASK));

        assertThat(kinds())
                .containsExactly(
                        "task-created",
                        "run-started",
                        "run-ended",
                        "run-numbers",
                        "task-stopped",
                        "task-removed");
        assertThat(lines())
                .extracting(line -> line.get("number"))
                .containsExactly(1L, 2L, 3L, 4L, 5L, 6L);
        final String run = String.valueOf(lines().getFirst().get("run"));
        assertThat(run).matches("[0-9a-f]{32}");
        assertThat(lines())
                .allSatisfy(
                        line ->
                                assertThat(line)
                                        .containsEntry("run", run)
                                        .containsEntry("project", "uc")
                                        .containsEntry("task", TASK));
        assertThat(lines())
                .extracting(line -> line.get("detail"))
                .containsExactly(
                        "task created",
                        "run started",
                        "run ended: done",
                        "run numbers",
                        "task stopped",
                        "task removed");
        assertThat(values(lines().get(2)))
                .containsOnlyKeys("began", "outcome", "exitCode")
                .containsEntry("outcome", "done")
                .containsEntry("exitCode", 0L);
        Instant.parse(String.valueOf(values(lines().get(2)).get("began")));
        assertThat(values(lines().get(3)))
                .as("a kind nothing reported is left out, never 0")
                .containsOnlyKeys(
                        "outcome",
                        "durationMillis",
                        "requests",
                        "input",
                        "cacheRead",
                        "output",
                        "toolCalls")
                .containsEntry("outcome", "done")
                .containsEntry("requests", 1L)
                .containsEntry("input", 70L)
                .containsEntry("cacheRead", 30L)
                .containsEntry("output", 20L)
                .containsEntry("toolCalls", 2L);
        assertThat(lines().getLast()).as("no run was open").doesNotContainKey("values");
        assertThat(EventLog.of(context()).verify().firstBroken()).isZero();
    }

    @Test
    void aRunSettledLaterIsToldOnceAndItsToolCallsAreNotKnown() throws Exception {
        final TaskRunRecords records = started();

        records.runSettled(TASK, 3, false);
        records.runSettled(TASK, 3, false);
        records.runEnded(TASK, calls(1), 0);

        assertThat(kinds())
                .containsExactly("task-created", "run-started", "run-ended", "run-numbers");
        assertThat(values(lines("run-ended").getFirst()))
                .containsEntry("outcome", "failed")
                .containsEntry("exitCode", 3L);
        assertThat(values(lines("run-numbers").getFirst()))
                .as("when it really ended is not known, and no usage was recorded")
                .containsOnlyKeys("outcome");
    }

    @Test
    void eachRunsNumbersAreItsOwnAndTogetherTheTasksTotals() throws Exception {
        final TaskRunRecords records = started();
        request(70, 30L, 20);
        records.runEnded(TASK, calls(1), 0);
        // Between two runs: told with the next.
        request(5, 1L, 2);
        records.runStarted(TASK);
        request(7, null, 3);
        records.runEnded(TASK, calls(0), 1);
        records.runStarted(TASK);
        request(9, null, 4);
        records.runEnded(TASK, calls(0), 0);

        final List<Map<String, Object>> numbers = lines("run-numbers");
        assertThat(numbers).hasSize(3);
        assertThat(numbers.stream().map(line -> line.get("run")).distinct()).hasSize(3);
        assertThat(values(numbers.get(0)))
                .containsEntry("requests", 1L)
                .containsEntry("input", 70L)
                .containsEntry("cacheRead", 30L)
                .containsEntry("output", 20L);
        assertThat(values(numbers.get(1)))
                .containsEntry("requests", 2L)
                .containsEntry("input", 12L)
                .containsEntry("cacheRead", 1L)
                .containsEntry("output", 5L)
                .as("a run that made no tool call says so")
                .containsEntry("toolCalls", 0L);
        assertThat(values(numbers.get(2)))
                .containsEntry("input", 9L)
                .as("no request of this run reported it: not known, never 0")
                .doesNotContainKey("cacheRead");
    }

    @Test
    void aStopEndsTheOpenRunAndABroughtBackTaskThatRunsHasOneNewRun() throws Exception {
        final TaskRunRecords records = started();
        records.stopped(TASK);
        records.stopped(TASK);
        records.runStarted(TASK);
        records.runStarted(TASK);
        records.runEnded(TASK, calls(0), 0);

        assertThat(kinds())
                .containsExactly(
                        "task-created",
                        "run-started",
                        "task-stopped",
                        "run-numbers",
                        "run-started",
                        "run-ended",
                        "run-numbers");
        assertThat(values(lines("task-stopped").getFirst()))
                .containsOnlyKeys("began", "outcome")
                .containsEntry("outcome", "stopped");
        assertThat(lines("run-started").stream().map(line -> line.get("run")).distinct())
                .hasSize(2);
        assertThat(lines("run-ended").getFirst().get("run"))
                .isEqualTo(lines("run-started").getLast().get("run"));
    }

    /** Harm: a stop that was killed half way would later have a failed run told as stopped. */
    @Test
    void aStopThatWasKilledDoesNotNameTheEndOfARunThatGoesOn() throws Exception {
        final TaskRunRecords records = started();
        records.runEnding(TASK, TaskRunRecords.STOPPED);
        records.runStarted(TASK);
        records.runEnded(TASK, calls(0), 1);

        assertThat(kinds())
                .as("the run was open, so it has one beginning")
                .containsExactly("task-created", "run-started", "run-ended", "run-numbers");
        assertThat(values(lines("run-ended").getFirst())).containsEntry("outcome", "failed");
    }

    /** Harm: a task found down days later and stopped would be told as days of work. */
    @Test
    void aStopTellsHowLongTheRunTookOnlyWhenItEndedIt() throws Exception {
        final TaskRunRecords records = started();
        records.stopped(TASK);
        records.runStarted(TASK);
        records.runEnding(TASK, TaskRunRecords.STOPPED);
        records.stopped(TASK);

        final List<Map<String, Object>> numbers = lines("run-numbers");
        assertThat(numbers).hasSize(2);
        assertThat(values(numbers.getFirst()))
                .as("its container was down already: when it ended is not known")
                .doesNotContainKey("durationMillis");
        assertThat(values(numbers.getLast())).containsKey("durationMillis");
    }

    @Test
    void aRemovalEndsTheOpenRunAsRemoved() throws Exception {
        started();

        new TaskUsage(context()).archive(TASK);

        assertThat(kinds())
                .containsExactly("task-created", "run-started", "task-removed", "run-numbers");
        assertThat(values(lines("task-removed").getFirst())).containsEntry("outcome", "removed");
        assertThat(values(lines("run-numbers").getFirst()))
                .containsEntry("outcome", "removed")
                .doesNotContainKey("toolCalls");
    }

    /** Harm: a task made before its runs were told counts its earlier stop as a new one. */
    @Test
    void aTaskStoppedBeforeItsLifeWasToldIsNotStoppedAgain() throws Exception {
        final TaskRunRecords records = started();
        records.stopped(TASK);
        final Path file = context().paths().tasks().workRecord(TASK);
        final Map<String, Object> older = records.current(TASK);
        older.remove("life");
        Files.writeString(file, org.fuin.porelo.contracts.base.Json.write(older));
        final int before = lines().size();

        records.stopped(TASK);
        assertThat(lines()).hasSize(before);

        records.runStarted(TASK);
        assertThat(lines().getLast())
                .containsEntry("kind", "run-started")
                .extracting(line -> String.valueOf(line.get("run")))
                .asString()
                .matches("[0-9a-f]{32}");
    }

    /** Harm: a full disk or a wrong mode of the log would keep a person from stopping a task. */
    @Test
    void aLogThatCannotBeWrittenFailsNothingAndIsSaid() throws Exception {
        Files.createDirectories(context().paths().eventLog());
        final ByteArrayOutputStream printed = new ByteArrayOutputStream();
        final PrintStream original = System.err;
        System.setErr(new PrintStream(printed, true, StandardCharsets.UTF_8));
        try {
            final TaskRunRecords records = started();
            records.stopped(TASK);
            new TaskUsage(context()).archive(TASK);
        } finally {
            System.setErr(original);
        }

        assertThat(printed.toString(StandardCharsets.UTF_8))
                .contains("the event log could not record 'task-created'")
                .contains("the event log could not record 'task-stopped'")
                .contains("the event log could not record 'task-removed'");
        assertThat(new TaskRunRecords(context()).since("uc", Instant.EPOCH).getFirst())
                .as("the work record is complete")
                .containsEntry("end", "stopped");
    }

    @Test
    void whatTheRecordKeepsForTheLogIsNotAnswered() throws Exception {
        final TaskRunRecords records = started();
        assertThat(records.current(TASK)).as("kept").containsKey("life");

        final Map<String, Object> answered = records.since("uc", Instant.EPOCH).getFirst();
        assertThat(answered).doesNotContainKey("life");
        assertThat(records.record("uc", TASK, String.valueOf(answered.get("startedAt"))))
                .hasValueSatisfying(one -> assertThat(one).doesNotContainKey("life"));
    }
}
