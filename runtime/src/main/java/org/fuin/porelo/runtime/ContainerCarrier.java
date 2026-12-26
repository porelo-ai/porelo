package org.fuin.porelo.runtime;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.stream.Stream;
import org.fuin.porelo.core.process.CommandResult;

/**
 * Copies the program that carries bytes into a build's container out of the task's own image, with
 * its loader and libraries: the container's image may have neither the program nor its C library.
 *
 * @param folder The folder on this host that holds them, mounted read-only into each container.
 * @param loader The file name of the loader, which starts the program.
 */
public record ContainerCarrier(Path folder, String loader) {

    /** The program's file name in the folder. */
    public static final String PROGRAM = "socat";

    /** What a loader is called, by glibc and by musl. */
    private static final String LOADER = "ld-[A-Za-z0-9_.-]{1,60}";

    private static final String OUT = "/porelo-carrier";

    /** Run in the image without its environment; each path is one the loader itself names. */
    private static final String COPY =
            "set -eu; for each in "
                    + Containerfile.SOCAT
                    + " $(ldd "
                    + Containerfile.SOCAT
                    + " | grep -o '/[^ ]*' | sort -u); do cp -L \"$each\" "
                    + OUT
                    + "/; done; chmod 0755 "
                    + OUT
                    + "/*";

    /**
     * Copies it.
     *
     * @param settings The runtime's settings.
     * @param image The id of the task's image.
     * @param folder Where to, a folder that is not there yet.
     * @return It.
     * @throws ContainerException When the image does not give it.
     */
    static ContainerCarrier of(
            final PodmanSettings settings, final String image, final Path folder) {
        try {
            Files.createDirectory(folder);
            // Entered by whatever user a container's program runs as; what keeps this host's other
            // accounts out is the owner-only folder it lies in.
            Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwxr-xr-x"));
        } catch (final IOException ex) {
            throw new ContainerException("Cannot make " + folder, ex);
        }
        final CommandResult result =
                settings.runner()
                        .run(
                                settings.podman(
                                        "run",
                                        "--rm",
                                        "--entrypoint=",
                                        "--http-proxy=false",
                                        "--network=none",
                                        "--user=root",
                                        "--cap-drop=ALL",
                                        "--security-opt=no-new-privileges",
                                        "--volume=" + folder + ":" + OUT + ":z",
                                        image,
                                        "/usr/bin/env",
                                        "-i",
                                        "PATH=/usr/bin:/bin",
                                        "/bin/sh",
                                        "-c",
                                        COPY));
        if (!result.successful()) {
            throw new ContainerException(
                    "the task's image does not give the program that carries connections into a"
                            + " build's containers: "
                            + PodmanImages.said(result.standardError()));
        }
        return read(folder);
    }

    /**
     * Reads one copied before.
     *
     * @param folder The folder.
     * @return It.
     * @throws ContainerException When the folder does not hold the program and one loader.
     */
    public static ContainerCarrier read(final Path folder) {
        final List<String> loaders;
        try (Stream<Path> files = Files.list(folder)) {
            loaders =
                    files.filter(ContainerCarrier::plain)
                            .map(file -> file.getFileName().toString())
                            .filter(name -> name.matches(LOADER))
                            .toList();
        } catch (final IOException ex) {
            throw new ContainerException("Cannot read " + folder, ex);
        }
        if (loaders.size() != 1 || !plain(folder.resolve(PROGRAM))) {
            throw new ContainerException(
                    folder + " does not hold " + PROGRAM + " and the one loader that starts it");
        }
        return new ContainerCarrier(folder, loaders.getFirst());
    }

    private static boolean plain(final Path file) {
        return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS);
    }
}
