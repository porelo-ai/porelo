package org.fuin.porelo.core.process;

import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.telemetry.Span;
import org.fuin.porelo.wire.BoundedCommand;
import org.jspecify.annotations.Nullable;

/**
 * The span and the measure of one program Porelo runs, from its start to its end.
 *
 * <p>It names the program's file, the subcommand where {@link Subcommands} lists it, and the exit
 * code. An argument never enters it: one may be a secret, a path or a person's words.
 */
public final class ProgramSpan implements AutoCloseable {

    /** The variable that carries a trace to a started program. */
    public static final String TRACE = "TRACEPARENT";

    /** The variable a started program that records itself takes its name from. */
    public static final String SERVICE = "OTEL_SERVICE_NAME";

    /** A program's run up to its end. */
    @FunctionalInterface
    public interface Run {

        /**
         * Starts the program and waits for it.
         *
         * @param span The span, for a failure this run names better.
         * @return The exit code.
         * @throws IOException If it cannot be started.
         * @throws InterruptedException If the wait is called off.
         */
        int exitCode(ProgramSpan span) throws IOException, InterruptedException;
    }

    private static final String MEASURE = "porelo.program.duration";

    private final long since = System.nanoTime();

    private final Map<String, Object> measured = new HashMap<>();

    private final Span span;

    private boolean failed;

    private boolean closed;

    private ProgramSpan(final String program, final @Nullable String subcommand) {
        this.span =
                RunningTelemetry.current()
                        .span(subcommand == null ? program : program + " " + subcommand)
                        .client()
                        .start();
        put("process.executable.name", program);
        if (subcommand != null) {
            put("porelo.command", subcommand);
        }
    }

    /**
     * Opens the span of a program about to start, in the trace of this thread's work.
     *
     * @param arguments The program and its arguments.
     * @return The span, to be closed on this thread once the program ended.
     */
    public static ProgramSpan of(final List<String> arguments) {
        final int at = BoundedCommand.programIn(arguments);
        final String path = arguments.get(at);
        final String program = path.substring(path.lastIndexOf('/') + 1);
        return new ProgramSpan(
                program, Subcommands.of(program, arguments.subList(at + 1, arguments.size())));
    }

    /**
     * Runs a program under its span.
     *
     * @param arguments The program and its arguments.
     * @param task The container name of the task it runs for, or {@code null}.
     * @param run Runs it.
     * @return Its exit code.
     * @throws IOException What the run threw.
     * @throws InterruptedException What the run threw.
     */
    public static int around(
            final List<String> arguments, final @Nullable String task, final Run run)
            throws IOException, InterruptedException {
        try (ProgramSpan span = of(arguments)) {
            if (task != null) {
                span.task(task);
            }
            try {
                final int exitCode = run.exitCode(span);
                span.ended(exitCode);
                return exitCode;
            } catch (final InterruptedException ex) {
                span.failed("Cancelled");
                throw ex;
            } catch (final IOException | RuntimeException ex) {
                if (!span.failed) {
                    span.failed("NotRun");
                }
                throw ex;
            }
        }
    }

    /**
     * Names the task the program runs for, which no measure carries.
     *
     * @param task The task's container name.
     */
    private void task(final String task) {
        span.put("porelo.task", task);
    }

    /**
     * Hands this span's trace to a program that records itself, in place of the one of the work
     * around it.
     *
     * @param environment The program's environment, changed in place.
     */
    public void handTo(final Map<String, String> environment) {
        final String trace = span.trace();
        if (trace != null) {
            environment.put(TRACE, trace);
        }
    }

    /**
     * Says that the program ended by itself. What its exit code means is the caller's to know, so
     * none is a failure here.
     *
     * @param exitCode The exit code.
     */
    public void ended(final int exitCode) {
        measured.put("process.exit.code", exitCode);
        span.put("process.exit.code", exitCode);
    }

    /**
     * Says that the program did not start or gave no whole answer.
     *
     * @param why One word of Porelo's own.
     */
    public void failed(final String why) {
        failed = true;
        measured.put("error.type", why);
        span.failed(why);
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        span.close();
        RunningTelemetry.current()
                .duration(MEASURE)
                .record(Duration.ofNanos(System.nanoTime() - since), measured);
    }

    private void put(final String key, final String value) {
        measured.put(key, value);
        span.put(key, value);
    }
}
