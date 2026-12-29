package org.fuin.porelo.core.process;

import java.io.OutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.forge.http.HttpObserver;
import org.fuin.porelo.telemetry.Telemetry;
import org.jspecify.annotations.Nullable;

/**
 * The telemetry of this process, one for its whole life: every program it starts and every line it
 * says belongs to the same one.
 *
 * <p>Only a program's own entry point opens one and puts it here. Until then, and in a program that
 * opens none, it records nothing.
 */
public final class RunningTelemetry {

    private static final AtomicReference<Telemetry> CURRENT = new AtomicReference<>(unopened());

    private RunningTelemetry() {}

    /** Records nothing, and prints its lines to what standard error is when each is said. */
    private static Telemetry unopened() {
        return Telemetry.service(
                "unopened",
                "",
                Map.of("OTEL_SDK_DISABLED", "true"),
                new PrintStream(new StandardError(), true, System.err.charset()));
    }

    /** Standard error as it is now: a stream taken once would miss one set later. */
    private static final class StandardError extends OutputStream {

        @Override
        public void write(final int one) {
            System.err.write(one);
        }

        @Override
        public void write(final byte[] text, final int offset, final int length) {
            System.err.write(text, offset, length);
        }

        @Override
        public void flush() {
            System.err.flush();
        }
    }

    /**
     * Returns the telemetry in use.
     *
     * @return One that records nothing unless the program's entry point opened its own.
     */
    public static Telemetry current() {
        return Objects.requireNonNull(CURRENT.get(), "never set to null");
    }

    /**
     * Puts a telemetry in place, as a program does at its start and a test does around itself.
     *
     * @param telemetry The telemetry.
     * @return The one it replaced, for a test to put back.
     */
    public static Telemetry install(final Telemetry telemetry) {
        return Objects.requireNonNull(
                CURRENT.getAndSet(Objects.requireNonNull(telemetry)), "never set to null");
    }

    /**
     * Makes threads that go on with the trace of the thread that asks for one, for work of one call
     * done on several threads. It is not for threads kept beyond that call: they would hold on to
     * the trace of whoever came first.
     *
     * @param threads Makes the threads.
     * @return The same, each thread's work under the trace current when it was made.
     */
    public static ThreadFactory carrying(final ThreadFactory threads) {
        return work -> threads.newThread(carried(work));
    }

    /**
     * Hands the trace of this thread to work another thread does.
     *
     * @param work The work.
     * @return The same, under the trace that is current now.
     */
    public static Runnable carried(final Runnable work) {
        return current().carried(ReadTimings.carried(work));
    }

    /**
     * Returns what is told of this process's calls to other hosts. Asked where a client is made: a
     * program opens its telemetry before it makes one.
     *
     * @return The observer, {@link HttpObserver#NONE} while nothing is recorded.
     */
    public static HttpObserver observer() {
        return current().observer();
    }

    /**
     * Returns the address a program with these settings sends its telemetry to.
     *
     * @param environment The program's environment.
     * @return The address, or {@code null} when telemetry is off or the address is refused.
     */
    public static @Nullable URI collector(final Map<String, String> environment) {
        return Telemetry.collector(environment);
    }

    /**
     * Returns the trace a program started now belongs to.
     *
     * @return The text of a {@code traceparent}, or {@code null} when this thread records nothing.
     */
    public static @Nullable String trace() {
        return current().current().trace();
    }
}
