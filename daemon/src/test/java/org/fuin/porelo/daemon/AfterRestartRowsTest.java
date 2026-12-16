package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * List names how each task a restart of the host took stands, and nothing of one it did not take.
 */
class AfterRestartRowsTest {

    private static final String INTERRUPTED = "porelo-p-night";

    private static final String STOPPED = "porelo-p-stopped";

    @TempDir Path dir;

    @Test
    void listSaysAnInterruptedTaskIsHeldAndSaysNothingOfAStoppedOne() throws IOException {
        final PoreloContext context = context();
        for (final String name : List.of(INTERRUPTED, STOPPED)) {
            final Path saved = context.paths().tasks().taskRecord(name);
            Files.createDirectories(saved);
            Files.writeString(
                    saved.resolve(org.fuin.porelo.wire.TaskProfile.FILE),
                    "{\"version\": 1, \"mode\": \"unattended\","
                            + " \"startedAt\": \"2026-01-01T00:00:00Z\"}");
            final Path record = context.paths().tasks().workRecord(name);
            Files.createDirectories(record.getParent());
            Files.writeString(
                    record,
                    "{\"task\": \""
                            + name
                            + "\", \"project\": \"p\", \"startedAt\": \"2026-01-01T00:00:00Z\""
                            + (STOPPED.equals(name)
                                    ? ", \"endedAt\": \"2026-01-01T01:00:00Z\""
                                    : "")
                            + "}");
        }
        final Path kept = context.paths().tasks().startsLetGo();
        Files.createDirectories(kept.getParent());
        Files.writeString(
                kept, "{\"boot\": \"66666666-7777-8888-9999-000000000000\", \"initStart\": 1}");

        final Map<String, Object> answer =
                TaskLifecycleMethods.list(
                        context, new TaskInventory(TaskInventory.Parts.of(context)));

        assertThat(rows(answer))
                .filteredOn(row -> INTERRUPTED.equals(row.get("name")))
                .singleElement()
                .satisfies(
                        row -> {
                            assertThat(row).containsEntry("afterRestart", "HELD");
                            assertThat(String.valueOf(row.get("afterRestartWhy")))
                                    .contains("porelo lift restart");
                        });
        assertThat(rows(answer))
                .filteredOn(row -> STOPPED.equals(row.get("name")))
                .singleElement()
                .satisfies(row -> assertThat(row).doesNotContainKey("afterRestart"));
    }

    @Test
    void watchOnceSaysItToo() throws IOException {
        final PoreloContext context = context();
        interrupted(context);
        final List<Map<String, Object>> sent = new java.util.ArrayList<>();

        TaskLifecycleMethods.handleWatch(
                context, new TaskInventory(TaskInventory.Parts.of(context)), replies(sent, false));

        assertThat(sent).hasSize(1);
        assertThat(rows(sent.getFirst()))
                .filteredOn(row -> INTERRUPTED.equals(row.get("name")))
                .singleElement()
                .satisfies(row -> assertThat(row).containsEntry("afterRestart", "HELD"));
    }

    @Test
    void watchStreamingSaysItInItsFirstAnswer() throws IOException {
        final PoreloContext context = context();
        interrupted(context);
        final List<Map<String, Object>> sent = new java.util.ArrayList<>();

        TaskLifecycleMethods.handleWatch(
                context, new TaskInventory(TaskInventory.Parts.of(context)), replies(sent, true));

        assertThat(sent).isNotEmpty();
        assertThat(rows(sent.getFirst()))
                .filteredOn(row -> INTERRUPTED.equals(row.get("name")))
                .singleElement()
                .satisfies(row -> assertThat(row).containsEntry("afterRestart", "HELD"));
    }

    /** Where the answers go; a streaming caller goes away after its first answer. */
    private static org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies(
            final List<Map<String, Object>> sent, final boolean streaming) {
        return new org.fuin.porelo.wire.varlink.VarlinkServer.Replies() {
            @Override
            public void more(final Map<String, Object> reply) {
                sent.add(reply);
            }

            @Override
            public void last(final Map<String, Object> reply) {
                sent.add(reply);
            }

            @Override
            public boolean streaming() {
                return streaming;
            }

            @Override
            public boolean open() {
                return sent.isEmpty();
            }
        };
    }

    private void interrupted(final PoreloContext context) throws IOException {
        final Path saved = context.paths().tasks().taskRecord(INTERRUPTED);
        Files.createDirectories(saved);
        Files.writeString(
                saved.resolve(org.fuin.porelo.wire.TaskProfile.FILE),
                "{\"version\": 1, \"mode\": \"unattended\","
                        + " \"startedAt\": \"2026-01-01T00:00:00Z\"}");
        final Path record = context.paths().tasks().workRecord(INTERRUPTED);
        Files.createDirectories(record.getParent());
        Files.writeString(
                record,
                "{\"task\": \""
                        + INTERRUPTED
                        + "\", \"project\": \"p\", \"startedAt\": \"2026-01-01T00:00:00Z\"}");
        final Path kept = context.paths().tasks().startsLetGo();
        Files.createDirectories(kept.getParent());
        Files.writeString(
                kept, "{\"boot\": \"66666666-7777-8888-9999-000000000000\", \"initStart\": 1}");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(final Map<String, Object> answer) {
        return ((List<?>) answer.get("tasks"))
                .stream().map(row -> (Map<String, Object>) row).toList();
    }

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
        final FakeCommandRunner runner =
                new FakeCommandRunner()
                        .answering(
                                "ps",
                                INTERRUPTED
                                        + "\tExited (137)\t\t\tp\tguarded\tr\t\t"
                                        + "1".repeat(12)
                                        + "\n"
                                        + STOPPED
                                        + "\tExited (137)\t\t\tp\tguarded\tr\t\t"
                                        + "2".repeat(12)
                                        + "\n");
        return new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), args -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }
}
