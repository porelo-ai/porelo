package org.fuin.porelo.app.base;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.build.api.InstalledBuildReader;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterDirectory;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.jspecify.annotations.Nullable;

/**
 * The forge adapters installed on this machine, found where a task's builds find their reader: the
 * account's own first, then the packaged ones.
 */
public final class ForgeAdapters {

    private final List<Path> directories;

    /**
     * Looks in the given directories.
     *
     * @param directories Where adapters are installed, in the order they are looked for.
     */
    public ForgeAdapters(final List<Path> directories) {
        this.directories = List.copyOf(directories);
    }

    /**
     * Returns the adapters of this account and of the packages.
     *
     * @param context The machine.
     * @return Them.
     */
    public static ForgeAdapters of(final PoreloContext context) {
        return new ForgeAdapters(context.paths().adapters().roots());
    }

    /**
     * Returns where adapters are looked for.
     *
     * @return The directories, in the order they are looked in.
     */
    public List<Path> directories() {
        return directories;
    }

    /**
     * Returns whether an adapter of that name is installed.
     *
     * @param name The adapter's name, which is the forge kind it serves.
     * @return Whether one is found.
     */
    public boolean installed(final String name) {
        try {
            return new AdapterDirectory(directories).executable(name).isPresent();
        } catch (java.io.UncheckedIOException ex) {
            throw new BuildReaderException(String.valueOf(ex.getMessage()), ex);
        }
    }

    /**
     * Returns every adapter installed, each name once.
     *
     * @return The names, sorted.
     */
    public List<String> names() {
        final TreeSet<String> names = new TreeSet<>();
        for (final AdapterDirectory.Found found : forgeServing(every(DESCRIBE_WAIT))) {
            names.add(found.name());
        }
        return List.copyOf(names);
    }

    private static final Duration DESCRIBE_WAIT = Duration.ofSeconds(10);

    /** The forge services whose adapters {@link #names()} and {@link #describe} look among. */
    private static final List<ServiceContract> FORGE_SERVICES =
            List.of(ForgeContracts.REVIEW, ForgeContracts.BUILD);

    /**
     * Returns the catalog these directories make.
     *
     * @return Where the installed adapters are found.
     */
    public AdapterDirectory catalog() {
        return new AdapterDirectory(directories);
    }

    /** Every installed adapter, refused ones among them. */
    private List<AdapterDirectory.Found> every(final Duration wait) {
        try {
            return new AdapterDirectory(directories).all(wait);
        } catch (java.io.UncheckedIOException ex) {
            throw new BuildReaderException(String.valueOf(ex.getMessage()), ex);
        }
    }

    /**
     * The adapters among those given that serve a review or a build service, refused ones among
     * them, each with the refusal of any of those services it names wrongly.
     */
    private static List<AdapterDirectory.Found> forgeServing(
            final List<AdapterDirectory.Found> every) {
        final Map<String, AdapterDirectory.Found> byName = new java.util.TreeMap<>();
        for (final ServiceContract contract : FORGE_SERVICES) {
            for (final AdapterDirectory.Found each :
                    AdapterDirectory.serving(every, contract.name(), List.of(contract))) {
                // A refusal of any of its services is the adapter's refusal.
                final AdapterDirectory.Found had = byName.get(each.name());
                if (had == null || (had.usable() && !each.usable())) {
                    byName.put(each.name(), each);
                }
            }
        }
        return List.copyOf(byName.values());
    }

    /**
     * Returns every adapter with what it describes: Porelo's built-in {@code git} and {@code
     * packages} first, then each installed one by name, whichever services it serves, a refused one
     * with its refusal. One that names a review or a build service wrongly is refused for it. A
     * caller that needs only the forge adapters keeps those {@link Described#servesForge()} picks.
     *
     * @param wait How long one adapter may take to describe itself.
     * @return Them.
     */
    public List<Described> described(final Duration wait) {
        final List<Described> all = new ArrayList<>();
        all.add(new Described(ForgeContracts.BUILT_IN_GIT, true, ForgeContracts.GIT, null));
        all.add(
                new Described(
                        ForgeContracts.BUILT_IN_PACKAGES, true, ForgeContracts.PACKAGES, null));
        final List<AdapterDirectory.Found> every = every(wait);
        final Map<String, AdapterDirectory.Found> forge = new java.util.TreeMap<>();
        for (final AdapterDirectory.Found each : forgeServing(every)) {
            forge.put(each.name(), each);
        }
        for (final AdapterDirectory.Found each : every) {
            final AdapterDirectory.Found found = forge.getOrDefault(each.name(), each);
            all.add(new Described(found.name(), false, found.description(), found.refusal()));
        }
        return all;
    }

    /**
     * Asks one installed adapter for its describe, as the finder reads it.
     *
     * @param name The adapter's name.
     * @param wait How long it may take.
     * @return The checked describe.
     * @throws BuildReaderException When the adapter is not found or is refused.
     */
    public AdapterDescription describe(final String name, final Duration wait) {
        // Called for its refusal alone: it names an adapter that is not installed or is refused.
        InstalledBuildReader.find(name, directories);
        for (final AdapterDirectory.Found found : forgeServing(every(wait))) {
            if (found.name().equals(name)) {
                final AdapterDescription description = found.description();
                if (description == null || found.refusal() != null) {
                    throw new BuildReaderException(String.valueOf(found.refusal()));
                }
                return description;
            }
        }
        throw new BuildReaderException("The adapter " + name + " serves no review or build");
    }

    /**
     * One adapter as the listing shows it.
     *
     * @param name Its name.
     * @param builtIn Whether it is Porelo's own, with no executable.
     * @param description What it describes; {@code null} when it was refused.
     * @param refused Why it was refused; {@code null} when it was not.
     */
    public record Described(
            String name,
            boolean builtIn,
            @Nullable AdapterDescription description,
            @Nullable String refused) {

        /**
         * Tells whether it is one of the forge adapters: Porelo's own, one refused as a whole,
         * which may serve anything, or one whose describe names a review or a build service.
         *
         * @return Whether it is.
         */
        public boolean servesForge() {
            if (builtIn || description == null) {
                return true;
            }
            for (final ServiceContract contract : FORGE_SERVICES) {
                if (description.service(contract.name()).isPresent()) {
                    return true;
                }
            }
            return false;
        }
    }
}
