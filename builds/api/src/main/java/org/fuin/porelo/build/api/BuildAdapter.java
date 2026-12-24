package org.fuin.porelo.build.api;

import java.util.List;
import org.fuin.porelo.wire.LimitFactors;

/**
 * A build adapter as its {@code main} makes it: the reader, and the services beyond Porelo's own
 * that come from the same reader.
 *
 * @param reader The reader, already following the time factors it was made with.
 * @param extra The services served beyond Porelo's own; empty for none.
 */
public record BuildAdapter(BuildReader reader, List<ExtraService> extra) {

    /** Copies the list. */
    public BuildAdapter {
        extra = List.copyOf(extra);
    }

    /**
     * Makes an adapter, once in a process.
     *
     * @param <T> The adapter's telemetry.
     */
    @FunctionalInterface
    public interface Maker<T> {

        /**
         * Makes the adapter.
         *
         * @param telemetry Its telemetry, open for {@code serve} and off for {@code describe}.
         * @param limits The factors its time limits follow.
         * @return The adapter.
         */
        BuildAdapter make(T telemetry, LimitFactors limits);
    }
}
