package org.fuin.porelo.app;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import org.fuin.porelo.ecosystem.api.Detection;
import org.fuin.porelo.ecosystem.api.Ecosystem;
import org.fuin.porelo.ecosystem.api.EcosystemContracts;
import org.fuin.porelo.ecosystem.api.EcosystemMain;
import org.fuin.porelo.ecosystem.api.EcosystemRefused;
import org.fuin.porelo.ecosystem.api.File;
import org.fuin.porelo.ecosystem.api.Repository;
import org.fuin.porelo.testing.Adapters;
import org.fuin.porelo.wire.adapter.AdapterDescription;

/**
 * An adapter that describes itself as any does and then, asked about a directory, crashes with an
 * error that quotes a password; or, started as a sound one, recognizes nothing.
 */
public final class FailingEcosystem implements Ecosystem {

    /** What stands for a password in the settings file its error quotes. */
    public static final String SECRET = "not-a-real-one";

    /** Why it failed, as a person reads it. */
    public static final String REASON =
            "it ended with exit code 1 (java.lang.NullPointerException)";

    private final String name;

    private final boolean crashes;

    private FailingEcosystem(final String name, final boolean crashes) {
        this.name = name;
        this.crashes = crashes;
    }

    /**
     * Runs it as an adapter's executable.
     *
     * @param given Its name, whether it crashes, then what Porelo passes.
     */
    public static void main(final String[] given) {
        EcosystemMain.run(
                new FailingEcosystem(given[0], Boolean.parseBoolean(given[1])),
                Arrays.copyOfRange(given, 2, given.length));
    }

    /**
     * Installs it.
     *
     * @param root An {@code adapters} directory.
     * @param name The adapter's name.
     * @param crashes Whether it crashes when asked, or recognizes nothing.
     */
    public static void install(final Path root, final String name, final boolean crashes) {
        Adapters.install(
                root,
                name,
                "#!/bin/sh\nexec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -cp '"
                        + System.getProperty("java.class.path")
                        + "' "
                        + FailingEcosystem.class.getName()
                        + " "
                        + name
                        + " "
                        + crashes
                        + " \"$@\"\n");
    }

    @Override
    public AdapterDescription describe() {
        return AdapterDescription.of(
                name,
                List.of(),
                AdapterDescription.Service.of(
                        EcosystemContracts.BUILD_TOOL,
                        List.of("basic", "header"),
                        "detect",
                        "configure"));
    }

    @Override
    public Detection detect(final Path directory, final Path home) {
        if (crashes) {
            new NullPointerException("<password>" + SECRET + "</password>").printStackTrace();
            Runtime.getRuntime().halt(1);
        }
        throw new EcosystemRefused(EcosystemRefused.Reason.NOT_RECOGNIZED, "");
    }

    @Override
    public List<File> configure(final List<Repository> repositories) {
        return List.of();
    }
}
