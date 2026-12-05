package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.util.Map;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.TestAgent;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.core.UsageSums;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Prevents missing counts becoming zero and billing history disappearing on removal. */
class TaskUsageTest {
    private static final String TASK = "porelo-uc-work";

    // Synthetic broker records include an aborted answer so unknown usage cannot look free.
    private static final String RECORD =
            """
            {"time":"2026-01-01T22:30:00Z","agent":"worker-one","model_answered":"model-a","input":70,"cache_read":30,"cache_write":null,"output":20,"reasoning":5,"end":"complete"}
            {"time":"2026-01-01T23:30:00Z","agent":"worker-one","model_answered":"model-a","input":7,"cache_read":null,"cache_write":null,"output":null,"reasoning":null,"end":"aborted"}
            {"time":"2026-01-02T00:30:00Z","agent":"worker-two","model_answered":null,"input":null,"cache_read":null,"cache_write":null,"output":null,"reasoning":null,"end":"error"}
            """;

    private PoreloContext context(Path dir) {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(
                new FakeCommandRunner(), new PoreloPaths(xdg, dir.resolve("bin")), args -> 0);
    }

    private Path record(PoreloContext context) throws Exception {
        final Path file = context.paths().tasks().usageRecord(TASK);
        Files.createDirectories(file.getParent());
        Files.writeString(file, RECORD);
        return file;
    }

    @Test
    void sumsEveryReportedFieldAndCountsUnknownRequestsInLocalTime(@TempDir Path dir)
            throws Exception {
        final var usage = UsageSums.read(record(context(dir)), ZoneId.of("Europe/Berlin"));
        final var wire = usage.asMap();
        assertThat(wire.get("totals"))
                .as("aborted and unknown fields stay visible")
                .isEqualTo(
                        Map.of(
                                "requests",
                                3L,
                                "input",
                                Map.of("tokens", 77L, "missing", 1L),
                                "cacheRead",
                                Map.of("tokens", 30L, "missing", 2L),
                                "cacheWrite",
                                count(null, 3),
                                "output",
                                Map.of("tokens", 20L, "missing", 2L),
                                "reasoning",
                                Map.of("tokens", 5L, "missing", 2L)));
        assertThat(usage.models().stream().map(UsageSums.Group::name))
                .as("unknown answering models have their own group")
                .containsExactly("model-a", "unknown");
        assertThat(usage.agents().stream().map(UsageSums.Group::name))
                .as("agents are summed without a join")
                .containsExactly("worker-one", "worker-two");
        assertThat(usage.days().stream().map(UsageSums.Group::name))
                .as("dates use the host's selected local time")
                .containsExactly("2026-01-01", "2026-01-02");
        assertThat(usage.hours().stream().map(UsageSums.Group::name))
                .as("hours include their offset")
                .containsExactly(
                        "2026-01-01T23:00+01:00",
                        "2026-01-02T00:00+01:00",
                        "2026-01-02T01:00+01:00");
    }

    @Test
    void saysWhenTheLatestFinishedBrokeredRequestBeganAndNothingWithoutOne(@TempDir Path dir)
            throws Exception {
        // A task with a brokered request said "not known", or one with none named a time: either
        // sends a person after the wrong cause of a quiet task.
        final PoreloContext context = context(dir);
        assertThat(new TaskUsage(context).read(TASK).lastBegan())
                .as("nothing passed the broker")
                .isNull();
        assertThat(TaskStatusCommand.lastCall(null)).isEqualTo("not known");

        final Path file = record(context);
        // An answer still streaming has no line yet: its half is not a request that began.
        Files.writeString(
                file,
                "{\"time\":\"2026-01-01T23:00:00Z\"}\n{\"time\":\"2026-01-03T00:00:00Z\"",
                java.nio.file.StandardOpenOption.APPEND);
        final java.time.Instant began = new TaskUsage(context).read(TASK).lastBegan();

        assertThat(began)
                .as("the latest start of a finished request, whatever order the lines are in")
                .isEqualTo(java.time.Instant.parse("2026-01-02T00:30:00Z"));
        assertThat(TaskStatusCommand.lastCall(began))
                .as("the instant is named")
                .contains("2026-01-02T00:30:00Z")
                .doesNotContain("not known");
    }

    private Map<String, Object> count(Long tokens, long missing) {
        final var count = new java.util.LinkedHashMap<String, Object>();
        count.put("tokens", tokens);
        count.put("missing", missing);
        return count;
    }

    @Test
    void statusAndItsJsonReadTheSameUsageForARemovedTask(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Path file = record(context);
        new TaskUsage(context).archive(TASK);
        assertThat(Files.exists(file))
                .as("a reused task name starts a fresh usage record")
                .isFalse();
        final StringWriter text = new StringWriter();
        final var cli = PoreloCli.commandLine(context);
        cli.setOut(new PrintWriter(text));
        assertThat(cli.execute("task", "status", TASK, "--json"))
                .as("a removed task's billing history is readable")
                .isZero();
        final var json = (Map<?, ?>) Json.parse(text.toString());
        assertThat(json.get("usage"))
                .as("status exposes the same sums as the service")
                .isEqualTo(Json.parse(Json.write(new TaskUsage(context).read(TASK).asMap())));
        text.getBuffer().setLength(0);
        cli.setErr(new PrintWriter(new StringWriter()));
        assertThat(cli.execute("task", "status", TASK))
                .as("no such task still answers as it did, for whoever scripts on it")
                .isEqualTo(69);
        assertThat(text.toString())
                .as("a person sees grouping and missing counts")
                .contains("model-a", "worker-one", "missing", "77");
    }

    @Test
    void aReusedTaskNameDoesNotReadThePreviousTasksCounts(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        record(context);
        new TaskUsage(context).archive(TASK);
        Files.createDirectories(context.paths().tasks().containerState(TASK));
        assertThat(new TaskUsage(context).read(TASK).state())
                .as("a new task with no answers has no usage yet")
                .isEqualTo("absent");
    }

    @Test
    void aRemovedTaskWithNoGenerationsDoesNotReadAnEarlierIncarnationsUsage(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        record(context);
        new TaskUsage(context).archive(TASK);
        new TaskUsage(context).archive(TASK);
        assertThat(new TaskUsage(context).read(TASK).totals().requests())
                .as("the most recently removed task made no generation calls")
                .isZero();
    }

    @Test
    void malformedAndMissingRecordsAreDifferentOutcomes(@TempDir Path dir) throws Exception {
        final Path file = dir.resolve("usage.jsonl");
        assertThat(UsageSums.read(file, ZoneId.of("UTC")).state())
                .as("missing history is absent")
                .isEqualTo("absent");
        Files.writeString(file, "x".repeat(2 * 1024 * 1024) + "\n");
        assertThat(UsageSums.read(file, ZoneId.of("UTC")).state())
                .as("failed history is never presented as no usage")
                .isEqualTo("unreadable");
    }

    @Test
    void aTaskParameterCannotReadOutsideTheUsageDirectory(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Path record = record(context);
        final String around =
                "porelo-work/../" + record.getFileName().toString().replace(".jsonl", "");

        assertThat(new TaskUsage(context).read(around).state())
                .as("the daemon's task argument is a name, never a file path")
                .isEqualTo("absent");
    }

    @Test
    void aHalfWrittenLastLineLeavesTheRestOfTheRecordReadable(@TempDir Path dir) throws Exception {
        // A broker killed mid-line must not cost a task's whole history.
        final Path file = record(context(dir));
        Files.writeString(file, "{\"time\":\"2026", java.nio.file.StandardOpenOption.APPEND);

        final var usage = UsageSums.read(file, ZoneId.of("UTC"));

        assertThat(usage.state()).as("state").isEqualTo("available");
        assertThat(usage.totals().requests()).as("the complete lines").isEqualTo(3);
    }

    @Test
    void aBrokenLineCountsAsARequestOfWhichNothingIsKnown(@TempDir Path dir) throws Exception {
        // The next line of a broker that follows a killed one joins its half line. That request
        // was billed, so it stays visible rather than taking the others with it.
        final Path file = record(context(dir));
        Files.writeString(
                file, "{\"time\":\"2026{\"a\":1}\n", java.nio.file.StandardOpenOption.APPEND);

        final var usage = UsageSums.read(file, ZoneId.of("UTC"));

        assertThat(usage.state()).as("state").isEqualTo("available");
        assertThat(usage.totals().requests()).as("every line").isEqualTo(4);
        assertThat(usage.totals().fields().getFirst().missing()).as("input missing").isEqualTo(2);
        assertThat(usage.totals().fields().getFirst().tokens()).as("input").isEqualTo(77L);
    }

    @Test
    void aNameTooLongForARecordIsAnsweredAsAnAbsentTask(@TempDir Path dir) {
        // A playbook asks for a task that is not there and reads the answer.
        final PoreloContext context = context(dir);
        final String name = "porelo-uc-" + "x".repeat(100);
        final StringWriter text = new StringWriter();
        final var cli = PoreloCli.commandLine(context);
        cli.setOut(new PrintWriter(text));
        cli.setErr(new PrintWriter(new StringWriter()));

        assertThat(cli.execute("task", "status", name, "--json")).as("--json").isZero();
        assertThat(((Map<?, ?>) Json.parse(text.toString())).get("state"))
                .as("state")
                .isEqualTo("absent");
        assertThat(cli.execute("task", "status", name)).as("text").isEqualTo(69);
    }

    @Test
    void aRecordThatCannotBeRetainedDoesNotStopARemoval(@TempDir Path dir) throws Exception {
        // The task is gone by then: what follows in a removal has still to run.
        final PoreloContext context = context(dir);
        final Path usage = context.paths().tasks().usageRecord(TASK).getParent();
        Files.createDirectories(usage.getParent());
        Files.writeString(usage, "a file where the directory goes");

        new TaskUsage(context).archive(TASK);
        new TaskUsage(context).archive("x".repeat(100));

        assertThat(usage).as("left as it was").isRegularFile();
    }

    @Test
    void theNewestRemovedRecordIsFoundByItsNameNotItsFileTime(@TempDir Path dir) throws Exception {
        // Files restored onto a machine all carry the time of the restore.
        final PoreloContext context = context(dir);
        final Path directory = context.paths().tasks().usageRecord(TASK).getParent();
        Files.createDirectories(directory);
        final String line = RECORD.lines().findFirst().orElseThrow() + "\n";
        final Path older = directory.resolve(TASK + ".removed-1000000000000.jsonl");
        final Path newer = directory.resolve(TASK + ".removed-2000000000000.jsonl");
        Files.writeString(older, line + line);
        Files.writeString(newer, line);
        Files.setLastModifiedTime(
                newer, java.nio.file.attribute.FileTime.fromMillis(1_000_000_000L));

        assertThat(new TaskUsage(context).read(TASK).totals().requests()).isEqualTo(1);
    }

    @Test
    void aUsageDirectoryThatCannotBeListedIsUnreadableForARemovedTask(@TempDir Path dir)
            throws Exception {
        // Status answers a program: it must say so, not stop with an exception.
        final PoreloContext context = context(dir);
        final Path directory = context.paths().tasks().usageRecord(TASK).getParent();
        Files.createDirectories(directory);
        Files.setPosixFilePermissions(
                directory, java.nio.file.attribute.PosixFilePermissions.fromString("---------"));
        try {
            assertThat(new TaskUsage(context).read(TASK).state()).isEqualTo("unreadable");
        } finally {
            Files.setPosixFilePermissions(
                    directory,
                    java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
    }

    @Test
    void aBrokenLineStaysInEveryGroupSoTheyAddUpToTheTotal(@TempDir Path dir) throws Exception {
        final Path file = record(context(dir));
        Files.writeString(file, "broken\n", java.nio.file.StandardOpenOption.APPEND);

        final var usage = UsageSums.read(file, ZoneId.of("UTC"));

        assertThat(usage.models().stream().mapToLong(group -> group.totals().requests()).sum())
                .as("models")
                .isEqualTo(4);
        assertThat(usage.days().stream().mapToLong(group -> group.totals().requests()).sum())
                .as("days")
                .isEqualTo(4);
    }

    @Test
    void aModelNameWithATildeIsSummedUnderItsName(@TempDir Path dir) throws Exception {
        final Path file = record(context(dir));
        Files.writeString(
                file,
                "{\"time\":\"2026-01-01T22:30:00Z\",\"agent\":\"a\",\"model_answered\":\"~v/m\",\"input\":1}\n");

        final var usage = UsageSums.read(file, ZoneId.of("UTC"));

        assertThat(usage.models().stream().map(UsageSums.Group::name)).containsExactly("~v/m");
    }

    /** The issue a task works on, as a planner names it. */
    private static final String WORK = "B622:Implementing"; // not-a-citation

    @Test
    void everyWorkRecordWriteCarriesItsOwnUpdateTime(@TempDir final Path dir) throws Exception {
        // Resumed work clears its end, so only a separate update time can order its kept copies.
        final PoreloContext context = context(dir);
        final TaskWorkRecords records = new TaskWorkRecords(context);
        final Path file = context.paths().tasks().workRecord(TASK);
        records.started(TASK, "uc", "work", null, "worker-one", null, "start");
        assertUpdated(file);

        markEarlier(file);
        records.runEnded(
                TASK,
                new ToolCalls(TASK, new CommandMask(java.util.List.of()), java.util.Set.of()),
                0);
        assertUpdated(file);

        markEarlier(file);
        records.runStarted(TASK);
        assertUpdated(file);
        assertThat(fields(Json.parseExact(Files.readString(file))).get("endedAt"))
                .as("resumed work has an update time even though its end was cleared")
                .isNull();

        markEarlier(file);
        records.stopped(TASK);
        assertUpdated(file);

        markEarlier(file);
        records.removed(TASK);
        try (final var files = Files.list(file.getParent())) {
            final Path retained =
                    files.filter(path -> path.getFileName().toString().endsWith(".json"))
                            .findFirst()
                            .orElseThrow();
            assertUpdated(retained);
        }
    }

    private static void markEarlier(final Path file) throws Exception {
        final Map<String, Object> record = fields(Json.parseExact(Files.readString(file)));
        record.put("updatedAt", java.time.Instant.MIN.toString());
        Files.writeString(file, Json.write(record));
    }

    private static void assertUpdated(final Path file) throws Exception {
        final Object updated = fields(Json.parseExact(Files.readString(file))).get("updatedAt");
        assertThat(updated)
                .as("every write records an updatedAt instant")
                .isInstanceOf(String.class);
        assertThat(java.time.Instant.parse((String) updated))
                .as("the write replaces the earlier marker with its own time")
                .isAfter(java.time.Instant.MIN);
    }

    @Test
    void aTasksRecordHoldsItsWorkTimesTotalsAndToolCallsAndOutlivesItsRemoval(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final TaskWorkRecords records = new TaskWorkRecords(context);
        final TaskWork work = TaskWork.parse(WORK);
        assertThat(work.refusal()).as("one line of at most 64 characters each").isNull();

        records.started(
                TASK,
                "uc",
                "work",
                new TaskWorkList(java.util.List.of(work)),
                "worker-one",
                "model-a",
                "start");
        records.runStarted(TASK);
        record(context);
        // A stand-in adapter's stream: one shell call in the background, joined by its job's id.
        final org.fuin.porelo.agent.api.Agent adapter =
                new TestAgent() {
                    @Override
                    public org.fuin.porelo.agent.api.AgentDefinition definition() {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public java.util.List<org.fuin.porelo.agent.api.ToolEvent> toolEvents(
                            final String line) {
                        final org.fuin.porelo.agent.api.ToolEvent.Phase phase =
                                line.startsWith("started")
                                        ? org.fuin.porelo.agent.api.ToolEvent.Phase.START
                                        : org.fuin.porelo.agent.api.ToolEvent.Phase.END;
                        return java.util.List.of(
                                new org.fuin.porelo.agent.api.ToolEvent(
                                        0,
                                        line.startsWith("started") ? "call-1" : "call-9",
                                        phase,
                                        "Bash",
                                        org.fuin.porelo.agent.api.ToolEvent.Kind.SHELL,
                                        line.startsWith("started")
                                                ? "GH_TOKEN=fake-token-1 ./mvnw verify"
                                                : null,
                                        true,
                                        "job-1",
                                        line.substring(line.indexOf(' ') + 1)));
                    }
                };
        final ToolCalls calls =
                new ToolCalls(TASK, new CommandMask(java.util.List.of()), java.util.Set.of());
        for (final String line :
                java.util.List.of("started 2026-01-01T22:00:00Z", "ended 2026-01-01T22:10:00Z")) {
            calls.read(java.util.Optional.of(adapter.toolEvents(line)), java.time.Instant.now());
        }
        records.runEnded(TASK, calls, 0);
        new TaskUsage(context).archive(TASK);

        final StringWriter text = new StringWriter();
        final var cli = PoreloCli.commandLine(context);
        cli.setOut(new PrintWriter(text));
        assertThat(
                        cli.execute(
                                "task",
                                "records",
                                "--project",
                                "uc",
                                "--since",
                                "2026-01-01T00:00:00Z",
                                "--json"))
                .as("a removed task's record is answered")
                .isZero();
        final var answered = (java.util.List<?>) Json.parseExact(text.toString());
        assertThat(answered).hasSize(1);
        final Map<String, Object> record = fields(answered.getFirst());
        assertThat(record)
                .containsEntry("task", TASK)
                .containsEntry("project", "uc")
                .containsEntry("repository", "work")
                .containsEntry(
                        "work",
                        java.util.List.of(Map.of("issue", work.issue(), "phase", "Implementing")))
                .containsEntry("agent", "worker-one")
                .containsEntry("model", "model-a")
                .containsEntry("end", "done")
                .containsEntry("toolCallsAsked", "ASKED")
                .containsKeys("startedAt", "endedAt", "effort");
        assertThat(record.get("effort")).as("a start that named no effort has none").isNull();
        assertThat(((Map<?, ?>) record.get("totals")).get("requests"))
                .as("the usage record's totals, kept at removal")
                .isEqualTo(3L);
        final Map<String, Object> call =
                fields(((java.util.List<?>) record.get("toolCalls")).getFirst());
        assertThat(call)
                .containsEntry("kind", "shell")
                .containsEntry("background", true)
                .containsEntry("start", "2026-01-01T22:00:00Z")
                .containsEntry("end", "2026-01-01T22:10:00Z")
                .containsEntry("command", "GH_TOKEN=*** ./mvnw verify");

        text.getBuffer().setLength(0);
        assertThat(
                        cli.execute(
                                "task",
                                "records",
                                "--project",
                                "uc",
                                "--since",
                                "2099-01-01",
                                "--json"))
                .isZero();
        assertThat((java.util.List<?>) Json.parse(text.toString()))
                .as("a record that ended before the time asked is left out")
                .isEmpty();
    }

    private static Map<String, Object> fields(final Object parsed) {
        final Map<String, Object> fields = new java.util.LinkedHashMap<>();
        ((Map<?, ?>) parsed).forEach((key, value) -> fields.put(String.valueOf(key), value));
        return fields;
    }

    private static ToolCalls oneRun(final String... ids) {
        final ToolCalls calls =
                new ToolCalls(TASK, new CommandMask(java.util.List.of()), java.util.Set.of());
        final java.util.List<org.fuin.porelo.agent.api.ToolEvent> events =
                new java.util.ArrayList<>();
        for (final String id : ids) {
            events.add(
                    new org.fuin.porelo.agent.api.ToolEvent(
                            0,
                            id,
                            org.fuin.porelo.agent.api.ToolEvent.Phase.START,
                            "Read",
                            org.fuin.porelo.agent.api.ToolEvent.Kind.READ,
                            null,
                            false,
                            null,
                            null));
        }
        calls.read(java.util.Optional.of(events), java.time.Instant.now());
        return calls;
    }

    private static Map<String, Object> written(final PoreloContext context) throws Exception {
        return fields(Json.parseExact(Files.readString(context.paths().tasks().workRecord(TASK))));
    }

    @Test
    void eachCallOfARecordNamesItsRunSoACallIdUsedAgainInALaterRunIsAnotherCall(
            @TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final TaskWorkRecords records = new TaskWorkRecords(context);
        records.started(TASK, "uc", "work", null, "worker-one", null, "start");

        records.runEnded(TASK, oneRun("c1"), 0);
        records.runEnded(TASK, oneRun("c1"), 0);

        final java.util.List<?> calls = (java.util.List<?>) written(context).get("toolCalls");
        assertThat(calls).as("one call of each run").hasSize(2);
        assertThat(fields(calls.get(0)))
                .as("the first run's call")
                .containsEntry("id", "c1")
                .containsEntry("run", 1L);
        assertThat(fields(calls.get(1)))
                .as("the second run's call of the same id")
                .containsEntry("id", "c1")
                .containsEntry("run", 2L);
    }

    @Test
    void aRecordKeepsEveryCallOverItsRuns(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final TaskWorkRecords records = new TaskWorkRecords(context);
        records.started(TASK, "uc", "work", null, "worker-one", null, "start");
        final String[] ids = new String[6_000];
        for (int i = 0; i < ids.length; i++) {
            ids[i] = "c" + i;
        }

        records.runEnded(TASK, oneRun(ids), 0);
        records.runEnded(TASK, oneRun(ids), 0);

        final Map<String, Object> record = written(context);
        assertThat((java.util.List<?>) record.get("toolCalls"))
                .as("both runs' calls, none left out")
                .hasSize(12_000);
        assertThat(record)
                .as("nothing is counted past a cap")
                .doesNotContainKey("toolCallsDropped");
    }

    @Test
    void aStoredRecordOfMoreThan10000CallsReadsBackWholeAndGrows(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final TaskWorkRecords records = new TaskWorkRecords(context);
        records.started(TASK, "uc", "work", null, "worker-one", null, "start");
        final Path file = context.paths().tasks().workRecord(TASK);
        final Map<String, Object> stored = written(context);
        final java.util.List<Object> calls = new java.util.ArrayList<>();
        for (int i = 0; i < 10_001; i++) {
            calls.add(Map.of("task", TASK, "id", "s" + i, "run", 1L));
        }
        stored.put("toolCalls", calls);
        stored.put("runs", 1L);
        Files.writeString(file, Json.write(stored));

        records.runEnded(TASK, oneRun("c1"), 0);

        assertThat(records.since("uc", java.time.Instant.EPOCH))
                .singleElement()
                .satisfies(
                        record ->
                                assertThat((java.util.List<?>) record.get("toolCalls"))
                                        .as("the stored calls and the new run's, read back whole")
                                        .hasSize(10_002));
    }

    /** A record as a release that kept one issue and phase wrote it. */
    private static final String SINGLE_PAIR_RECORD =
            """
            {"task":"porelo-uc-work","project":"uc","repository":"work",\
            "work":{"issue":"ISSUE-1","phase":"Implementing"},"agent":"worker-one","model":null,\
            "modelFrom":"start","effort":null,"startedAt":"2026-01-01T22:00:00Z","endedAt":null,\
            "end":null,"totals":{},"toolCallsAsked":"DID_NOT_ASK","toolCalls":[],\
            "updatedAt":"2026-01-01T22:00:00Z"}
            """;

    @Test
    void aRecordKeptWithASinglePairReadsAsAListOfOne(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Path file = context.paths().tasks().workRecord(TASK);
        Files.createDirectories(file.getParent());
        Files.writeString(file, SINGLE_PAIR_RECORD);

        assertThat(new TaskWorkRecords(context).since("uc", java.time.Instant.EPOCH))
                .singleElement()
                .satisfies(
                        record ->
                                assertThat(record.get("work"))
                                        .as("an older record's one pair, answered as a list")
                                        .isEqualTo(
                                                java.util.List.of(
                                                        Map.of(
                                                                "issue",
                                                                "ISSUE-1",
                                                                "phase",
                                                                "Implementing"))));
    }

    @Test
    void theRecordsTextNamesEveryPairSoAPhaseCannotPassForAnotherPair(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final Path file = context.paths().tasks().workRecord(TASK);
        Files.createDirectories(file.getParent());
        Files.writeString(
                file,
                SINGLE_PAIR_RECORD.replace(
                        "\"work\":{\"issue\":\"ISSUE-1\",\"phase\":\"Implementing\"}",
                        "\"work\":[{\"issue\":\"ISSUE-1\",\"phase\":\"Implementing, ISSUE-9:x\"},"
                                + "{\"issue\":\"ISSUE-2\",\"phase\":\"Reviewing\"}]"));
        final StringWriter text = new StringWriter();
        final var cli = PoreloCli.commandLine(context);
        cli.setOut(new PrintWriter(text));

        assertThat(cli.execute("task", "records", "--project", "uc", "--since", "2026-01-01"))
                .as("the records are answered")
                .isZero();
        assertThat(text.toString())
                .as("each pair's phase quoted, the pairs in their order")
                .contains("ISSUE-1:\"Implementing, ISSUE-9:x\",ISSUE-2:\"Reviewing\"");
    }

    @Test
    void aRecordWhoseWorkStartWouldRefuseIsNoRecordOfWork(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final Path file = context.paths().tasks().workRecord(TASK);
        Files.createDirectories(file.getParent());
        final String pair = "{\"issue\":\"ISSUE-1\",\"phase\":\"Implementing\"}";
        for (final String work : java.util.List.of("[]", "[" + pair + "," + pair + "]")) {
            Files.writeString(
                    file,
                    SINGLE_PAIR_RECORD.replace(
                            "{\"issue\":\"ISSUE-1\",\"phase\":\"Implementing\"}", work));

            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> new TaskWorkRecords(context).work(TASK))
                    .as("a record whose work is %s", work)
                    .isInstanceOf(java.io.IOException.class);
        }
    }
}
