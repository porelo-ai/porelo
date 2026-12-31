package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.agent.api.AgentDefinitionReader;
import org.fuin.porelo.agent.api.AgentEnd;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.model.AgentEnding;
import org.fuin.porelo.app.model.AgentWaiting;
import org.fuin.porelo.app.model.HandIns;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.runtime.ContainerSummary;
import org.fuin.porelo.runtime.Podman;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.TaskMode;
import org.fuin.porelo.wire.TaskProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Inventory readers supplied outside the model package need no machine context. */
class TaskInventoryPartsTest {

    @Test
    void onlineTasksUseSuppliedBuildGateScreenAndEndingReaders(@TempDir Path dir)
            throws IOException {
        final PoreloPaths paths = paths(dir);
        final String container = "porelo-demo-work";
        final Instant now = Instant.parse("2026-11-10T12:00:00Z");
        final Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        final Path state = Files.createDirectories(paths.tasks().containerState(container));
        new TaskProfile(
                        TaskProfile.VERSION,
                        "example",
                        TaskMode.AGENT,
                        null,
                        "refs/porelo/incoming/work",
                        now.minusSeconds(600).toString(),
                        null)
                .writeTo(state);
        Files.setLastModifiedTime(
                Files.writeString(state.resolve("task.log"), "run ended\n"),
                FileTime.from(now.minusSeconds(120)));
        final Path file =
                Files.writeString(
                        dir.resolve("project.yml"),
                        """
                project:
                  name: demo
                  security_class: online
                  upstream: https://forge.example/demo.git
                image:
                  from: base
                builds:
                  adapter: fake-builds
                  address: https://forge.example/
                  credential: forge-read
                """);
        final Path mirror = Files.createDirectories(dir.resolve("fake-mirror.git"));
        final FakeCommandRunner gates =
                new FakeCommandRunner().answering("for-each-ref", "refs/porelo/incoming/work\n");
        final FakeCommandRunner commands = new FakeCommandRunner().answering("git status", "2 3");
        final AtomicInteger sources = new AtomicInteger();
        final AtomicInteger mirrors = new AtomicInteger();
        final AtomicInteger screens = new AtomicInteger();
        final AtomicInteger declarations = new AtomicInteger();
        final AtomicInteger endings = new AtomicInteger();
        final var definition =
                AgentDefinitionReader.read(
                        new StringReader(
                                """
                name: example
                binary: example
                git_identity: { name: Example, email: example@example.invalid }
                headless: { prompt_flag: "-p" }
                session:
                  waiting:
                    screen:
                      - { contains: "Confirm this step?", in_last_lines: 3, for: "a decision" }
                """),
                        "example.yaml");
        final AgentWaiting waiting =
                new AgentWaiting(
                        new AgentWaiting.Parts(
                                () -> paths,
                                () -> LimitFactors.DEFAULT,
                                name -> {
                                    screens.incrementAndGet();
                                    return "Confirm this step?";
                                },
                                () -> {
                                    declarations.incrementAndGet();
                                    return Map.of("example", Optional.of(definition));
                                }),
                        clock);
        final AgentEnding ending =
                new AgentEnding(
                        new AgentEnding.Parts(
                                () -> new Podman(commands).commands(),
                                clock,
                                (agent, lines) -> {
                                    assertThat(agent).isEqualTo("example");
                                    assertThat(lines).contains("run ended");
                                    endings.incrementAndGet();
                                    return new AgentEnd(false, "run failed", AgentEnd.AGENT, null);
                                },
                                agent -> null));
        final TaskInventory inventory =
                new TaskInventory(
                        new TaskInventory.Parts(
                                () -> paths,
                                gates,
                                () ->
                                        List.of(
                                                new ContainerSummary(
                                                        container,
                                                        "Up 4 minutes",
                                                        "",
                                                        "demo",
                                                        "online")),
                                List::of,
                                Map::of,
                                () -> false,
                                name -> false,
                                name -> HandIns.Summary.none(),
                                summary ->
                                        new TaskIdentities.Found(
                                                new TaskIdentity(
                                                        TaskIdentity.Format.ENCODED,
                                                        "demo",
                                                        "work",
                                                        container,
                                                        "recorded")),
                                project -> {
                                    assertThat(project).isEqualTo("demo");
                                    sources.incrementAndGet();
                                    return file;
                                },
                                (project, repository) -> {
                                    mirrors.incrementAndGet();
                                    return mirror;
                                },
                                ProjectReader::plain),
                        waiting,
                        ending);

        final TaskInventory.Task task = inventory.tasks().getFirst();

        assertThat(task.builds().reader()).isEqualTo("fake-builds");
        assertThat(task.builds().problem()).contains("not started");
        assertThat(task.derived().screen()).isEqualTo(AgentWaiting.Screen.WAITING);
        assertThat(task.derived().waitingFor()).isEqualTo("a decision");
        assertThat(task.agentEnded()).isNotNull();
        assertThat(task.agentEnded().error()).isEqualTo("run failed");
        assertThat(task.agentEnded().unpushed()).isEqualTo(5);
        assertThat(sources).hasValue(1);
        assertThat(mirrors).hasValue(1);
        assertThat(screens).hasValue(1);
        assertThat(declarations).hasValue(1);
        assertThat(endings).hasValue(1);
        assertThat(gates.lines())
                .anyMatch(
                        line -> line.contains(mirror.toString()) && line.contains("for-each-ref"));
        assertThat(commands.lines()).anyMatch(line -> line.contains("git status"));
    }

    /** Every helper whose token only the vault keeps over a restart of the machine. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"gate", "vault", "repository"})
    void tasksUseSuppliedIdentityStateAndVaultReaders(final String helper, @TempDir Path dir)
            throws IOException {
        final PoreloPaths paths = paths(dir);
        final String container = "porelo-demo-encoded";
        final Path record = Files.createDirectories(paths.tasks().taskRecord(container));
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        helper, List.of(), Map.of(), TaskHelpers.BEFORE)))
                .writeTo(record);
        final AtomicBoolean vaultLocked = new AtomicBoolean(true);
        final HandIns.Summary handed = new HandIns.Summary("run", 123, List.of());
        final TaskInventory inventory =
                new TaskInventory(
                        new TaskInventory.Parts(
                                () -> paths,
                                new FakeCommandRunner(),
                                () ->
                                        List.of(
                                                new ContainerSummary(
                                                        container,
                                                        "Exited (0)",
                                                        "",
                                                        "demo",
                                                        "guarded")),
                                () -> List.of(container, "porelo-unrecognized"),
                                () ->
                                        Map.of(
                                                "porelo-gone",
                                                new TaskReservations.Owner("demo", "gone")),
                                vaultLocked::get,
                                name -> true,
                                name -> handed,
                                summary ->
                                        new TaskIdentities.Found(
                                                new TaskIdentity(
                                                        TaskIdentity.Format.ENCODED,
                                                        "demo",
                                                        "work",
                                                        container,
                                                        "recorded")),
                                project -> null,
                                (project, repository) ->
                                        dir.resolve("mirrors").resolve(project + ".git"),
                                ProjectReader::plain));

        final List<TaskInventory.Task> tasks = inventory.tasks();

        assertThat(tasks).extracting(TaskInventory.Task::name).containsExactly(container);
        assertThat(tasks.getFirst().shortName()).isEqualTo("work");
        assertThat(tasks.getFirst().handIns()).isEqualTo(handed);
        assertThat(tasks.getFirst().startAction()).isEqualTo("NEEDS_VAULT");
        assertThat(inventory.unrecognized(tasks)).containsExactly("porelo-unrecognized");
        assertThat(inventory.gone())
                .containsExactly(new TaskInventory.Gone("porelo-gone", "demo", "gone"));

        assertThat(tasks.getFirst().asMap()).containsEntry("takeOutLimit", 64L * 1024 * 1024);
        final Path limit = record.resolve(TaskRunner.TAKE_OUT_LIMIT_FILE);
        Files.writeString(limit, "5");
        assertThat(inventory.tasks().getFirst().asMap())
                .as("the limit it was made with, beside the one for a file handed in")
                .containsEntry("takeOutLimit", 5L)
                .containsEntry("handInLimit", 123L);
        Files.writeString(limit, "lots");
        assertThat(inventory.tasks().getFirst().asMap())
                .as("nothing comes out of a task whose limit cannot be read")
                .containsEntry("takeOutLimit", 0L);

        vaultLocked.set(false);
        assertThat(inventory.tasks().getFirst().startAction())
                .as("the same inventory reads the current vault state")
                .isEqualTo("RESUME");
    }

    private static PoreloPaths paths(final Path dir) {
        return new PoreloPaths(
                new XdgPaths(
                        dir.resolve("config"),
                        dir.resolve("data"),
                        dir.resolve("state"),
                        dir.resolve("run"),
                        dir),
                dir.resolve("bin"));
    }
}
