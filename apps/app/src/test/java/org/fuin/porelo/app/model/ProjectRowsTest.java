package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link ProjectRows}, the rows of the project list before they are filled in. */
class ProjectRowsTest {

    @TempDir Path dir;

    private PoreloContext context() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        arguments -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    private ProjectRows.Gathered gather(final PoreloContext context) {
        return new ProjectRows(
                        ProjectInventory.Parts.of(context).withHostFiles(dir.resolve("host/files")),
                        new ProjectUsage(context.paths(), context.runner()))
                .gather();
    }

    @Test
    void anEmptyMachineStillHasTheDefaultProject() {
        final ProjectRows.Gathered rows = gather(context());

        assertThat(rows.found()).containsOnlyKeys(DefaultProject.NAME);
        final ProjectSummary row = rows.found().get(DefaultProject.NAME);
        assertThat(row.securityClass()).isEqualTo("guarded");
        assertThat(row.mirror()).as("the default project has no mirror of its own").isNull();
        assertThat(row.tasks()).isZero();
        assertThat(rows.untaken()).isEmpty();
        assertThat(rows.perRepository()).isEmpty();
    }

    @Test
    void aMirroredProjectIsGatheredAfterTheDefaultWithItsMirror() throws Exception {
        final PoreloContext context = context();
        final Path mirror =
                Files.createDirectories(dir.resolve("data/porelo/mirrors").resolve("uc.git"));

        final ProjectRows.Gathered rows = gather(context);

        assertThat(rows.found().keySet())
                .as("in the order gathered, not yet sorted")
                .containsExactly(DefaultProject.NAME, "uc");
        final ProjectSummary row = rows.found().get("uc");
        assertThat(row.mirror()).isEqualTo(mirror.toString());
        assertThat(row.pending()).as("a directory that is no repository").isZero();
        assertThat(row.securityClass()).isNull();
        assertThat(row.file()).isNull();
    }
}
