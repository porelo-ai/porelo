package org.fuin.porelo.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

/**
 * A stand-in adapter that only describes itself: it names the git addresses of its instances and,
 * if given, the page below them where a person adds an SSH key, the way an installed forge adapter
 * does.
 */
public final class ForgeKeyPageFixture {

    /**
     * Installs the stand-in among an account's adapters.
     *
     * @param adaptersRoot The {@code adapters} directory.
     * @param name The adapter's name.
     * @param address The address its instances answer at, ending in a slash.
     * @param page The key page below it, or {@code null} for none.
     * @return The adapter's file.
     */
    public static Path install(
            final Path adaptersRoot, final String name, final String address, final String page)
            throws IOException {
        final org.fuin.porelo.wire.adapter.AdapterDescription base =
                org.fuin.porelo.wire.adapter.AdapterDescription.of(
                        name,
                        List.of(address),
                        org.fuin.porelo.wire.adapter.AdapterDescription.Service.of(
                                org.fuin.porelo.build.api.ForgeContracts.REVIEW,
                                List.of("token"),
                                "read"));
        final String describe =
                org.fuin.porelo.contracts.base.Json.write(
                        (page == null
                                        ? base
                                        : base.withFacts(
                                                new org.fuin.porelo.wire.adapter.ForgeFacts(
                                                        List.of(), List.of(), null, page,
                                                        List.of())))
                                .asMap());
        final Path file =
                org.fuin.porelo.testing.Adapters.install(
                        adaptersRoot, name, "#!/bin/sh\ncat <<'EOF'\n" + describe + "\nEOF\n");
        return file;
    }

    /**
     * Installs a stand-in whose describe is no JSON, so that it is refused.
     *
     * @param adaptersRoot The {@code adapters} directory.
     * @param name The adapter's name.
     * @return The adapter's file.
     */
    public static Path installBroken(final Path adaptersRoot, final String name)
            throws IOException {
        final Path file = org.fuin.porelo.testing.Adapters.file(adaptersRoot, name);
        Files.writeString(file, "#!/bin/sh\necho not-json\nexit 0\n");
        return Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
    }

    private ForgeKeyPageFixture() {}
}
