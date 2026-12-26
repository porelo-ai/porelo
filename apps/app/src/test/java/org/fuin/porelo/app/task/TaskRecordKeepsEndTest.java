package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A task's record keeps how its agent ended, what it declared and where its work landed. */
class TaskRecordKeepsEndTest {

    private static final String CONTAINER = "porelo-uc-work";
    private static final Instant SINCE = Instant.parse("2026-01-01T00:00:00Z");

    private static final Map<String, Object> AGENT_ENDED =
            Map.of("at", "2026-11-10T11:58:00Z", "finished", true, "error", "");
    private static final Map<String, Object> ENDED =
            Map.of("outcome", "DONE", "why", "all built", "at", "2026-11-10T11:59:00Z");
    private static final List<Map<String, Object>> LANDED =
            List.of(
                    Map.of(
                            "branch",
                            "main",
                            "ref",
                            "refs/landed/work/main",
                            "remote",
                            "origin/landed/work/main",
                            "commit",
                            "abc123"));

    @TempDir Path dir;

    /** A reader that answers what it is told to, or fails where told to. */
    private static final class Fake implements TaskRunRecords.Reader {
        @Nullable Map<String, Object> row;
        List<Map<String, Object>> landed = List.of();
        boolean rowFails;
        boolean landedFails;

        @Override
        public Optional<Map<String, Object>> row(final String container) {
            if (rowFails) {
                throw new IllegalStateException("the task listing cannot be read");
            }
            return Optional.ofNullable(row);
        }

        @Override
        public List<Map<String, Object>> landed(
                final String project, final @Nullable String repository, final String task) {
            if (landedFails) {
                throw new IllegalStateException("the mirror cannot be read");
            }
            // The gate names a landing by the task's own name, never by its container's.
            return "work".equals(task) ? landed : List.of();
        }
    }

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
                arguments -> 0);
    }

    private static TaskRunRecords started(final PoreloContext context, final Fake fake)
            throws Exception {
        final TaskRunRecords records = new TaskRunRecords(context, fake);
        records.started(CONTAINER, "uc", "work", Map.of(), "worker-one", null, "agent");
        return records;
    }

    private static ToolCalls calls() {
        return new ToolCalls(CONTAINER, new CommandMask(List.of()));
    }

    private static Map<String, Object> row() {
        final Map<String, Object> row = new LinkedHashMap<>();
        row.put("agentEnded", AGENT_ENDED);
        row.put("ended", ENDED);
        return row;
    }

    private static Map<String, Object> only(final TaskRunRecords records) throws Exception {
        return records.since("uc", SINCE).getFirst();
    }

    @Test
    void aRunsEndKeepsHowTheAgentEndedWhatTheTaskDeclaredAndWhereItLanded() throws Exception {
        final Fake fake = new Fake();
        fake.row = row();
        fake.landed = LANDED;
        final TaskRunRecords records = started(context(), fake);
        records.runEnded(CONTAINER, calls(), 0);
        assertThat(only(records))
                .as("each in the row's wire shape")
                .containsEntry("agentEnded", AGENT_ENDED)
                .containsEntry("ended", ENDED)
                .containsEntry("landed", LANDED);
    }

    @Test
    void aSettledRunKeepsThemToo() throws Exception {
        final Fake fake = new Fake();
        fake.row = row();
        final TaskRunRecords records = started(context(), fake);
        records.runSettled(CONTAINER, 0, false);
        assertThat(only(records))
                .containsEntry("agentEnded", AGENT_ENDED)
                .containsEntry("ended", ENDED)
                .as("what the task has none of is left out, never empty")
                .doesNotContainKey("landed");
    }

    @Test
    void aLaterRunsEndReplacesWhatAnEarlierOneKept() throws Exception {
        final Fake fake = new Fake();
        fake.row = row();
        final TaskRunRecords records = started(context(), fake);
        records.runEnded(CONTAINER, calls(), 0);
        final Map<String, Object> later = Map.of("outcome", "BLOCKED", "why", "x", "at", "t");
        fake.row = Map.of("ended", later);
        records.runEnded(CONTAINER, calls(), 1);
        assertThat(only(records))
                .containsEntry("ended", later)
                .as("the earlier run's agent end no longer holds")
                .doesNotContainKey("agentEnded");
    }

    @Test
    void workApprovedAfterTheRunEndedIsReadAsLandedFromTheRecord() throws Exception {
        final Fake fake = new Fake();
        fake.row = row();
        final TaskRunRecords records = started(context(), fake);
        records.runEnded(CONTAINER, calls(), 0);
        assertThat(only(records))
                .as("nothing landed when the run ended")
                .doesNotContainKey("landed");
        fake.landed = LANDED;
        assertThat(only(records))
                .as("the person approved its push after the run's end")
                .containsEntry("landed", LANDED);
        final String startedAt = String.valueOf(only(records).get("startedAt"));
        assertThat(records.record("uc", CONTAINER, startedAt))
                .as("and the one record read by its start says so too")
                .hasValueSatisfying(record -> assertThat(record).containsEntry("landed", LANDED));
        assertThat(only(records)).as("the marker never leaves").doesNotContainKey(" present");
    }

    @Test
    void anEncodedContainersLandingIsReadByItsTasksOwnName() throws Exception {
        final String encoded = "porelo-uc_work";
        final PoreloContext context = context();
        org.fuin.porelo.app.TaskIdentityFixture.record(
                context.paths(), encoded, "uc", "work", "a".repeat(64));
        final Fake fake = new Fake();
        fake.row = row();
        final TaskRunRecords records = new TaskRunRecords(context, fake);
        records.started(encoded, "uc", "work", Map.of(), "worker-one", null, "agent");
        fake.landed = LANDED;
        records.runEnded(encoded, new ToolCalls(encoded, new CommandMask(List.of())), 0);
        assertThat(only(records))
                .as("its name holds no task name that can be read back by its shape")
                .containsEntry("landed", LANDED)
                .as("the task's own name beside its container's")
                .containsEntry("name", "work")
                .containsEntry("task", encoded);
        records.removed(encoded);
        assertThat(only(records)).as("and its removal keeps it").containsEntry("landed", LANDED);
    }

    @Test
    void aRecordNamesItsTaskByItsOwnNameFromTheStart() throws Exception {
        final TaskRunRecords records = started(context(), new Fake());
        assertThat(only(records))
                .as("a legacy container name read by its shape")
                .containsEntry("name", "work")
                .containsEntry("task", CONTAINER);
    }

    @Test
    void aRunStillGoingIsNotAskedWhereItLanded() throws Exception {
        final Fake fake = new Fake();
        fake.row = row();
        final TaskRunRecords records = started(context(), fake);
        fake.landed = LANDED;
        assertThat(only(records))
                .as("a run's end reads its landing; before it, the record says none")
                .doesNotContainKey("landed");
    }

    @Test
    void aRemovalKeepsLandedAndWhatTheLastEndKeptWhenTheTaskIsGone() throws Exception {
        final Fake fake = new Fake();
        fake.row = row();
        final TaskRunRecords records = started(context(), fake);
        records.runEnded(CONTAINER, calls(), 0);
        fake.row = null;
        fake.landed = LANDED;
        records.removed(CONTAINER);
        assertThat(only(records))
                .containsEntry("end", TaskRunRecords.DONE)
                .containsEntry("agentEnded", AGENT_ENDED)
                .containsEntry("ended", ENDED)
                .containsEntry("landed", LANDED);
    }

    @Test
    void aRemovalKeepsWhatTheLastEndKeptWhenNothingIsReadNow() throws Exception {
        final Fake fake = new Fake();
        fake.row = row();
        fake.landed = LANDED;
        final TaskRunRecords records = started(context(), fake);
        records.runEnded(CONTAINER, calls(), 0);
        fake.row = null;
        fake.landed = List.of();
        records.removed(CONTAINER);
        assertThat(only(records))
                .containsEntry("agentEnded", AGENT_ENDED)
                .containsEntry("ended", ENDED)
                .containsEntry("landed", LANDED);
    }

    @Test
    void aRecordWithoutThemHasNone() throws Exception {
        final TaskRunRecords records = started(context(), new Fake());
        records.runEnded(CONTAINER, calls(), 0);
        assertThat(only(records))
                .containsEntry("end", TaskRunRecords.DONE)
                .doesNotContainKeys("agentEnded", "ended", "landed");
    }

    @Test
    void aValueThatCannotBeReadIsLeftOutAndTheEndIsStillWritten() throws Exception {
        final Fake fake = new Fake();
        fake.row = row();
        fake.landed = LANDED;
        fake.landedFails = true;
        final TaskRunRecords records = started(context(), fake);
        records.runEnded(CONTAINER, calls(), 0);
        assertThat(only(records))
                .containsEntry("end", TaskRunRecords.DONE)
                .containsEntry("agentEnded", AGENT_ENDED)
                .containsEntry("ended", ENDED)
                .doesNotContainKey("landed");

        fake.landedFails = false;
        fake.rowFails = true;
        records.runEnded(CONTAINER, calls(), 0);
        assertThat(only(records))
                .containsEntry("landed", LANDED)
                .doesNotContainKeys("agentEnded", "ended");
    }
}
