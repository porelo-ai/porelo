package org.fuin.porelo.app.base;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.fuin.porelo.wire.adapter.AdapterDirectory;

/**
 * The filter installed on this machine: the one adapter whose describe offers the service {@code
 * filter}, found as any adapter is, the account's own shadowing a packaged one of the same name.
 *
 * <p>Porelo names no filter. With none installed nothing is sent; with two usable ones Porelo
 * refuses and lists both, since there is no per-project choice of filter.
 */
public class FilterDirectory {

    /** The service a filter describes. */
    public static final String SERVICE = "filter";

    private static final Duration WAIT = Duration.ofSeconds(10);

    private final AdapterDirectory adapters;

    /**
     * Constructor with the directories to look in, nearest first.
     *
     * @param locations The {@code adapters} directories, which need not exist.
     */
    public FilterDirectory(final List<Path> locations) {
        this.adapters = new AdapterDirectory(locations);
    }

    /**
     * Returns the adapters that describe a filter service, refused ones with their refusal.
     *
     * @return One per name, sorted.
     */
    public List<AdapterDirectory.Found> found() {
        return adapters.serving(SERVICE, FilterContracts.KNOWN, WAIT);
    }

    /**
     * Returns the usable filter's executable.
     *
     * @return The executable.
     * @throws Missing When none is installed, or more than one is, or the one is refused.
     */
    public Path executable() {
        // An adapter refused as a whole never said it offers a filter, so it is not counted: its
        // refusal belongs to the adapter list, not to the filter's absence.
        final List<AdapterDirectory.Found> found =
                found().stream().filter(each -> each.description() != null).toList();
        final List<AdapterDirectory.Found> usable =
                found.stream().filter(AdapterDirectory.Found::usable).toList();
        if (usable.size() == 1) {
            return usable.getFirst().executable();
        }
        if (usable.isEmpty()) {
            throw new Missing(
                    found.isEmpty()
                            ? "no message filter is installed"
                            : "no message filter is usable: "
                                    + String.join(
                                            "; ",
                                            found.stream()
                                                    .map(each -> String.valueOf(each.refusal()))
                                                    .toList()));
        }
        throw new Missing(
                "more than one message filter is installed: "
                        + String.join(
                                ", ", usable.stream().map(AdapterDirectory.Found::name).toList()));
    }

    /** Why there is no filter to use, in words for the person. */
    public static final class Missing extends IllegalStateException {

        private static final long serialVersionUID = 1L;

        /**
         * Constructor.
         *
         * @param message What is wrong.
         */
        public Missing(final String message) {
            super(message);
        }
    }
}
