package org.fuin.porelo.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.build.stub.StubReader;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.wire.adapter.AdapterDescription;

/** Installs forge adapters for a test's account that describe themselves and serve nothing. */
public final class InstalledForges {

    /** The form of an adapter that serves a forge at any host. */
    public static final List<String> ANY_HOST = List.of("https://<host>/");

    private InstalledForges() {}

    /**
     * Installs an adapter that describes itself as the stub does, with the given address forms and
     * without the directory and administration services when asked; every start but its describe
     * leaves a marker file, so a test sees whether it was ever lent a token.
     *
     * @param machine The account it is installed for.
     * @param dir Where its answers and its marker go.
     * @param name Its name.
     * @param forms Its git address forms.
     * @param directory Whether it serves the directory and the administration.
     * @return The marker.
     */
    public static Path install(
            final PoreloContext machine,
            final Path dir,
            final String name,
            final List<String> forms,
            final boolean directory)
            throws IOException {
        final Path answers = dir.resolve(name + "-answers.json");
        Files.writeString(answers, "{}");
        final AdapterDescription stub = new StubReader(answers).describe();
        final AdapterDescription described =
                new AdapterDescription(
                        name,
                        stub.services().stream()
                                .filter(
                                        each ->
                                                directory
                                                        || !List.of("directory", "admin")
                                                                .contains(each.name()))
                                .toList(),
                        forms);
        final Path folder =
                Files.createDirectories(machine.paths().adapterRoots().get(0).resolve(name));
        final Path marker = dir.resolve(name + ".started");
        final Path file = folder.resolve("adapter");
        Files.writeString(
                file,
                "#!/bin/sh\nif [ \"$1\" = describe ]; then cat <<'EOF'\n"
                        + Json.write(described.asMap())
                        + "\nEOF\nexit 0; fi\necho started > '"
                        + marker
                        + "'\nexit 1\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"));
        return marker;
    }

    /**
     * Installs {@code forge-a} and {@code forge-b}, each for a forge at any host.
     *
     * @param machine The account they are installed for.
     * @param dir Where their answers and markers go.
     */
    public static void two(final PoreloContext machine, final Path dir) throws IOException {
        install(machine, dir, "forge-a", ANY_HOST, true);
        install(machine, dir, "forge-b", ANY_HOST, true);
    }
}
