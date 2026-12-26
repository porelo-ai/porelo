package org.fuin.porelo.app.base;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.account.AccountConfig;
import org.fuin.porelo.app.account.StandardInput;
import org.fuin.porelo.app.account.VaultPrompt;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A context and every copy read project files with the placement they were handed. */
class HandedProjectReaderTest {

    @TempDir private Path dir;

    private PoreloContext root() {
        return new PoreloContext(
                command -> {
                    throw new AssertionError("no command runs here");
                },
                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                arguments -> 0);
    }

    @Test
    void aTestContextReadsWithoutPlacement() throws Exception {
        final Path file =
                Files.writeString(
                        dir.resolve("project.yml"),
                        """
                        project:
                          name: demo
                          security_class: guarded
                        image:
                          from: ubuntu:24.04
                        """);
        final PoreloContext placed =
                root().withProjectReader(
                                ProjectReader.placing(
                                        project -> project.toBuilder().name("placed").build()));

        assertThat(placed.projectReader().read(file).name()).isEqualTo("placed");
        assertThat(root().projectReader().read(file).name()).isEqualTo("demo");
    }

    @Test
    void everyCopyKeepsTheReaderItWasHanded() {
        final ProjectReader reader =
                ProjectReader.placing(project -> project.toBuilder().name("placed").build());
        final PoreloContext root = root().withProjectReader(reader);

        assertThat(
                        List.of(
                                root.recognizingTasks(),
                                root.asking(VaultPrompt.NOBODY),
                                root.reading(StandardInput.none()),
                                root.namedAs(() -> "copy"),
                                root.withAccount(AccountConfig.DEFAULT),
                                root.withLimits(LimitFactors.DEFAULT),
                                root.withRuntimes(root.runtimes()),
                                root.withEnforcement(root.enforcements()),
                                root.withHostVault(new HostVaultOwner()),
                                root.readingAccount().recognizingTasks(),
                                new VaultSession().heldBy(root)))
                .allSatisfy(copy -> assertThat(copy.projectReader()).isSameAs(reader));
    }
}
