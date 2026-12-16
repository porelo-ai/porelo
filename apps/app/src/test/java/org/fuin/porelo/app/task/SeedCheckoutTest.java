package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link WorkspaceSetup#ownCheckout}: an empty mirror is seeded from where a command runs
 * only when that is the project's own repository.
 */
class SeedCheckoutTest {

    private static Path repository(Path dir, String projectFile) {
        new ProcessCommandRunner().runOrFail(Command.of("git", "init", "-q", dir.toString()));
        try {
            if (projectFile != null) {
                Files.writeString(dir.resolve("project.yml"), projectFile);
            }
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
        return dir;
    }

    @Test
    void aCheckoutThatIsNotTheProjectsOwnSeedsNothing(@TempDir Path dir) throws Exception {

        // Through the daemon the directory is its home: a home kept in git gave the agent's mirror
        // its whole history.
        final Path dotfiles = repository(Files.createDirectories(dir.resolve("home")), null);
        final Path other =
                repository(
                        Files.createDirectories(dir.resolve("other")),
                        "project:\n  name: \"someone-else\"\n  security_class: \"guarded\"\nimage:\n  from: \"ubuntu:24.04\"\n");
        final Path own =
                repository(
                        Files.createDirectories(dir.resolve("own")),
                        "project:\n  name: \"uc\"\n  security_class: \"guarded\"\nimage:\n  from: \"ubuntu:24.04\"\n");

        assertThat(WorkspaceSetup.ownCheckout(ProjectReader.plain(), "uc", dotfiles)).isNull();
        assertThat(WorkspaceSetup.ownCheckout(ProjectReader.plain(), "uc", other)).isNull();
        assertThat(WorkspaceSetup.ownCheckout(ProjectReader.plain(), "uc", own))
                .isEqualTo(own.toRealPath());
    }

    @Test
    void aCheckoutReachedThroughALinkedDirectoryIsStillTheProjectsOwn(@TempDir Path dir)
            throws Exception {
        final Path own =
                repository(
                        Files.createDirectories(dir.resolve("own")),
                        "project:\n  name: \"uc\"\n  security_class: \"guarded\"\nimage:\n  from: \"ubuntu:24.04\"\n");
        final Path link = Files.createSymbolicLink(dir.resolve("link"), own);

        assertThat(
                        WorkspaceSetup.ownCheckout(
                                ProjectReader.plain(),
                                "uc",
                                link.resolve("project.yml")
                                        .toAbsolutePath()
                                        .normalize()
                                        .resolveSibling(".")))
                .isEqualTo(own.toRealPath());
    }
}
