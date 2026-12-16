package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.wire.TaskMode;
import org.fuin.porelo.wire.TaskProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Test for {@link TaskInventory#tasks()}: a listing of many attached agents reads their screens
 * several at once.
 */
class TaskListingScreensTest {

    @Test
    void aListingOfTwelveAttachedAgentsTakesAboutTheTimeOfAFewScreenReadsNotTwelve(
            @TempDir final Path dir) throws Exception {

        // 'List' took 1.2 s at 10 tasks and 3.8 s at 30, a screen read of about 100 ms each in
        // turn.
        final StringBuilder listed = new StringBuilder();
        for (int i = 0; i < 12; i++) {
            final String container = "porelo-p-t" + i;
            listed.append(container).append("\tUp 4 minutes\n");
            final Path state =
                    Files.createDirectories(dir.resolve("run/porelo").resolve(container));
            new TaskProfile(
                            TaskProfile.VERSION,
                            "asker",
                            TaskMode.AGENT,
                            null,
                            "porelo/work",
                            "2026-10-07T12:00:00Z",
                            null)
                    .writeTo(state);
        }
        final AtomicInteger reads = new AtomicInteger();
        final CommandRunner runner =
                command -> {
                    final String said = command.toString();
                    if (said.contains("capture-pane")) {
                        reads.incrementAndGet();
                        try {
                            Thread.sleep(200);
                        } catch (final InterruptedException ex) {
                            Thread.currentThread().interrupt();
                        }
                        return new CommandResult(command, 0, "stub: at work, nothing asked\n", "");
                    }
                    return new CommandResult(
                            command, 0, said.contains(" ps") ? listed.toString() : "", "");
                };
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    default -> null;
                                },
                        dir);
        final PoreloContext context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        final org.fuin.porelo.agent.api.AgentDefinition declared =
                org.fuin.porelo.agent.api.AgentDefinitionReader.read(
                        new java.io.StringReader(
                                """
                name: asker
                binary: asker
                git_identity: { name: A, email: a@example.com }
                headless: { prompt_flag: "-p" }
                session:
                  waiting:
                    screen:
                      - { contains: "Trust this folder?", in_last_lines: 3, for: "trust" }
                """),
                        "asker.yaml");
        final TaskInventory inventory =
                new TaskInventory(
                        TaskInventory.Parts.of(context),
                        new AgentWaiting(
                                context,
                                java.time.Clock.systemUTC(),
                                () -> Map.of("asker", Optional.of(declared))));

        final long started = System.nanoTime();
        final var tasks = inventory.tasks();
        final Duration took = Duration.ofNanos(System.nanoTime() - started);

        assertThat(tasks).hasSize(12);
        assertThat(reads.get()).as("each screen read once").isEqualTo(12);
        assertThat(took)
                .as("12 reads of 200 ms, eight at a time")
                .isLessThan(Duration.ofMillis(1200));
    }
}
