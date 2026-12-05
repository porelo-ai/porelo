package org.fuin.porelo.organization.access;

import java.util.ArrayList;
import java.util.List;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import org.jspecify.annotations.Nullable;

/** The organization adapters on the class path, read once, of which there must be exactly one. */
final class FoundKeeping {

    private static final FoundKeeping ONCE = loaded();

    private final @Nullable OrganizationKeeping keeping;

    private final String refusal;

    private FoundKeeping(final @Nullable OrganizationKeeping keeping, final String refusal) {
        this.keeping = keeping;
        this.refusal = refusal;
    }

    /**
     * Holds the one adapter among those given, or the refusal that names them.
     *
     * @param providers The adapters found.
     * @return It.
     */
    static FoundKeeping of(final List<OrganizationKeeping> providers) {
        try {
            return new FoundKeeping(exactlyOne(providers), "");
        } catch (IllegalStateException ex) {
            return new FoundKeeping(null, String.valueOf(ex.getMessage()));
        }
    }

    private static FoundKeeping loaded() {
        final List<OrganizationKeeping> providers = new ArrayList<>();
        try {
            ServiceLoader.load(OrganizationKeeping.class).forEach(providers::add);
        } catch (ServiceConfigurationError ex) {
            return new FoundKeeping(
                    null,
                    "this program's organization adapter cannot be loaded: " + ex.getMessage());
        }
        return of(providers);
    }

    /** Returns the one adapter this program was composed with. */
    static OrganizationKeeping only() {
        return ONCE.keeping();
    }

    /** Returns the one adapter, or refuses again with what was found. */
    OrganizationKeeping keeping() {
        if (keeping == null) {
            throw new IllegalStateException(refusal);
        }
        return keeping;
    }

    /**
     * Returns the one adapter among those given.
     *
     * @param providers The adapters found.
     * @return The one.
     * @throws IllegalStateException When there is none, or more than one, naming those found.
     */
    static OrganizationKeeping exactlyOne(final List<OrganizationKeeping> providers) {
        if (providers.size() == 1) {
            return providers.getFirst();
        }
        final List<String> names = new ArrayList<>();
        for (final OrganizationKeeping provider : providers) {
            names.add(provider.getClass().getName());
        }
        throw new IllegalStateException(
                providers.isEmpty()
                        ? "this program was built with no organization adapter; exactly one is"
                                + " needed"
                        : "this program was built with "
                                + providers.size()
                                + " organization adapters ("
                                + String.join(", ", names)
                                + "); exactly one is needed");
    }
}
