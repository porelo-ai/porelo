package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Pins the answer of a start that ends without a task - its exit code, its output lines in order,
 * its container and its action - streamed and not streamed, so the way the daemon builds it can
 * change without a client seeing a difference.
 */
class StartAnswerPinTest {

    private static final String PROJECT = "uc";

    private final FakeCommandRunner runner = new FakeCommandRunner();

    @Test
    void aShortNameThatCannotBeOneIsWrongUseBeforeAnythingIsAsked(@TempDir Path dir)
            throws Exception {
        final Map<String, Object> asked =
                Map.of("project", PROJECT, "repository", "uc", "task", "t1", "short", "Upper");

        final Answer collected = start(dir, asked, false);
        assertThat(collected.last())
                .containsEntry("container", "")
                .containsEntry("exitCode", 64)
                .containsEntry("reason", "wrong_use")
                .containsEntry("action", "CREATE");
        assertThat(collected.output())
                .containsExactly(
                        "porelo: short: use lowercase letters, digits and hyphens, starting with a"
                                + " letter; no underscore",
                        "porelo: nothing was created",
                        "");
        assertThat(collected.lines()).isEmpty();

        final Answer streamed = start(dir.resolve("streamed"), asked, true);
        assertThat(streamed.last())
                .containsEntry("container", "")
                .containsEntry("exitCode", 64)
                .containsEntry("reason", "wrong_use")
                .containsEntry("action", "CREATE")
                .containsEntry("output", List.of());
        assertThat(streamed.lines())
                .containsExactly(
                        "porelo: short: use lowercase letters, digits and hyphens, starting with a"
                                + " letter; no underscore",
                        "porelo: nothing was created");
    }

    @Test
    void aRefusalOfTheLaunchAnswersItsLinesAndItsCode(@TempDir Path dir) throws Exception {
        // Options that cannot go together: the launch refuses them before anything is made.
        final Map<String, Object> asked =
                Map.of(
                        "project",
                        PROJECT,
                        "repository",
                        "uc",
                        "task",
                        "t1",
                        "readOnly",
                        true,
                        "branch",
                        "porelo/t1");

        final Answer collected = start(dir, asked, false);
        final Answer streamed = start(dir.resolve("streamed"), asked, true);

        assertThat(collected.last())
                .containsEntry("container", "")
                .containsEntry("exitCode", 64)
                .containsEntry("reason", "wrong_use")
                .containsEntry("action", "CREATE");
        assertThat(collected.output())
                .containsExactly(
                        "porelo: --read-only works on one repository read only and with no gate,"
                                + " so it takes no --branch",
                        "");
        assertThat(streamed.last())
                .containsEntry("exitCode", 64)
                .containsEntry("reason", "wrong_use")
                .containsEntry("output", List.of());
        assertThat(streamed.lines())
                .containsExactly(
                        "porelo: --read-only works on one repository read only and with no gate,"
                                + " so it takes no --branch");
    }

    @Test
    void aTaskNameThatCannotBeOneIsRefusedByTheLaunchWithItsOwnLine(@TempDir Path dir)
            throws Exception {
        final Map<String, Object> asked =
                Map.of("project", PROJECT, "repository", "uc", "task", "9");

        final Answer collected = start(dir, asked, false);
        final Answer streamed = start(dir.resolve("streamed"), asked, true);

        assertThat(collected.last())
                .containsEntry("container", "")
                .containsEntry("action", "CREATE");
        assertThat(collected.last().get("exitCode")).isEqualTo(64);
        assertThat(collected.last()).containsEntry("reason", "wrong_use");
        assertThat(collected.output()).last().isEqualTo("");
        assertThat(collected.output().getFirst())
                .as("the refusal's own line comes first, with Porelo's prefix")
                .isEqualTo(
                        "porelo: '9' is not a task name: it needs a letter, because a name of only"
                                + " digits is what marks a login container");
        assertThat(collected.output().subList(0, collected.output().size() - 1))
                .as("streamed, the same lines go out one by one, in the same order")
                .isEqualTo(streamed.lines());
        assertThat(streamed.last())
                .containsEntry("exitCode", 64)
                .containsEntry("reason", "wrong_use");
    }

    /** What one Start call sent: every reply, in order. */
    private record Answer(List<Map<String, Object>> sent) {

        Map<String, Object> last() {
            return sent.getLast();
        }

        @SuppressWarnings("unchecked")
        List<String> output() {
            return (List<String>) sent.getLast().get("output");
        }

        /** The lines streamed before the final reply. */
        List<String> lines() {
            final List<String> lines = new ArrayList<>();
            for (final Map<String, Object> each : sent.subList(0, sent.size() - 1)) {
                if (each.get("line") instanceof String line) {
                    lines.add(line);
                }
            }
            return lines;
        }
    }

    private Answer start(final Path dir, final Map<String, Object> asked, final boolean streaming)
            throws Exception {
        Files.createDirectories(dir);
        final PoreloContext context = hooked(dir);
        projectFile(dir);
        runner.answering("ps", "");
        final AtomicReference<VarlinkServer.Method> start = new AtomicReference<>();
        final VarlinkServer capturing =
                new VarlinkServer(dir.resolve("unused.sock"), PoreloDaemon.INTERFACE) {
                    @Override
                    public VarlinkServer method(
                            String name,
                            org.fuin.porelo.wire.varlink.Allowed allowed,
                            Method method) {
                        if ("Start".equals(name)) {
                            start.set(method);
                        }
                        return this;
                    }
                };
        final ReadingSweep sweep = new ReadingSweep(java.time.Duration.ofMinutes(1));
        TaskMethods.register(
                capturing,
                context,
                org.fuin.porelo.app.model.TaskInventory.deriving(context),
                new org.fuin.porelo.app.task.TaskControl(context),
                org.fuin.porelo.app.vault.AgentSignInRuns.of(context),
                sweep);
        final List<Map<String, Object>> sent = new ArrayList<>();
        try {
            start.get()
                    .call(
                            Callers.PERSON,
                            asked,
                            new VarlinkServer.Replies() {
                                @Override
                                public void more(Map<String, Object> reply) {
                                    sent.add(reply);
                                }

                                @Override
                                public void last(Map<String, Object> reply) {
                                    sent.add(reply);
                                }

                                @Override
                                public boolean streaming() {
                                    return streaming;
                                }

                                @Override
                                public boolean open() {
                                    return true;
                                }
                            });
        } finally {
            sweep.close();
        }
        return new Answer(List.copyOf(sent));
    }

    private PoreloContext hooked(Path dir) throws IOException {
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
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .withEnforcement(org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of);
        Files.createDirectories(dir.resolve("bin"));
        for (final String name :
                List.of("porelo-hook-nft", "porelo-hook-supervisor", "porelo-hook-reader")) {
            final Path binary = dir.resolve("bin").resolve(name);
            Files.writeString(binary, "#!/bin/sh\n");
            binary.toFile().setExecutable(true);
        }
        new org.fuin.porelo.runtime.HookInstaller(
                        context.paths().hooksDirectory(), context.paths().binaryDirectory())
                .install();
        return context;
    }

    private static void projectFile(Path dir) throws IOException {
        final Path file = dir.resolve("project.yml");
        Files.writeString(
                file,
                """
                project:
                  name: "uc"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                """);
        Files.createDirectories(dir.resolve("data/porelo/projects"));
        Files.writeString(
                dir.resolve("data/porelo/projects").resolve(PROJECT), file.toAbsolutePath() + "\n");
    }
}
