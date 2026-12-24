package org.fuin.porelo.core.process;

import java.net.http.HttpHeaders;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.forge.http.Before;
import org.fuin.porelo.forge.http.HttpObserver;
import org.fuin.porelo.forge.http.Observed;
import org.fuin.porelo.forge.http.Route;
import org.fuin.porelo.telemetry.Span;
import org.fuin.porelo.telemetry.SpanStart;
import org.fuin.porelo.telemetry.Telemetry;
import org.jspecify.annotations.Nullable;

/**
 * The task a process serves for as long as it runs, as its spans know it: by the trace the task was
 * started or resumed in, which each piece of its work links and never continues.
 *
 * <p>Porelo hands the trace in the process's environment. Nothing the task sends decides it.
 */
public final class ServedTask {

    /** The name the task's credential gateway records itself under. */
    public static final String GATEWAY = "porelo-vault";

    /** The name the broker of the task's package repositories records itself under. */
    public static final String REPOSITORIES = "porelo-repositories";

    /** The name the task's git gate records itself under. */
    public static final String GATE = "porelo-gate";

    /** The name the watcher of the task's network questions records itself under. */
    public static final String CLEARANCE = "porelo-clearance";

    /** The name the task's resolver and proxy record themselves under. */
    public static final String EGRESS = "porelo-egress";

    /** The name each follower of the task's builds records itself under. */
    public static final String BUILDS = "porelo-builds";

    /** The span of a request the task made, over the call to the host it is passed on to. */
    static final String REQUEST = "task request";

    private static final AtomicReference<@Nullable String> TRACE = new AtomicReference<>();

    private ServedTask() {}

    /**
     * Returns the trace a call made for the task links, for {@link SpanStart#link}.
     *
     * @return The text of a {@code traceparent}, or {@code null} when the process was handed none.
     */
    public static @Nullable String trace() {
        return TRACE.get();
    }

    /**
     * Puts the task's trace in place, as the entry point of a serving command does and a test does
     * around itself.
     *
     * @param trace The text of a {@code traceparent}, or {@code null} for none.
     * @return The one it replaced, to be put back.
     */
    public static @Nullable String install(final @Nullable String trace) {
        return TRACE.getAndSet(trace);
    }

    /**
     * Returns what is told of the calls passed on for the task. A call under a span stands under
     * it; any other gets one of its own, in a new trace that links the task's.
     *
     * @return The observer, {@link HttpObserver#NONE} while nothing is recorded.
     */
    public static HttpObserver observer() {
        final Telemetry telemetry = RunningTelemetry.current();
        final HttpObserver observer = telemetry.observer();
        return observer == HttpObserver.NONE ? observer : new Linking(telemetry, observer);
    }

    /**
     * Ends the serving, then sends what was recorded of it: a signal leaves no later moment.
     *
     * @param serving Ends the serving.
     * @return What to run when this process ends, by a signal too.
     */
    public static Runnable ending(final Runnable serving) {
        return () -> {
            try {
                serving.run();
            } finally {
                RunningTelemetry.current().close();
            }
        };
    }

    /** Opens the span that carries the link: an observed call's own span takes none. */
    private record Linking(Telemetry telemetry, HttpObserver observer) implements HttpObserver {

        @Override
        public Observed begin(final Route route, final String host, final int port) {
            if (telemetry.current().trace() != null) {
                return observer.begin(route, host, port);
            }
            final Span request = telemetry.span(REQUEST).server().root().link(trace()).start();
            try {
                return new Linked(request, observer.begin(route, host, port));
            } catch (final RuntimeException ex) {
                request.close();
                throw ex;
            }
        }

        @Override
        public Runnable carried(final Runnable work) {
            return observer.carried(work);
        }
    }

    /** A call that ends its request's span with its own. */
    private record Linked(Span request, Observed call) implements Observed {

        @Override
        public Map<String, String> headers() {
            return call.headers();
        }

        @Override
        public void before(final Before before) {
            call.before(before);
        }

        @Override
        public void sent(final long bytes) {
            call.sent(bytes);
        }

        /**
         * Hands the answer to the call alone: one with an error's status fails the call's span, and
         * not the request's, since the task was answered.
         */
        @Override
        public void answered(final int status, final HttpHeaders headers) {
            call.answered(status, headers);
        }

        @Override
        public void ended(final long bytes) {
            call.ended(bytes);
        }

        @Override
        public void failed(final String errorType) {
            request.failed(errorType);
            call.failed(errorType);
        }

        @Override
        public void detail(final String key, final String value) {
            call.detail(key, value);
        }

        @Override
        public void detail(final String key, final long value) {
            call.detail(key, value);
        }

        @Override
        public void close() {
            try {
                call.close();
            } finally {
                request.close();
            }
        }
    }
}
