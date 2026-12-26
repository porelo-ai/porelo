package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.DefaultProjectUpkeep;
import org.fuin.porelo.app.model.HandIns;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Default-project, source and hand-in readers can be composed outside their own package. */
class InventoryHelperPartsTest {

    @Test
    void defaultProjectUsesSuppliedPathsAndRepositoryActions(@TempDir Path dir) throws Exception {
        final AtomicInteger proposals = new AtomicInteger();
        final AtomicInteger forgotten = new AtomicInteger();
        final List<DefaultProject.Entry> sources = new java.util.ArrayList<>();
        final DefaultProject project =
                new DefaultProject(
                        new DefaultProject.Parts(() -> paths(dir), ProjectReader::plain));
        final DefaultProjectUpkeep upkeep =
                new DefaultProjectUpkeep(
                        project,
                        new DefaultProjectUpkeep.Parts(
                                (model, repository) -> {
                                    assertThat(model.name()).isEqualTo("default");
                                    assertThat(repository).isEqualTo("app");
                                    forgotten.incrementAndGet();
                                    return List.of();
                                },
                                entry -> {
                                    proposals.incrementAndGet();
                                    return true;
                                },
                                sources::add));
        final var entry = project.add("https://forge.example/app.git", "app", "");

        assertThat(project.entries()).containsExactly(entry);
        assertThat(upkeep.proposal(entry)).isEqualTo(DefaultProject.Proposal.CONFIGURED);
        assertThat(ProjectReader.plain().read(project.file()).allRepositories())
                .extracting(repository -> repository.name())
                .contains("app");
        assertThat(upkeep.remove("app")).isEmpty();
        assertThat(project.entries()).isEmpty();
        assertThat(proposals).hasValue(1);
        assertThat(forgotten).hasValue(1);
        assertThat(sources).containsExactly(entry);
    }

    @Test
    void projectSourceUsesSuppliedDefaultFileAndWrittenProjectPaths(@TempDir Path dir)
            throws IOException {
        final PoreloPaths paths = paths(dir);
        final Path defaultFile = Files.writeString(dir.resolve("default.yml"), "default");
        final Path written = paths.projects().defaultProjectFile("demo");
        Files.createDirectories(written.getParent());
        Files.writeString(written, "project:\n  name: demo\n");
        final AtomicInteger defaults = new AtomicInteger();
        final ProjectSource.Parts parts =
                new ProjectSource.Parts(
                        () -> paths,
                        () -> {
                            defaults.incrementAndGet();
                            return defaultFile;
                        });

        assertThat(ProjectSource.resolve(parts, "default").file()).isEqualTo(defaultFile);
        assertThat(ProjectSource.resolve(parts, "demo").file()).isEqualTo(written);
        assertThat(ProjectSource.resolve(parts, "demo").outcome())
                .isEqualTo(ProjectSource.Outcome.RECORDED);
        assertThat(defaults).hasValue(1);
    }

    @Test
    void handInsUseSuppliedCommandsClockAndEventWriter(@TempDir Path dir) throws IOException {
        final PoreloPaths paths = paths(dir);
        final Instant now = Instant.parse("2026-11-10T12:00:00Z");
        final Path source = Files.writeString(dir.resolve("notes.txt"), "hello");
        final List<String> events = new ArrayList<>();
        final AtomicInteger commands = new AtomicInteger();
        final HandIns handIns =
                new HandIns(
                        new HandIns.Parts(
                                () -> paths.tasks(),
                                () ->
                                        (container, command, stdin) -> {
                                            assertThat(container).isEqualTo("porelo-demo-work");
                                            if (stdin != null) assertThat(stdin).isEqualTo(source);
                                            commands.incrementAndGet();
                                            return 0;
                                        },
                                Clock.fixed(now, ZoneOffset.UTC),
                                (container, detail) -> events.add(container + " " + detail)));

        final HandIns.HandedFile handed =
                handIns.give("porelo-demo-work", "notes.txt", source, "operator");

        assertThat(handed.at()).isEqualTo(now.toString());
        assertThat(handIns.summary("porelo-demo-work").files()).containsExactly(handed);
        assertThat(handIns.record("porelo-demo-work"))
                .singleElement()
                .satisfies(entry -> assertThat(entry.event()).isEqualTo(HandIns.GIVEN));
        assertThat(commands).hasValue(3);
        assertThat(events)
                .singleElement()
                .asString()
                .contains("porelo-demo-work", "notes.txt", handed.sha256());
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
