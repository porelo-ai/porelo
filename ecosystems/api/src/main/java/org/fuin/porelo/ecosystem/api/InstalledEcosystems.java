package org.fuin.porelo.ecosystem.api;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.wire.adapter.AdapterDirectory;
import org.jspecify.annotations.Nullable;

/** Finds installed build-tool plugins without naming any implementation. */
public final class InstalledEcosystems {

    private InstalledEcosystems() {
        throw new UnsupportedOperationException("Utility class");
    }

    /** An executable and its checked describe, or the refusal that prevents its use. */
    public record Description(
            String name,
            Path executable,
            @Nullable String refusal,
            org.fuin.porelo.wire.adapter.@Nullable AdapterDescription description) {
        /** Describes a program whose service metadata has not been read. */
        public Description(String name, Path executable, @Nullable String refusal) {
            this(name, executable, refusal, null);
        }
    }

    /**
     * Lists the adapters that describe a build-tool service, sorted by name, asking each to
     * describe itself. A name in an earlier directory wins even when that adapter is refused.
     *
     * @param directories The adapter directories, the account's own first, then the packaged one.
     * @return One description per name, with each failed plugin named in its refusal.
     * @throws EcosystemException When a directory cannot be listed.
     */
    public static List<Description> all(final List<Path> directories) {
        return all(directories, org.fuin.porelo.wire.LimitFactors.DEFAULT);
    }

    /**
     * Lists plugins as {@link #all(List)} does, each given the time to describe itself the factors
     * make of its default.
     *
     * @param directories The adapter directories, the account's own first, then the packaged one.
     * @param limits The factors.
     * @return One description per name, with each failed plugin named in its refusal.
     * @throws EcosystemException When a directory cannot be listed.
     */
    public static List<Description> all(
            final List<Path> directories, final org.fuin.porelo.wire.LimitFactors limits) {
        final java.time.Duration ready = InstalledEcosystem.readyLimit(limits);
        final List<Description> descriptions = new ArrayList<>();
        final List<AdapterDirectory.Found> listed;
        try {
            listed =
                    new AdapterDirectory(directories)
                            .serving("build-tool", EcosystemContracts.KNOWN, ready);
        } catch (java.io.UncheckedIOException ex) {
            throw new EcosystemException(String.valueOf(ex.getMessage()), ex);
        }
        for (final AdapterDirectory.Found found : listed) {
            final String refusal = found.refusal();
            descriptions.add(
                    new Description(
                            found.name(),
                            found.executable(),
                            refusal == null
                                    ? null
                                    : Wire.plain(refusal, InstalledEcosystem.MESSAGE),
                            refusal == null ? found.description() : null));
        }
        return List.copyOf(descriptions);
    }
}
