package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.app.task.TaskImageSettings;
import org.fuin.porelo.app.taskstate.StartSpec;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.app.taskstate.TaskWiring;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.runtime.recording.BareRuntime;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Pins that a task without a gate starts, runs a command and stops over a runtime without the
 * image, process and host roles: its start builds no image and starts the one its project names, as
 * it is, and its removal does not count what it discards as nothing.
 */
class TaskWithoutImagesOrHostTest {

    private static final String CONTAINER = "porelo-shop-t1";

    @TempDir Path dir;

    private final BareRuntime runtime = new BareRuntime();

    private final FakeCommandRunner commands = new FakeCommandRunner();

    private PoreloContext context() {
        final XdgPaths xdg =
                new XdgPaths(
                        dir.resolve("config"),
                        dir.resolve("data"),
                        dir.resolve("state"),
                        dir.resolve("run"),
                        dir);
        return new PoreloContext(commands, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                .withRuntimes(settings -> runtime);
    }

    @Test
    void aTaskWithoutAGateStartsRunsACommandAndStops() throws IOException {
        final PoreloContext context = context();
        final Project project =
                ProjectReader.read(
                        new StringReader(
                                """
                project:
                  name: shop
                  security_class: guarded
                image:
                  from: ubuntu:24.04
                """),
                        "test");
        final StringWriter said = new StringWriter();
        final TaskRunner runner = TaskRunner.of(context);

        runner.start(
                StartSpec.builder()
                        .project(project)
                        .container(CONTAINER)
                        .environment(Map.of())
                        .wiring(TaskWiring.none())
                        .out(new PrintWriter(said, true))
                        .build());
        final org.fuin.porelo.runtime.container.CommandOutcome outcome =
                runner.execute(
                        CONTAINER,
                        Map.of(),
                        List.of("echo", "marker"),
                        dir.resolve("command.log"),
                        Duration.ofSeconds(30));
        final TaskControl.Stopped stopped = new TaskControl(context).stop(CONTAINER);

        assertThat(said.toString())
                .contains(
                        "image     porelo/shop, as it is: this machine's container runtime builds"
                                + " no images, so none was built");
        assertThat(runtime.state().described)
                .as("made from the project's image, as it is")
                .singleElement()
                .satisfies(made -> assertThat(made.image()).isEqualTo("porelo/shop"));
        assertThat(outcome.done()).isTrue();
        assertThat(runtime.state().tasks.get(CONTAINER).runs)
                .extracting(run -> run.command())
                .contains(List.of("echo", "marker"));
        assertThat(stopped.outcome()).isEqualTo(TaskControl.Outcome.STOPPED);
        assertThat(runtime.state().tasks.get(CONTAINER).running).as("stopped").isFalse();
        assertThat(runtime.state().asked)
                .as("nothing was built or asked of a host")
                .noneMatch(line -> line.startsWith("build ") || line.startsWith("hostAddress "));
    }

    @Test
    void aRemovalSaysHowManyPathsItDiscardedIsUnknown() throws IOException {
        final PoreloContext context = context();
        final Project project =
                ProjectReader.read(
                        new StringReader(
                                """
                project:
                  name: shop
                  security_class: guarded
                image:
                  from: ubuntu:24.04
                """),
                        "test");
        TaskRunner.of(context)
                .start(
                        StartSpec.builder()
                                .project(project)
                                .container(CONTAINER)
                                .environment(Map.of())
                                .wiring(TaskWiring.none())
                                .out(new PrintWriter(new StringWriter(), true))
                                .build());

        final TaskControl.Stopped removed = new TaskControl(context).remove(CONTAINER, false, true);

        assertThat(removed.removed()).as("removed: %s", removed).isTrue();
        assertThat(removed.discarded())
                .as("a runtime that tells no process of its tasks cannot count them, never zero")
                .isNull();
        assertThat(runtime.state().tasks).as("its container is gone").doesNotContainKey(CONTAINER);
    }

    @Test
    void whatATasksImageWasBuiltWithIsUnknown() {
        final RecordingRuntime.Task task = new RecordingRuntime.Task(CONTAINER, "a1b2c3d4e5f6");
        task.image = "porelo/shop";
        task.imageId = "made-from";
        runtime.state().tasks.put(CONTAINER, task);
        final PoreloContext context = context();

        assertThat(context.containers().imageOf(CONTAINER))
                .as("the task names the image it was made from")
                .isPresent();
        final var settings = TaskImageSettings.read(context, CONTAINER);
        assertThat(settings.known())
                .as("no image of its own holds what it was built with")
                .isFalse();
        assertThat(settings.recorded()).isEmpty();
    }

    @Test
    void aPreparedImageIsRefusedByTheRoleBeforeTheProjectIsTaken() throws IOException {
        Files.createDirectories(dir.resolve("config/porelo"));
        Files.writeString(
                dir.resolve("config/porelo/organization.yml"),
                "adapter: git\nsettings:\n  repository:"
                        + " https://forge.example.org/acme/organization.git\n");
        commands.failing("git", 128, "fatal: unable to access the forge");
        final PoreloContext context = context();
        final StringWriter err = new StringWriter();
        final picocli.CommandLine cli = PoreloCli.commandLine(context);
        cli.setOut(new PrintWriter(new StringWriter()));
        cli.setErr(new PrintWriter(err));

        final int code = cli.execute("task", "prepare", "-p", "not-here-yet");

        assertThat(code).isEqualTo(70);
        assertThat(err.toString())
                .isEqualTo(
                        "porelo: building a project's image needs the container runtime's image"
                                + " role, which this machine's runtime does not have: it builds"
                                + " and holds no images of its own\n");
        assertThat(commands.lines()).as("nothing cloned or fetched").isEmpty();
        assertThat(org.fuin.porelo.app.account.OrganizationProjects.of(context).names())
                .as("nothing recorded")
                .isEmpty();
        assertThat(context.paths().projects().organizationClone("not-here-yet"))
                .as("no clone")
                .doesNotExist();
        assertThat(runtime.state().asked).as("nothing asked of the runtime").isEmpty();
    }
}
