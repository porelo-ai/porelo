package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.ProjectInventory;
import org.fuin.porelo.app.model.ProjectSummary;
import org.fuin.porelo.app.model.Readiness;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.LinuxProcesses;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.runtime.Containerfile;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** An inventory can read a host's projects using only the parts another package hands it. */
class ProjectInventoryPartsTest {

    @Test
    void writtenProjectsUseSuppliedTasksImagesRecipesLimitsAndMirrors(@TempDir Path dir)
            throws IOException {
        final PoreloPaths paths =
                new PoreloPaths(
                        new XdgPaths(
                                dir.resolve("config"),
                                dir.resolve("data"),
                                dir.resolve("state"),
                                dir.resolve("run"),
                                dir),
                        dir.resolve("bin"));
        final Path file =
                Files.writeString(
                        dir.resolve("project.yml"),
                        """
                project:
                  name: demo
                  security_class: guarded
                image:
                  from: base
                """);
        final Path mirror = dir.resolve("supplied-mirror.git");
        Files.createDirectories(mirror.resolve("objects"));
        final FakeCommandRunner runner =
                new FakeCommandRunner().answering("for-each-ref", "refs/porelo/incoming/work\n");
        final LimitFactors limits = LimitFactors.parse("machines=2.0");
        final AtomicInteger recipes = new AtomicInteger();
        final AtomicInteger limitsRead = new AtomicInteger();
        final AtomicInteger mirrorsRead = new AtomicInteger();
        final ProjectInventory inventory =
                new ProjectInventory(
                        new ProjectInventory.Parts(
                                () -> paths,
                                runner,
                                () ->
                                        List.of(
                                                TaskInventory.Task.builder()
                                                        .name("porelo-busy-work")
                                                        .project("busy")
                                                        .securityClass("guarded")
                                                        .state("running")
                                                        .running(true)
                                                        .helpers(0)
                                                        .agent(null)
                                                        .mode(null)
                                                        .prompt(null)
                                                        .branch(null)
                                                        .since("")
                                                        .activity(TaskInventory.Activity.UNKNOWN)
                                                        .waitingFor(null)
                                                        .clearance(null)
                                                        .label(null)
                                                        .waiting(0)
                                                        .startAction("RUNNING")
                                                        .startDetail("")
                                                        .build()),
                                () -> List.of("demo"),
                                name -> "demo".equals(name) ? file : null,
                                () -> Optional.of(Set.of("porelo/demo")),
                                image -> {
                                    assertThat(image).isEqualTo("porelo/demo");
                                    recipes.incrementAndGet();
                                    return Optional.of(
                                            Containerfile.fingerprint(
                                                    ProjectReader.plain().read(file), limits));
                                },
                                () -> {
                                    limitsRead.incrementAndGet();
                                    return limits;
                                },
                                (project, repository) -> {
                                    assertThat(project).isEqualTo("demo");
                                    assertThat(repository).isEqualTo("demo");
                                    mirrorsRead.incrementAndGet();
                                    return mirror;
                                },
                                dir.resolve("host/projects"),
                                dir.resolve("host/central"),
                                path -> Map.of("uid", 0, "mode", 0040755),
                                new LinuxProcesses(),
                                ProjectReader::plain));

        final List<ProjectSummary> projects = inventory.projects();

        assertThat(projects)
                .extracting(ProjectSummary::name)
                .containsExactly("busy", "default", "demo");
        assertThat(projects.getFirst().tasks()).isEqualTo(1);
        assertThat(projects.getFirst().running()).isEqualTo(1);
        final ProjectSummary demo = projects.get(2);
        assertThat(demo.file()).isEqualTo(file.toString());
        assertThat(demo.readiness()).isEqualTo(Readiness.READY);
        assertThat(demo.repositories())
                .singleElement()
                .satisfies(
                        repository -> {
                            assertThat(repository.mirror()).isEqualTo(mirror.toString());
                            assertThat(repository.pending()).isEqualTo(1);
                        });
        assertThat(recipes).hasValue(1);
        assertThat(limitsRead).hasValue(1);
        assertThat(mirrorsRead).hasValue(1);
        assertThat(runner.lines())
                .anyMatch(
                        line -> line.contains(mirror.toString()) && line.contains("for-each-ref"));
    }

    @Test
    void projectsUseSuppliedHostFilesAndFollowReaders(@TempDir Path dir) throws IOException {
        final Path host = Files.createDirectories(dir.resolve("host/projects"));
        final Path persons = Files.createDirectories(host.resolveSibling("persons"));
        Files.writeString(
                persons.resolve(System.getProperty("user.name") + ".json"),
                "{\"projects\":[\"demo\"]}");
        Files.writeString(
                host.resolve("demo.json"),
                """
                {"project":"demo","revision":"56420b3",
                 "address":"git@forge.example:acme/demo.git","fetch_from":null,
                 "signing_keys":[{"login":"alice","role":"admin","key":"ssh-ed25519 AAAA",
                                  "valid_from":"2026-11-02","valid_until":"2028-11-02",
                                  "revoked_since":null}],
                 "repositories":["backend"],"homeserver":null,"room":null}
                """);
        final Path central = Files.createDirectories(host.resolveSibling("central"));
        Files.writeString(
                central.resolve("demo.json"),
                """
                {"project":"demo","read_at":"2026-11-09T10:00:00Z","repositories":[],
                 "state":"taking","taking_done":1,"taking_total":2,
                 "taking_since":"2026-11-09T10:01:00Z","taking_pid":123,
                 "taking_pid_start":456,"taking_boot":"12345678-1234-1234-1234-123456789abc"}
                """);
        final PoreloPaths paths =
                new PoreloPaths(
                        new XdgPaths(
                                dir.resolve("config"),
                                dir.resolve("data"),
                                dir.resolve("state"),
                                dir.resolve("run"),
                                dir),
                        dir.resolve("bin"));
        final AtomicInteger attributesRead = new AtomicInteger();
        final AtomicInteger processesRead = new AtomicInteger();
        final ProjectInventory.Parts parts =
                new ProjectInventory.Parts(
                        () -> paths,
                        new FakeCommandRunner(),
                        List::of,
                        List::of,
                        name -> null,
                        () -> Optional.of(Set.of()),
                        image -> Optional.empty(),
                        () -> LimitFactors.DEFAULT,
                        (project, repository) -> dir.resolve("mirrors").resolve(project + ".git"),
                        dir.resolve("no-host/projects"),
                        central,
                        path -> {
                            attributesRead.incrementAndGet();
                            return Map.of(
                                    "uid", 0, "mode", Files.isDirectory(path) ? 0040755 : 0100640);
                        },
                        new LinuxProcesses(
                                path -> {
                                    processesRead.incrementAndGet();
                                    return path.toString().endsWith("boot_id")
                                            ? "12345678-1234-1234-1234-123456789abc"
                                            : "123 (host (follow)) S " + "0 ".repeat(18) + "456 0";
                                }),
                        ProjectReader::plain);

        final List<ProjectSummary> projects =
                new ProjectInventory(parts.withHostFiles(host)).projects();

        assertThat(projects).extracting(ProjectSummary::name).containsExactly("default", "demo");
        assertThat(projects.get(1).asMap(ProjectReader.plain()))
                .containsEntry("hostedHere", true)
                .containsEntry("hostState", "taking")
                .containsEntry("hostTakingDone", 1)
                .containsEntry("hostTakingTotal", 2);
        assertThat(projects.get(1).repositories())
                .extracting(repository -> repository.name())
                .containsExactly("backend");
        assertThat(attributesRead.get()).as("the supplied ownership reader is used").isPositive();
        assertThat(processesRead.get()).as("the supplied follow process is verified").isPositive();
        assertThat(new ProjectInventory(parts).projects())
                .as("changing the host path copies the parts")
                .extracting(ProjectSummary::name)
                .containsExactly("default");
    }
}
