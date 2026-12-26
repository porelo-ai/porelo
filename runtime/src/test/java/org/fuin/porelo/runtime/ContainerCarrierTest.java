package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The program that carries connections into a build's containers, copied from the task's image. */
class ContainerCarrierTest {

    private static final String IMAGE = "a".repeat(64);

    @TempDir Path dir;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private Path folder(final String... files) throws IOException {
        final Path folder = Files.createDirectory(dir.resolve("carrier"));
        for (final String file : files) {
            Files.writeString(folder.resolve(file), "marker");
        }
        return folder;
    }

    @Test
    void theLoaderOfEitherCLibraryIsFound() throws IOException {
        final Path folder = folder("socat", "ld-musl-x86_64.so.1", "libc.so.6");

        assertThat(ContainerCarrier.read(folder).loader()).isEqualTo("ld-musl-x86_64.so.1");
        Files.move(folder.resolve("ld-musl-x86_64.so.1"), folder.resolve("ld-linux-x86-64.so.2"));
        assertThat(ContainerCarrier.read(folder).loader()).isEqualTo("ld-linux-x86-64.so.2");
    }

    @Test
    void aFolderWithoutTheProgramOrWithTwoLoadersIsRefused() throws IOException {
        // Harm: a build's connection is carried by a program nobody meant.
        final Path folder = folder("ld-linux-x86-64.so.2");

        assertThatThrownBy(() -> ContainerCarrier.read(folder))
                .isInstanceOf(ContainerException.class)
                .hasMessageContaining("does not hold socat");
        Files.writeString(folder.resolve("socat"), "marker");
        Files.writeString(folder.resolve("ld-other.so.1"), "marker");
        assertThatThrownBy(() -> ContainerCarrier.read(folder))
                .isInstanceOf(ContainerException.class)
                .hasMessageContaining("one loader");
    }

    @Test
    void aLinkInPlaceOfTheProgramIsRefused() throws IOException {
        final Path folder = folder("ld-linux-x86-64.so.2");
        Files.createSymbolicLink(folder.resolve("socat"), Path.of("/usr/bin/true"));

        assertThatThrownBy(() -> ContainerCarrier.read(folder))
                .isInstanceOf(ContainerException.class);
    }

    @Test
    void theCopyRunsWithoutNetworkAndRightsAndItsFolderIsOpenToEveryUserInside()
            throws IOException {
        // Harm: PostgreSQL's own user cannot enter the folder, and no connection reaches it.
        final Path folder = dir.resolve("copied");
        runner.failing("run --rm", 1, "Error: ldd: not found");

        assertThatThrownBy(
                        () ->
                                new Podman(runner)
                                        .buildContainers()
                                        .orElseThrow()
                                        .carrier(IMAGE, folder))
                .isInstanceOf(ContainerException.class)
                .hasMessageContaining("ldd: not found");

        assertThat(runner.lines())
                .singleElement()
                .asString()
                .contains(
                        "--network=none",
                        "--cap-drop=ALL",
                        "--security-opt=no-new-privileges",
                        "--volume=" + folder + ":/porelo-carrier:z " + IMAGE);
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(folder)))
                .isEqualTo("rwxr-xr-x");
    }
}
