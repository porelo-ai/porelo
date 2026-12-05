package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import org.fuin.porelo.app.model.StartSteps;

/**
 * Where a launch's lines go: progress to its output, refusals to its error writer, which hands each
 * line to the start's steps as it prints it. It only forwards, one {@code println} per line, so
 * what a person reads and in which order is the writers'.
 */
final class LaunchReporter {

    /** The line that ends a refusal before anything of the task exists. */
    static final String NOTHING_CREATED = "porelo: nothing was created";

    private final PrintWriter out;

    private final PrintWriter err;

    /**
     * Reports to two writers.
     *
     * @param out Progress.
     * @param err Refusals and warnings, as the start's steps see them.
     */
    LaunchReporter(final PrintWriter out, final PrintWriter err) {
        this.out = out;
        this.err = err;
    }

    /**
     * Wraps an error writer so the start's steps keep every line printed to it as a refusal.
     *
     * @param err The writer the lines reach.
     * @param steps Where the start's stages are kept.
     * @return The writer that reports each line, flushing as it prints one.
     */
    static PrintWriter reported(final PrintWriter err, final StartSteps steps) {
        return new PrintWriter(err, true) {
            /** {@inheritDoc} */
            @Override
            public void println(String line) {
                steps.refusal(line);
                super.println(line);
            }
        };
    }

    /**
     * The output writer, for what a launch hands its output to.
     *
     * @return The writer progress goes to.
     */
    PrintWriter out() {
        return out;
    }

    /**
     * The error writer, for what a launch hands its refusals to.
     *
     * @return The writer refusals go to.
     */
    PrintWriter err() {
        return err;
    }

    /**
     * Says a line of progress, without flushing.
     *
     * @param line The line.
     */
    void say(final String line) {
        out.println(line);
    }

    /** Says an empty line, without flushing. */
    void blank() {
        out.println();
    }

    /** Flushes what was said. */
    void flushSaid() {
        out.flush();
    }

    /**
     * Prints a refusal, line by line, and answers its exit code.
     *
     * @param code The exit code the start ends with.
     * @param lines The lines, in order.
     * @return {@code code}.
     */
    int refuse(final int code, final String... lines) {
        warn(lines);
        return code;
    }

    /**
     * Prints lines to the error writer, line by line, and flushes it.
     *
     * @param lines The lines, in order.
     */
    void warn(final String... lines) {
        for (final String line : lines) {
            err.println(line);
        }
        err.flush();
    }
}
