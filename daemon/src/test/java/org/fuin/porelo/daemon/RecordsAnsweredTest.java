package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.task.TaskRunRecords;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.daemon.taskhistory.RecordsRequest;
import org.fuin.porelo.contracts.daemon.taskhistory.TaskRecord;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.Parameters;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What {@code Records} answers of a kept work record.
 *
 * <p>The harm guarded: a project whose records cannot be read any more because one of them is an
 * older build's, and a value Porelo keeps that its clients are silently never told.
 */
class RecordsAnsweredTest {

    private static final String TASK = "porelo-uc-work";

    private static final Instant SINCE = Instant.parse("2026-01-01T00:00:00Z");

    @TempDir Path dir;

    @Test
    void aRecordOfAnOlderBuildIsAnsweredWithWhatItLacksEmptyAndStaysAsItWas() throws Exception {
        final PoreloContext context = context();
        started(context);
        final Path file = context.paths().tasks().workRecord(TASK);
        final Map<String, Object> stored = new LinkedHashMap<>();
        ((Map<?, ?>) Json.parseExact(Files.readString(file, StandardCharsets.UTF_8)))
                .forEach((name, value) -> stored.put(String.valueOf(name), value));
        List.of(
                        "workspace",
                        "rights",
                        "readLanded",
                        "projectServices",
                        "noAgent",
                        "runtime",
                        "lacks",
                        "weaker")
                .forEach(stored::remove);
        stored.put(
                "agentEnded",
                Map.of("at", "2026-11-10T11:58:00Z", "finished", true, "error", "broke"));
        final String written = Json.write(stored);
        Files.writeString(file, written, StandardCharsets.UTF_8);

        final TaskRecord record = answered(context).getFirst();

        assertThat(record.runtime()).isNull();
        assertThat(record.lacks()).isNull();
        assertThat(record.weaker()).as("a record that says nothing of it").isTrue();
        assertThat(record.workspace()).isEmpty();
        assertThat(record.rights()).isEmpty();
        assertThat(record.readLanded()).isEmpty();
        assertThat(record.projectServices()).isFalse();
        assertThat(record.noAgent()).as("unknown, never false").isNull();
        final var ended = record.agentEnded();
        assertThat(ended).isNotNull();
        assertThat(ended.error()).as("what it kept").isEqualTo("broke");
        assertThat(ended.source()).isEmpty();
        assertThat(ended.unpushed()).isZero();
        assertThat(ended.answer()).isEmpty();
        assertThat(ended.answerCut()).isFalse();
        assertThat(ended.limit()).isFalse();
        assertThat(Files.readString(file, StandardCharsets.UTF_8))
                .as("the stored record")
                .isEqualTo(written);
    }

    @Test
    void everyMemberARecordKeepsIsAnswered() throws Exception {
        final PoreloContext context = context();
        started(context);

        final Map<String, Object> kept =
                TaskHistoryMethods.complete(
                        new TaskRunRecords(context).since("uc", SINCE).getFirst());

        assertThat(TaskRecord.read(kept).unknown()).as("members the contract lacks").isEmpty();
        final TaskRecord record = answered(context).getFirst();
        assertThat(record.noAgent()).isFalse();
        assertThat(record.rights()).containsExactlyInAnyOrder("push", "report");
        assertThat(record.callerKey()).isEqualTo("key-1");
        assertThat(record.parameters()).containsOnlyKeys("p");
        assertThat(record.runtime()).isEqualTo("standard");
        assertThat(record.lacks()).containsExactly("gate");
        assertThat(record.weaker()).as("a task without a gate").isTrue();
    }

    private static void started(final PoreloContext context) throws IOException {
        new TaskRunRecords(context)
                .started(
                        TASK,
                        "uc",
                        "web",
                        Map.of("p", new Parameters.Given(List.of("a"), "client")),
                        "worker-one",
                        "m",
                        "agent",
                        "high",
                        "key-1",
                        new TaskParts(
                                TaskParts.Workspace.OWN,
                                List.of(),
                                true,
                                Set.of(Right.PUSH, Right.REPORT),
                                false),
                        null,
                        org.fuin.porelo.app.taskstate.TaskProtection.of(
                                "standard", List.of("gate")));
    }

    private static List<TaskRecord> answered(final PoreloContext context) {
        try (ReadingSweep sweep = new ReadingSweep(Duration.ofMinutes(1))) {
            return new TaskHistoryMethods(context, sweep)
                    .records(
                            ContractCalls.call(
                                    Callers.PERSON,
                                    RecordsRequest::read,
                                    Map.of("project", "uc", "since", SINCE.toString())))
                    .records();
        }
    }

    private PoreloContext context() {
        final XdgPaths xdg =
                new XdgPaths(
                        dir.resolve("config"),
                        dir.resolve("data"),
                        dir.resolve("state"),
                        dir.resolve("run"),
                        dir);
        return new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        args -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }
}
