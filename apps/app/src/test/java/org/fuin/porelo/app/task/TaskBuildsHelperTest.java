package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.PlacedFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.TaskBuilds;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.HelperPid;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What a person is told about an online task's builds when the helper that follows them is not
 * there: a launch that stopped before it, or a helper that ended while the task runs.
 */
class TaskBuildsHelperTest {

    private static final String TASK = "porelo-uc-writer";

    @TempDir Path dir;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private PoreloContext context() throws IOException {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final PoreloContext context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        PlacedFixture.record(context, "uc");
        final Path clone = context.paths().projects().organizationClone("uc");
        Files.createDirectories(clone);
        Files.writeString(
                clone.resolve("project.yml"),
                """
                project:
                  name: "uc"
                  security_class: "online"
                  upstream: "git@example.com:x/uc.git"
                image:
                  from: "ubuntu:24.04"
                builds:
                  adapter: "forge"
                  address: https://forge.example/
                  credential: "forge-token"
                """);
        Files.createDirectories(context.paths().tasks().containerState(TASK));
        runner.answering("ps", TASK + "\tUp 3 minutes\t\t\tuc\tonline\n");
        return context;
    }

    private TaskBuilds.View view(final PoreloContext context) {
        return new TaskInventory(TaskInventory.Parts.of(context))
                .tasks().stream()
                        .filter(task -> task.name().equals(TASK))
                        .findFirst()
                        .orElseThrow()
                        .builds();
    }

    @Test
    void theHelperFollowsTheBranchTheStartSettled() throws IOException {

        // The branch the forge builds is the one the gate passes the push on to, as the start made
        // it from the project's scheme - not one derived from the gate's ref.
        assertThat(
                        BuildsWiring.command(
                                context(),
                                "porelo-p-builds",
                                "bugfix/porelo/builds",
                                "https://forge.example/p.git",
                                new org.fuin.porelo.core.project.Builds(
                                        "forge",
                                        "https://forge.example/",
                                        "",
                                        org.fuin.porelo.core.project.Builds.FAILURE,
                                        "forge-read")))
                .containsSequence("--branch", "bugfix/porelo/builds");
    }

    @Test
    void aLaunchThatStoppedBeforeTheHelperSaysSoForAProjectThatNamesAForge() throws IOException {

        // The launch hung in the workspace, was ended, and the task ran with nothing said about its
        // builds - neither the reader nor why there was none.
        final TaskBuilds.View view = view(context());

        assertThat(view.reader()).isEqualTo("forge");
        assertThat(view.problem()).contains("has not started");
    }

    @Test
    void aHelperThatEndedWhileTheTaskRunsSaysSoAndOneThatRunsSaysNothing() throws Exception {
        final PoreloContext context = context();
        new TaskBuilds(context.paths().tasks()).reader(TASK, "forge", "");

        assertThat(view(context).problem())
                .as("no helper's process at all")
                .contains("is not running");

        final Process helper = new ProcessBuilder("sleep", "60").start();
        try {
            HelperPid.record(
                    context.paths()
                            .tasks()
                            .containerState(TASK)
                            .resolve(BuildsWiring.HELPER + ".pid"),
                    helper.toHandle());
            assertThat(view(context).problem()).as("its helper runs").isEmpty();
        } finally {
            helper.destroyForcibly();
        }
    }
}
