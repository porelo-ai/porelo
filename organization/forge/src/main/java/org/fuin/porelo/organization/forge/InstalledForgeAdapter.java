package org.fuin.porelo.organization.forge;

import java.nio.file.Path;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.InstalledAdminWriter;
import org.fuin.porelo.build.api.InstalledDirectoryReader;
import org.fuin.porelo.build.api.InstalledReviewReader;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDescription;

/** An adapter executable found on this machine, started on an owner-only socket for each call. */
public final class InstalledForgeAdapter implements ForgeAdapter {

    private final Path executable;

    private final String name;

    private final Path socketFolder;

    private final LimitFactors limits;

    private final Predicate<AdapterDescription> covering;

    /**
     * Constructor.
     *
     * @param executable The adapter.
     * @param name The adapter's name, which is the forge kind it serves.
     * @param socketFolder An owner-only folder its sockets are made in.
     * @param limits The factors its time limits follow.
     */
    public InstalledForgeAdapter(
            final Path executable,
            final String name,
            final Path socketFolder,
            final LimitFactors limits) {
        this(executable, name, socketFolder, limits, described -> true);
    }

    /**
     * Constructor.
     *
     * @param executable The adapter.
     * @param name The adapter's name, which is the forge kind it serves.
     * @param socketFolder An owner-only folder its sockets are made in.
     * @param limits The factors its time limits follow.
     * @param covering Whether the describe the adapter gives at its handshake still covers what it
     *     was chosen for; one that does not is refused before anything is asked of it.
     */
    public InstalledForgeAdapter(
            final Path executable,
            final String name,
            final Path socketFolder,
            final LimitFactors limits,
            final Predicate<AdapterDescription> covering) {
        this.executable = executable;
        this.name = name;
        this.socketFolder = socketFolder;
        this.limits = limits;
        this.covering = covering;
    }

    private void cover(final AdapterDescription described) {
        if (!covering.test(described)) {
            throw new BuildReaderException(
                    name + " no longer describes the address it was chosen for");
        }
    }

    @Override
    public <T> T directory(final Function<InstalledDirectoryReader, T> ask) {
        try (InstalledDirectoryReader reader =
                new InstalledDirectoryReader(executable, name, socket(), limits)) {
            cover(reader.description());
            return ask.apply(reader);
        }
    }

    @Override
    public <T> T review(final Function<InstalledReviewReader, T> ask) {
        try (InstalledReviewReader reader =
                new InstalledReviewReader(executable, name, socket(), limits)) {
            cover(reader.description());
            return ask.apply(reader);
        }
    }

    @Override
    public <T> T admin(final Function<InstalledAdminWriter, T> ask) {
        try (InstalledAdminWriter writer =
                new InstalledAdminWriter(executable, name, socket(), limits)) {
            cover(writer.description());
            return ask.apply(writer);
        }
    }

    private Path socket() {
        return socketFolder.resolve("forge-" + UUID.randomUUID() + ".sock");
    }
}
