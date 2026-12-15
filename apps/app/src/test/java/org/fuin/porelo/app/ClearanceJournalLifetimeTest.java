package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.core.config.XdgPaths;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A clearance journal outlives its task as a record, and is never read by the next task of the
 * name.
 */
class ClearanceJournalLifetimeTest {

    private final StoppingCommandRunner runner = new StoppingCommandRunner();

    private PoreloContext context(final Path dir) throws IOException {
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
        final PoreloContext context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        TaskIdentityFixture.record(
                context.paths(), "porelo-uc-shell", "uc", "shell", "a".repeat(64));
        return context;
    }

    private Path journal(final PoreloContext context) throws IOException {
        final Path journal = context.paths().tasks().clearanceJournal("porelo-uc-shell");
        Files.createDirectories(journal.getParent());
        return Files.writeString(
                journal, "{\"key\":\"tcp/192.0.2.1/443\",\"verdict\":\"allow\"}\n");
    }

    @Test
    void stoppingKeepsTheDecisionsForTheSameTaskToResumeWith(@TempDir final Path dir)
            throws IOException {
        final PoreloContext context = context(dir);
        final Path journal = journal(context);
        runner.answering(
                "ps",
                LegacyTaskFixture.listed(
                        "porelo-uc-shell\tUp 4 minutes\t1700000000\t0\tuc\tguarded\n",
                        "a".repeat(64)));

        new TaskControl(context).stop("porelo-uc-shell");

        assertThat(journal).exists();
    }

    @Test
    void removingKeepsTheRecordWhereTheNextTaskOfTheNameDoesNotReadIt(@TempDir final Path dir)
            throws IOException {
        // A new task of the same project and name gets the same container name, and read this
        // journal back: an address allowed for the removed task was open in the new one without
        // being asked.
        final PoreloContext context = context(dir);
        final Path journal = journal(context);
        runner.answering(
                "ps",
                LegacyTaskFixture.listed(
                        "porelo-uc-shell\tExited (143)\t1700000000\t1700000100\tuc\tguarded\n",
                        "a".repeat(64)));

        new TaskControl(context).remove("porelo-uc-shell", false, true);

        assertThat(journal).doesNotExist();
        try (var kept = Files.list(journal.getParent())) {
            assertThat(kept.map(path -> path.getFileName().toString()))
                    .singleElement()
                    .asString()
                    .startsWith("porelo-uc-shell.removed-")
                    .endsWith(".jsonl");
        }
    }
}
