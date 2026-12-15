package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.task.TaskRunRecords;
import org.fuin.porelo.app.task.TaskUsage;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.Json;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests that the daemon answers a project's task records as the command line does. */
class TaskRecordsMethodTest {

    @Test
    void recordsAnswersARemovedTasksRecordAsTheCommandLineReadsIt(@TempDir final Path dir)
            throws Exception {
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
        final var context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        final String task = "porelo-uc-work";
        new TaskRunRecords(context)
                .started(task, "uc", "work", Map.of(), "worker-one", null, "agent");
        new TaskUsage(context).archive(task);

        try (VarlinkServer server = PoreloDaemon.serving(context, dir.resolve("porelod.sock"))) {
            Thread.ofVirtual().start(server);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                final var answer =
                        client.call(
                                PoreloDaemon.INTERFACE + ".Records",
                                Map.of("project", "uc", "since", "2026-01-01T00:00:00Z"));
                assertThat(answer.get("records"))
                        .as(
                                "the same records the command line reads, the removed task's among them")
                        .isEqualTo(
                                Json.parseExact(
                                        Json.write(
                                                new TaskRunRecords(context)
                                                        .since(
                                                                "uc",
                                                                Instant.parse(
                                                                        "2026-01-01T00:00:00Z")))));
                assertThat((java.util.List<?>) answer.get("records")).hasSize(1);
                assertThatThrownBy(
                                () ->
                                        client.call(
                                                PoreloDaemon.INTERFACE + ".Records",
                                                Map.of("project", "uc", "since", "yesterday")))
                        .as("a since that is no time")
                        .isInstanceOf(VarlinkException.class);
            }
        }
        assertThat(PoreloDaemon.description())
                .contains(
                        "method Records(project: string, since: string, from: ?RecordsFrom)"
                                + " -> (records: []TaskRecord, next: ?RecordsFrom)")
                .contains("parameters: ?[string]ParameterValue");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aStoredRecordThatStillCarriesWriteAsRoleAndReadsIsAnsweredWithoutThem(
            @TempDir final Path dir) throws Exception {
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
        final var context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        final String task = "porelo-uc-older";
        final TaskRunRecords records = new TaskRunRecords(context);
        records.started(task, "uc", "older", Map.of(), "worker-one", null, "agent");
        final Path file = context.paths().tasks().workRecord(task);
        final Map<String, Object> stored =
                new java.util.LinkedHashMap<>(
                        (Map<String, Object>)
                                Json.parseExact(
                                        java.nio.file.Files.readString(
                                                file, java.nio.charset.StandardCharsets.UTF_8)));
        stored.put("writeAs", "author");
        stored.put("role", "reviewer");
        stored.put("reads", java.util.List.of("shop-1"));
        java.nio.file.Files.writeString(
                file, Json.write(stored), java.nio.charset.StandardCharsets.UTF_8);
        final String gone = "writeAs, role and reads are not answered";

        final var answered = records.since("uc", Instant.parse("2026-01-01T00:00:00Z"));
        assertThat(answered).as("the stored record is answered").hasSize(1);
        assertThat(answered.get(0))
                .as(gone)
                .doesNotContainKeys("writeAs", "role", "reads")
                .containsEntry("task", task);
        assertThat(records.record("uc", task, (String) stored.get("startedAt")))
                .as("the record RecordCalls reads")
                .hasValueSatisfying(
                        record ->
                                assertThat(record)
                                        .as(gone)
                                        .doesNotContainKeys("writeAs", "role", "reads")
                                        .containsEntry("task", task));

        try (VarlinkServer server = PoreloDaemon.serving(context, dir.resolve("porelod.sock"))) {
            Thread.ofVirtual().start(server);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                final var reply =
                        client.call(
                                PoreloDaemon.INTERFACE + ".Records",
                                Map.of("project", "uc", "since", "2026-01-01T00:00:00Z"));
                assertThat((java.util.List<Map<String, Object>>) reply.get("records"))
                        .as("the daemon's Records answer")
                        .singleElement()
                        .satisfies(
                                record ->
                                        assertThat(record)
                                                .as(gone)
                                                .doesNotContainKeys("writeAs", "role", "reads"));
            }
        }
        assertThat(java.nio.file.Files.readString(file))
                .as("the stored file is left as it was")
                .contains("writeAs");
    }

    @Test
    @SuppressWarnings("unchecked")
    void recordsAnswersWhatARecordKeptOfItsEndAndNothingForAnOlderOne(@TempDir final Path dir)
            throws Exception {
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
        final var context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        final Map<String, Object> agentEnded =
                Map.of("at", "2026-11-10T11:58:00Z", "finished", true, "error", "");
        final Map<String, Object> ended =
                Map.of("outcome", "DONE", "why", "all built", "at", "2026-11-10T11:59:00Z");
        final java.util.List<Map<String, Object>> landed =
                java.util.List.of(
                        Map.of(
                                "branch",
                                "main",
                                "ref",
                                "refs/landed/work/main",
                                "remote",
                                "origin/landed/work/main",
                                "commit",
                                "abc123"));
        final org.fuin.porelo.app.task.TaskRunRecords.Reader reader =
                new org.fuin.porelo.app.task.TaskRunRecords.Reader() {
                    @Override
                    public java.util.Optional<Map<String, Object>> row(final String container) {
                        return container.endsWith("-kept")
                                ? java.util.Optional.of(
                                        Map.of("agentEnded", agentEnded, "ended", ended))
                                : java.util.Optional.empty();
                    }

                    @Override
                    public java.util.List<Map<String, Object>> landed(
                            final String project, final String repository, final String task) {
                        return task.equals("kept") ? landed : java.util.List.of();
                    }
                };
        final var records = new TaskRunRecords(context, reader);
        records.started("porelo-uc-kept", "uc", "work", Map.of(), "worker-one", null, "agent");
        records.started("porelo-uc-older", "uc", "work", Map.of(), "worker-one", null, "agent");
        records.runEnded(
                "porelo-uc-kept",
                new org.fuin.porelo.app.task.ToolCalls(
                        "porelo-uc-kept",
                        new org.fuin.porelo.app.task.CommandMask(java.util.List.of())),
                0);

        try (VarlinkServer server = PoreloDaemon.serving(context, dir.resolve("porelod.sock"))) {
            Thread.ofVirtual().start(server);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                final var reply =
                        client.call(
                                PoreloDaemon.INTERFACE + ".Records",
                                Map.of("project", "uc", "since", "2026-01-01T00:00:00Z"));
                final java.util.List<Map<String, Object>> answered =
                        (java.util.List<Map<String, Object>>) reply.get("records");
                assertThat(answered).hasSize(2);
                assertThat(answered)
                        .filteredOn(record -> "porelo-uc-kept".equals(record.get("task")))
                        .singleElement()
                        .as("the three values, in the row's shape")
                        .satisfies(
                                record ->
                                        assertThat(record)
                                                .containsEntry("agentEnded", agentEnded)
                                                .containsEntry("ended", ended)
                                                .containsEntry("landed", landed));
                assertThat(answered)
                        .filteredOn(record -> "porelo-uc-older".equals(record.get("task")))
                        .singleElement()
                        .as("a record that kept none answers none")
                        .satisfies(
                                record ->
                                        assertThat(record)
                                                .doesNotContainKeys(
                                                        "agentEnded", "ended", "landed"));
            }
        }
        new TaskUsage(context).archive("porelo-uc-kept");
        assertThat(records.since("uc", Instant.parse("2026-01-01T00:00:00Z")))
                .filteredOn(record -> "porelo-uc-kept".equals(record.get("task")))
                .singleElement()
                .as("the removed task's retained record keeps them")
                .satisfies(record -> assertThat(record).containsKeys("agentEnded", "ended"));
    }

    @Test
    void aLaterPageOfRecordsReadsNoRecordFileAndAReadingGoneIsReadAgain() throws Exception {
        // Each page of a project's records read and parsed every record file of it again.
        final java.util.concurrent.atomic.AtomicReference<Instant> now =
                new java.util.concurrent.atomic.AtomicReference<>(
                        Instant.parse("2026-11-20T10:00:00Z"));
        final java.util.concurrent.atomic.AtomicInteger reads =
                new java.util.concurrent.atomic.AtomicInteger();
        final java.util.List<Map<String, Object>> stored =
                java.util.stream.IntStream.range(0, 5)
                        .<Map<String, Object>>mapToObj(
                                i ->
                                        Map.of(
                                                "task",
                                                "porelo-uc-work-" + i,
                                                "startedAt",
                                                "2026-11-20T09:0" + i + ":00Z",
                                                "prompt",
                                                "x".repeat(1_500_000)))
                        .toList();
        final RecordReadings readings =
                new RecordReadings(
                        now::get,
                        (project, since) -> {
                            reads.incrementAndGet();
                            return stored;
                        },
                        task -> true);
        final Instant since = Instant.parse("2026-11-01T00:00:00Z");
        final int limit = org.fuin.porelo.wire.varlink.VarlinkConnection.MAX_MESSAGE;

        final java.util.List<Object> answered = new java.util.ArrayList<>();
        Map<String, Object> page = readings.page("uc", since, null, limit);
        answered.addAll((java.util.List<?>) page.get("records"));
        assertThat(reads).as("the first page reads the records").hasValue(1);
        final Object first = page.get("next");
        java.util.List<?> second = null;
        int pages = 1;
        while (page.get("next") != null) {
            page =
                    readings.page(
                            "uc",
                            since,
                            org.fuin.porelo.app.task.RecordsFrom.read(
                                    Map.of("from", page.get("next")), "from"),
                            limit);
            answered.addAll((java.util.List<?>) page.get("records"));
            second = second == null ? (java.util.List<?>) page.get("records") : second;
            assertThat(++pages).as("a page that does not move on").isLessThan(20);
        }
        assertThat(pages).as("more than one page").isGreaterThan(1);
        assertThat(reads).as("a later page reads no record file").hasValue(1);
        assertThat(answered).as("every record once, in order").isEqualTo(stored);

        now.set(now.get().plus(java.time.Duration.ofMinutes(10)).plusSeconds(1));
        final Map<String, Object> again =
                readings.page(
                        "uc",
                        since,
                        org.fuin.porelo.app.task.RecordsFrom.read(Map.of("from", first), "from"),
                        limit);
        assertThat(reads).as("a reading no longer kept is read again").hasValue(2);
        assertThat(again.get("records")).as("the same page as before").isEqualTo(second);
    }
}
