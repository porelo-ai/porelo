package org.fuin.porelo.core.process;

import java.util.EnumSet;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * One command's organization and project read durations. Nested steps count their own time only;
 * parallel workers contribute elapsed work, which can exceed the command's elapsed time. Only
 * durations and fixed outcomes are printed, through the program's existing log.
 */
public final class ReadTimings {
    private static final ScopedValue<ReadTimings> CURRENT = ScopedValue.newInstance();
    private static final ScopedValue<Measurement> STEP = ScopedValue.newInstance();

    /** The parts of a read that can hold up an answer. */
    public enum Phase {
        /** Waiting for another read's lock. */
        WAIT,
        /** Getting a repository into a scratch clone. */
        FETCH,
        /** Judging history and signatures against the current keys. */
        CHECK,
        /** Reading repository or kept files, or parsing a project's file. */
        READ
    }

    /** Fixed descriptions of what the reads answered, independent of the command's exit code. */
    public enum Result {
        /** The project's file on this machine was read. */
        LOCAL,
        /** A complete organization or project file was checked. */
        CHECKED,
        /** Display state kept by an earlier check was read. */
        KEPT,
        /** The organization check did not reach its tip. */
        INCOMPLETE,
        /** The current checks refused the file or state. */
        REFUSED,
        /** A source could not be reached. */
        UNREACHABLE
    }

    /** Work whose failure is still measured and then passed to its caller. */
    @FunctionalInterface
    public interface Work<T extends @Nullable Object, X extends Exception> {
        /**
         * Runs the step.
         *
         * @return The step's answer.
         * @throws X When the step fails.
         */
        T run() throws X;
    }

    private final LongSupplier clock;
    private final String command;
    private final long since;
    private final long[] elapsed = new long[Phase.values().length];
    private final Set<Measurement> active = new HashSet<>();
    private final Set<Result> results = EnumSet.noneOf(Result.class);
    private boolean read;
    private boolean ended;

    private ReadTimings(String command, LongSupplier clock) {
        this.command = command;
        this.clock = clock;
        since = clock.getAsLong();
    }

    /**
     * Logs once when a command that read something ends, including a nonzero exit or a failure.
     * Nested callers join the existing command and emit no extra line.
     *
     * @param command The command, whose arguments are never inspected.
     * @return Its exit code.
     */
    public static int command(Supplier<Integer> command) {
        return command("read", command);
    }

    /**
     * Records a command by the fixed name its command definition gives it, never its arguments.
     *
     * @param name The program's fixed command name.
     * @param command The command.
     * @return Its exit code.
     */
    public static int command(String name, Supplier<Integer> command) {
        return command(name, command, System::nanoTime);
    }

    static int command(Supplier<Integer> command, LongSupplier clock) {
        return command("read", command, clock);
    }

    private static int command(String name, Supplier<Integer> command, LongSupplier clock) {
        if (CURRENT.isBound()) return command.get();
        final ReadTimings timing = new ReadTimings(name, clock);
        Integer exit = null;
        try {
            exit = ScopedValue.where(CURRENT, timing).call(command::get);
            return exit;
        } finally {
            timing.finish(exit);
        }
    }

    /**
     * Adds a fixed read result to the summary, so a kept or refused answer is visible even when the
     * command successfully displayed it.
     *
     * @param result What the read answered.
     */
    public static void result(Result result) {
        if (CURRENT.isBound()) CURRENT.get().add(result);
    }

    private synchronized void add(Result result) {
        if (!ended) {
            read = true;
            results.add(result);
        }
    }

    /**
     * Measures even a step that throws. Outside a command it runs without collecting anything.
     *
     * @param phase The part of the read.
     * @param work The work.
     * @return Its answer.
     * @throws X When the work fails.
     * @param <X> The failure type.
     * @param <T> The answer's type.
     */
    public static <T extends @Nullable Object, X extends Exception> T measure(
            Phase phase, Work<T, X> work) throws X {
        if (!CURRENT.isBound()) return work.run();
        final ReadTimings timing = CURRENT.get();
        final Measurement step = timing.begin(phase, STEP.isBound() ? STEP.get() : null);
        try {
            return ScopedValue.where(STEP, step).call(work::run);
        } finally {
            timing.end(step);
        }
    }

    /** Carries the command's accumulator, without treating parallel work as a nested step. */
    static Runnable carried(Runnable work) {
        if (!CURRENT.isBound()) return work;
        final ReadTimings timing = CURRENT.get();
        return () -> ScopedValue.where(CURRENT, timing).run(work);
    }

    private synchronized Measurement begin(Phase phase, @Nullable Measurement parent) {
        final Measurement step =
                new Measurement(
                        phase,
                        clock.getAsLong(),
                        parent != null && active.contains(parent) ? parent : null);
        if (!ended) {
            read = true;
            active.add(step);
        }
        return step;
    }

    private synchronized void end(Measurement step) {
        if (ended) return;
        final long duration = clock.getAsLong() - step.since;
        active.remove(step);
        elapsed[step.phase.ordinal()] += duration - step.children;
        if (step.parent != null) step.parent.children += duration;
    }

    private void finish(@Nullable Integer exit) {
        final Summary summary;
        synchronized (this) {
            ended = true;
            if (!read) return;
            final long now = clock.getAsLong();
            // A cancelled worker may still be ending: include the time up to this answer only.
            for (final Measurement step : active) {
                final long duration = now - step.since;
                elapsed[step.phase.ordinal()] += duration - step.children;
                if (step.parent != null) elapsed[step.parent.phase.ordinal()] -= duration;
            }
            active.clear();
            summary =
                    new Summary(
                            command,
                            elapsed[Phase.WAIT.ordinal()],
                            elapsed[Phase.FETCH.ordinal()],
                            elapsed[Phase.CHECK.ordinal()],
                            elapsed[Phase.READ.ordinal()],
                            now - since,
                            exit,
                            results);
        }
        try {
            StepLog.current().read(summary);
        } catch (RuntimeException ex) {
            // The command has its answer, or its own failure to tell; a lost line changes neither.
        }
    }

    /** A completed command, with no request values or diagnostics. */
    record Summary(
            String command,
            long waitNanos,
            long fetchNanos,
            long checkNanos,
            long readNanos,
            long totalNanos,
            @Nullable Integer exit,
            Set<Result> results) {
        Summary {
            results = Set.copyOf(results);
        }

        String fields() {
            return "command=\""
                    + command
                    + "\" wait_ns="
                    + waitNanos
                    + " fetch_ns="
                    + fetchNanos
                    + " check_ns="
                    + checkNanos
                    + " read_ns="
                    + readNanos
                    + " total_ns="
                    + totalNanos
                    + " outcome="
                    + (exit == null ? "failed" : exit == 0 ? "success" : "nonzero")
                    + " exit="
                    + (exit == null ? "unknown" : exit)
                    + " results="
                    + (results.isEmpty()
                            ? "unknown"
                            : results.stream()
                                    .sorted()
                                    .map(result -> result.name().toLowerCase(Locale.ROOT))
                                    .collect(Collectors.joining(",")));
        }
    }

    /** Only the owning accumulator's monitor reads or writes a step's child duration. */
    private static final class Measurement {
        private final Phase phase;
        private final long since;
        private final @Nullable Measurement parent;
        private long children;

        Measurement(Phase phase, long since, @Nullable Measurement parent) {
            this.phase = phase;
            this.since = since;
            this.parent = parent;
        }
    }
}
