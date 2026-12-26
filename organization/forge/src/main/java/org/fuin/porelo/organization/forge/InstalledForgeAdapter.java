package org.fuin.porelo.organization.forge;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Function;
import java.util.function.Predicate;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.InstalledAdminWriter;
import org.fuin.porelo.build.api.InstalledDirectoryReader;
import org.fuin.porelo.build.api.InstalledReviewReader;
import org.fuin.porelo.build.api.Lending;
import org.fuin.porelo.contracts.http.ClientCall;
import org.fuin.porelo.contracts.http.ClientTracer;
import org.fuin.porelo.contracts.http.TraceContext;
import org.fuin.porelo.wire.HostSystem;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.OwnerOnlyFolder;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterDirectory;
import org.jspecify.annotations.Nullable;

/** An installed adapter found in the catalog, started on an owner-only socket for each call. */
public final class InstalledForgeAdapter implements ForgeAdapter {

    private static final ClientTracer UNTRACED =
            operation ->
                    new ClientCall() {
                        @Override
                        public @Nullable TraceContext trace() {
                            return null;
                        }

                        @Override
                        public void ended(final @Nullable String error) {
                            // Nothing is recorded.
                        }
                    };

    private final AdapterDirectory catalog;

    private final String name;

    private final Path socketFolder;

    private final LimitFactors limits;

    private final Lending lending;

    private final ClientTracer tracer;

    private final Predicate<AdapterDescription> covering;

    /**
     * Constructor.
     *
     * @param catalog Where the installed adapters are found.
     * @param name The adapter's name, which is the forge kind it serves.
     * @param socketFolder An owner-only folder its sockets are made in.
     * @param limits The factors its time limits follow.
     * @param lending What holds each call while its token is lent.
     */
    public InstalledForgeAdapter(
            final AdapterDirectory catalog,
            final String name,
            final Path socketFolder,
            final LimitFactors limits,
            final Lending lending) {
        this(catalog, name, socketFolder, limits, described -> true, lending);
    }

    /**
     * Constructor.
     *
     * @param catalog Where the installed adapters are found.
     * @param name The adapter's name, which is the forge kind it serves.
     * @param socketFolder An owner-only folder its sockets are made in.
     * @param limits The factors its time limits follow.
     * @param covering Whether the describe the adapter gives at its handshake still covers what it
     *     was chosen for; one that does not is refused before anything is asked of it.
     * @param lending What holds each call while its token is lent.
     */
    public InstalledForgeAdapter(
            final AdapterDirectory catalog,
            final String name,
            final Path socketFolder,
            final LimitFactors limits,
            final Predicate<AdapterDescription> covering,
            final Lending lending) {
        this(catalog, name, socketFolder, limits, covering, lending, UNTRACED);
    }

    /**
     * Constructor of one whose every call is traced.
     *
     * @param catalog Where the installed adapters are found.
     * @param name The adapter's name, which is the forge kind it serves.
     * @param socketFolder An owner-only folder its sockets are made in.
     * @param limits The factors its time limits follow.
     * @param covering Whether the describe the adapter gives at its handshake still covers what it
     *     was chosen for.
     * @param lending What holds each call while its token is lent.
     * @param tracer Asked at each call, and gives the trace the adapter's spans continue.
     */
    public InstalledForgeAdapter(
            final AdapterDirectory catalog,
            final String name,
            final Path socketFolder,
            final LimitFactors limits,
            final Predicate<AdapterDescription> covering,
            final Lending lending,
            final ClientTracer tracer) {
        this.catalog = catalog;
        this.name = name;
        this.socketFolder = socketFolder;
        this.limits = limits;
        this.covering = covering;
        this.lending = java.util.Objects.requireNonNull(lending);
        this.tracer = java.util.Objects.requireNonNull(tracer);
    }

    private void cover(final AdapterDescription described) {
        if (!covering.test(described)) {
            throw new BuildReaderException(
                    name + " no longer describes the address it was chosen for");
        }
    }

    @Override
    public <T> T directory(final Function<InstalledDirectoryReader, T> ask) {
        try (Place place = place();
                InstalledDirectoryReader reader =
                        new InstalledDirectoryReader(
                                name, catalog, place.socket(), limits, tracer, lending)) {
            cover(reader.description());
            return ask.apply(reader);
        }
    }

    @Override
    public <T> T review(final Function<InstalledReviewReader, T> ask) {
        try (Place place = place();
                InstalledReviewReader reader =
                        new InstalledReviewReader(
                                name, catalog, place.socket(), limits, tracer, lending)) {
            cover(reader.description());
            return ask.apply(reader);
        }
    }

    @Override
    public <T> T admin(final Function<InstalledAdminWriter, T> ask) {
        try (Place place = place();
                InstalledAdminWriter writer =
                        new InstalledAdminWriter(
                                name, catalog, place.socket(), limits, tracer, lending)) {
            cover(writer.description());
            return ask.apply(writer);
        }
    }

    /**
     * Where one call's socket is made: on Linux in the callers' own folder, elsewhere in a new one
     * that is closed when it is made.
     */
    private record Place(Path socket, @Nullable Path folder) implements AutoCloseable {

        /** Removes the folder; its socket went with the adapter. */
        @Override
        public void close() {
            if (folder != null) {
                try {
                    Files.deleteIfExists(folder);
                } catch (IOException ex) {
                    // What stays is one empty folder, closed to this account: the answer stands.
                }
            }
        }
    }

    private Place place() {
        if (HostSystem.current() == HostSystem.LINUX) {
            return new Place(
                    socketFolder.resolve("forge-" + OwnerOnlyFolder.random() + ".sock"), null);
        }
        try {
            final Path folder = OwnerOnlyFolder.create(socketFolder, "f-");
            return new Place(folder.resolve("a.sock"), folder);
        } catch (IOException ex) {
            throw new BuildReaderException(
                    "No folder for the adapter's socket could be made: " + ex.getMessage(), ex);
        }
    }
}
