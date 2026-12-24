package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.model.HandIns;
import org.fuin.porelo.app.model.TaskBuilds;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WatchChangeTest {

    private static TaskInventory.Task task(
            final String state, final HandIns.Summary handIns, final TaskBuilds.View builds) {
        return TaskInventory.Task.builder()
                .name("porelo-uc-shell-2")
                .project("uc")
                .securityClass("online")
                .state(state)
                .running(true)
                .helpers(1)
                .agent("example")
                .mode("AGENT")
                .prompt(null)
                .branch("refs/heads/shell")
                .since("2026-10-06T12:00:00Z")
                .activity(TaskInventory.Activity.WORKING)
                .waitingFor(null)
                .clearance("prompt")
                .label(null)
                .waiting(0)
                .startAction("RUNNING")
                .startDetail("")
                .repository("uc")
                .handIns(handIns)
                .builds(builds)
                .build();
    }

    private static PoreloContext context(Path dir) {
        final var runner = new FakeCommandRunner();
        runner.answering("ps", "porelo-uc-shell-2\tUp 4 minutes\t1788500000\t0\tuc\tguarded\n");
        final var xdg =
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
        return new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    @Test
    void aLogWrittenAgainDoesNotChangeTheList(@TempDir Path dir) throws IOException {
        // Resending a busy task list on every log line floods an open Watch.
        final var context = context(dir);
        final var state = context.paths().tasks().containerState("porelo-uc-shell-2");
        Files.createDirectories(state);
        final var log = Files.writeString(state.resolve("task.log"), "first\n");
        final var first = Instant.parse("2026-10-01T10:00:00Z");
        final var second = first.plusSeconds(1);
        Files.setLastModifiedTime(log, FileTime.from(first));
        final var before = new TaskInventory(TaskInventory.Parts.of(context)).tasks().getFirst();
        Files.writeString(log, "second\n");
        Files.setLastModifiedTime(log, FileTime.from(second));
        final var after = new TaskInventory(TaskInventory.Parts.of(context)).tasks().getFirst();

        assertThat(after.asMap().get("lastWrote"))
                .as("the reply carries the new timestamp even when it does not trigger Watch")
                .isEqualTo(second.toString());
        assertThat(before.asMap().get("lastWrote"))
                .as("the two observations really have different log write times")
                .isEqualTo(first.toString());
        assertThat(WireRows.withoutAge(after))
                .as("a log timestamp alone must not resend the list")
                .isEqualTo(WireRows.withoutAge(before));
        Files.setLastModifiedTime(log, FileTime.from(Instant.now().plusSeconds(3600)));
        final var working = new TaskInventory(TaskInventory.Parts.of(context)).tasks().getFirst();
        assertThat(working.activity())
                .as("fresh output changes quiet to working")
                .isEqualTo(TaskInventory.Activity.WORKING);
        assertThat(WireRows.withoutAge(working))
                .as("an activity change must still resend the list")
                .isNotEqualTo(WireRows.withoutAge(after));
    }

    @Test
    void aNewMessageChangesTheList(@TempDir Path dir) throws IOException {
        // An interface must learn that a task has messages waiting without polling another call.
        final var context = context(dir);
        final var before = new TaskInventory(TaskInventory.Parts.of(context)).tasks().getFirst();
        final var mailbox = new Mailbox(context.paths().messaging().mailbox("porelo-uc-shell-2"));
        mailbox.create();
        Files.writeString(mailbox.inboxNew().resolve("one.json"), "{}");
        final var after = new TaskInventory(TaskInventory.Parts.of(context)).tasks().getFirst();

        assertThat(WireRows.withoutAge(after))
                .as("a new inbox message must resend the list")
                .isNotEqualTo(WireRows.withoutAge(before));
    }

    private static final TaskBuilds.Seen RUNNING =
            new TaskBuilds.Seen(
                    "c".repeat(40),
                    "running",
                    List.of(),
                    "2026-10-06T12:00:00Z",
                    "",
                    "0123456789ab");

    @Test
    void theAgeOfTheStateIsNoChange() {
        assertThat(
                        WireRows.withoutAge(
                                task(
                                        "Up 3 seconds",
                                        HandIns.Summary.none(),
                                        TaskBuilds.View.none())))
                .isEqualTo(
                        WireRows.withoutAge(
                                task(
                                        "Up 4 seconds",
                                        HandIns.Summary.none(),
                                        TaskBuilds.View.none())));
    }

    @Test
    void everythingAClientIsSentIsAChangeTheBuildsAndTheHandedFilesAmongIt() {
        final String before =
                WireRows.withoutAge(
                        task(
                                "Up 3 seconds",
                                HandIns.Summary.none(),
                                new TaskBuilds.View("stub-forge", "", List.of())));

        assertThat(
                        WireRows.withoutAge(
                                task(
                                        "Up 3 seconds",
                                        HandIns.Summary.none(),
                                        new TaskBuilds.View("stub-forge", "", List.of(RUNNING)))))
                .as("a push's build")
                .isNotEqualTo(before);
        assertThat(
                        WireRows.withoutAge(
                                task(
                                        "Up 3 seconds",
                                        HandIns.Summary.none(),
                                        new TaskBuilds.View(
                                                "stub-forge", "not installed", List.of()))))
                .as("a reader's problem")
                .isNotEqualTo(before);
        assertThat(
                        WireRows.withoutAge(
                                task(
                                        "Up 3 seconds",
                                        new HandIns.Summary(
                                                "0123456789ab",
                                                64,
                                                List.of(
                                                        new HandIns.HandedFile(
                                                                "spec.pdf",
                                                                3,
                                                                "a".repeat(64),
                                                                "2026-10-06T12:00:00Z",
                                                                "core",
                                                                "0123456789ab",
                                                                null))),
                                        new TaskBuilds.View("stub-forge", "", List.of()))))
                .as("a handed-in file")
                .isNotEqualTo(before);
    }

    // A stop writes the record's end after the container stopped: without its own change, a reader
    // that looks when the row changes finds the task still working and never looks again.
    @Test
    void aRecordWrittenAfterTheRowChangedChangesTheRowAgain(@TempDir Path dir) throws IOException {
        final var context = context(dir);
        final var inventory = new TaskInventory(TaskInventory.Parts.of(context));
        final var task = inventory.tasks().getFirst();
        assertThat(inventory.row(task)).as("no record").doesNotContainKey("recordUpdatedAt");
        final var records = new org.fuin.porelo.app.task.TaskRunRecords(context);
        records.started("porelo-uc-shell-2", "uc", null, java.util.Map.of(), null, null, "agent");
        final var before = inventory.row(task);
        assertThat(before.get("recordUpdatedAt"))
                .as("the record's own write time")
                .isEqualTo(stored(records).get("updatedAt"));
        records.stopped("porelo-uc-shell-2");
        final var after = inventory.row(task);

        assertThat(after.get("recordUpdatedAt"))
                .as("the time of the write that holds the end")
                .isEqualTo(stored(records).get("updatedAt"));
        assertThat(stored(records).get("end")).as("read then, it has its end").isEqualTo("stopped");
        assertThat(WireRows.withoutAge(after))
                .as("Watch sends the row again")
                .isNotEqualTo(WireRows.withoutAge(before));
        Files.writeString(context.paths().tasks().workRecord("porelo-uc-shell-2"), "{");
        assertThat(inventory.row(task))
                .as("one that cannot be read has no time")
                .doesNotContainKey("recordUpdatedAt");
    }

    private static Map<String, Object> stored(final org.fuin.porelo.app.task.TaskRunRecords records)
            throws IOException {
        return records.since("uc", Instant.EPOCH).getFirst();
    }
}
