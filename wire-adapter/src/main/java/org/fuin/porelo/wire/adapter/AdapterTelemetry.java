package org.fuin.porelo.wire.adapter;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.fuin.porelo.contracts.http.ContractRoutes;

/**
 * How an adapter's {@code main} records what it does: what opens the telemetry, stands around the
 * calls it serves and ends it. This module knows no telemetry library; an adapter names its own.
 *
 * @param <T> The adapter's telemetry.
 * @param off One that records nothing, for {@code describe}, which asks no collector.
 * @param opens Opens the real one, asked once and for {@code serve} alone.
 * @param served Gives a contract's routes with a span around each call.
 * @param ends Ends it within a bounded time, asked once, after the server is closed.
 */
public record AdapterTelemetry<T>(
        T off,
        Supplier<? extends T> opens,
        BiFunction<? super T, ContractRoutes, ContractRoutes> served,
        Consumer<? super T> ends) {

    /** Requires every part. */
    public AdapterTelemetry {
        Objects.requireNonNull(off, "off");
        Objects.requireNonNull(opens, "opens");
        Objects.requireNonNull(served, "served");
        Objects.requireNonNull(ends, "ends");
    }

    /**
     * Returns the telemetry of an adapter that records nothing.
     *
     * @return One whose every part does nothing.
     */
    public static AdapterTelemetry<Object> none() {
        final Object nothing = new Object();
        return new AdapterTelemetry<>(
                nothing, () -> nothing, (opened, routes) -> routes, opened -> {});
    }

    /**
     * Serves until the server is closed or the process is told to stop; then closes the server and
     * ends the telemetry, in this order, so the last calls' spans go out.
     *
     * @param opened What {@link #opens} gave.
     * @param close Closes the server; it may be asked twice.
     * @param serve Serves until the server is closed.
     */
    public void serving(final T opened, final Runnable close, final Runnable serve) {
        final AtomicBoolean ended = new AtomicBoolean();
        final Runnable end =
                () -> {
                    try {
                        close.run();
                    } finally {
                        if (ended.compareAndSet(false, true)) {
                            try {
                                ends.accept(opened);
                            } finally {
                                StarterWatch.endStarted();
                            }
                        }
                    }
                };
        // A process told to stop runs no finally of its main thread.
        final Thread atStop = new Thread(end, "porelo-adapter-end");
        Runtime.getRuntime().addShutdownHook(atStop);
        try {
            serve.run();
        } finally {
            try {
                Runtime.getRuntime().removeShutdownHook(atStop);
                end.run();
            } catch (IllegalStateException ex) {
                // The process is stopping, so the hook ends both.
            }
        }
    }
}
