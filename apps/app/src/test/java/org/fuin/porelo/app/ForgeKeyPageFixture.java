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
        return install(
                adaptersRoot,
                name,
                List.of(address),
                new org.fuin.porelo.wire.adapter.ForgeFacts(
                        List.of(), List.of(), null, page, List.of(), null, null, null, null, null));
    }

    /**
     * Installs the stand-in with what it declares of its forge.
     *
     * @param adaptersRoot The {@code adapters} directory.
     * @param name The adapter's name.
     * @param addresses The address forms its instances answer at, each ending in a slash.
     * @param facts What it declares.
     * @return The adapter's file.
     */
    public static Path install(
            final Path adaptersRoot,
            final String name,
            final List<String> addresses,
            final org.fuin.porelo.wire.adapter.ForgeFacts facts)
            throws IOException {
        final org.fuin.porelo.wire.adapter.AdapterDescription base =
                org.fuin.porelo.wire.adapter.AdapterDescription.of(
                        name,
                        addresses,
                        org.fuin.porelo.wire.adapter.AdapterDescription.Service.of(
                                org.fuin.porelo.build.api.ForgeContracts.REVIEW,
                                List.of("token"),
                                "read"));
        final String describe =
                org.fuin.porelo.contracts.base.Json.write(base.withFacts(facts).asMap());
        return org.fuin.porelo.testing.Adapters.install(
                adaptersRoot, name, "#!/bin/sh\ncat <<'EOF'\n" + describe + "\nEOF\n");
    }

    /** The user name for a token the stand-in of {@link #installTokenUser} declares. */
    public static final String TOKEN_USER = "example-token-user";

    /**
     * Installs a stand-in at any host, over https and on the loopback over http, that declares the
     * user name git sends with a token, which is no real forge's.
     *
     * @param context The machine.
     * @return The adapter's file.
     */
    public static Path installTokenUser(final org.fuin.porelo.app.base.PoreloContext context)
            throws IOException {
        return install(
                context.paths().adapterRoots().getFirst(),
                "example-forge",
                List.of("https://<host>/", "http://127.0.0.1:<port>/", "http://localhost:<port>/"),
                new org.fuin.porelo.wire.adapter.ForgeFacts(
                        List.of(),
                        List.of(),
                        null,
                        null,
                        List.of(),
                        null,
                        null,
                        null,
                        TOKEN_USER,
                        null));
    }

    /**
     * Installs a stand-in for the forge of a host, at the loopback alone, that declares the user
     * name git sends with a token.
     *
     * @param context The machine.
     * @param name The adapter's name, as the host's forge settings hold it.
     * @param user The user name, or {@code null} for an adapter that declares none.
     * @return The adapter's file.
     */
    public static Path installHostForge(
            final org.fuin.porelo.app.base.PoreloContext context,
            final String name,
            final String user)
            throws IOException {
        return install(
                context.paths().adapterRoots().getFirst(),
                name,
                List.of("http://127.0.0.1:<port>/"),
                new org.fuin.porelo.wire.adapter.ForgeFacts(
                        List.of(), List.of(), null, null, List.of(), null, null, null, user, null));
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
