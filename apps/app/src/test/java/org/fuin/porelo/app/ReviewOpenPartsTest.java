package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.gate.ReviewOpen;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.gate.review.CommentReading;
import org.fuin.porelo.gate.review.ForgeInstance;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A machine's own parts of the answer read a pull request through its forge's adapter. */
class ReviewOpenPartsTest {

    @TempDir Path dir;

    private PoreloContext context() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(
                new FakeCommandRunner(), new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0);
    }

    private static void installed(final PoreloContext context, final String name)
            throws IOException {
        final Path adapter =
                org.fuin.porelo.testing.Adapters.file(
                        context.paths().xdg().data().resolve("adapters"), name);
        final var described =
                org.fuin.porelo.wire.adapter.AdapterDescription.of(
                        name,
                        java.util.List.of(),
                        org.fuin.porelo.wire.adapter.AdapterDescription.Service.of(
                                org.fuin.porelo.build.api.ForgeContracts.REVIEW,
                                java.util.List.of("token"),
                                "read"));
        Files.writeString(
                adapter,
                "#!/bin/sh\ncat <<'DESCRIPTION'\n"
                        + org.fuin.porelo.contracts.base.Json.write(described.asMap())
                        + "\nDESCRIPTION\n");
        Files.setPosixFilePermissions(adapter, PosixFilePermissions.fromString("rwx------"));
    }

    @Test
    void aKnownForgeWhoseAdapterIsInstalledIsReadThroughIt() throws IOException {
        final PoreloContext context = context();
        installed(context, "forge");

        assertThat(
                        ReviewOpen.Parts.of(context)
                                .adapters()
                                .of(
                                        new ForgeInstance(
                                                "forge.example",
                                                "forge",
                                                CommentReading.EXTENDED,
                                                new org.fuin.porelo.core.project.ServiceInstance(
                                                        "forge",
                                                        "https://" + "forge.example" + "/",
                                                        null))))
                .as("the machine's reader of a pull request there")
                .isPresent();
    }

    @Test
    void aForgeWhoseAdapterIsNotInstalledHasNoReader() {
        // A name no package installs, so the machine's own adapters cannot answer for it.
        final PoreloContext context = context();

        assertThat(
                        ReviewOpen.Parts.of(context)
                                .adapters()
                                .of(
                                        new ForgeInstance(
                                                "forge.stub.invalid",
                                                "stand-in-forge-nobody-packages",
                                                CommentReading.EXTENDED,
                                                new org.fuin.porelo.core.project.ServiceInstance(
                                                        "stand-in-forge-nobody-packages",
                                                        "https://" + "forge.stub.invalid" + "/",
                                                        null))))
                .as("no adapter to read it with")
                .isEmpty();
    }
}
