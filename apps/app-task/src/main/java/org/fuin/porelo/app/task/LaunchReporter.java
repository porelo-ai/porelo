package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import org.fuin.porelo.app.model.StartSteps;

/**
 * Where a launch's lines go: progress and warnings as notices, a refusal as a value, and the
 * writers for the parts of the start that still print their own text, whose lines become notices
 * too. It only forwards, one notice per line, so what a person reads and in which order is the
 * notices'.
 */
final class LaunchReporter {

    /** The line that ends a refusal before anything of the task exists. */
    static final String NOTHING_CREATED = StartLines.NOTHING_CREATED;

    private final StartNotices notices;

    private final PrintWriter out;

    private final PrintWriter err;

    /**
     * Reports to notices, handing the parts that still print the writers given.
     *
     * @param notices Where progress and warnings go.
     * @param out Progress, for the parts that still print it.
     * @param err Refusals and warnings, for the parts that still print them, as the start's steps
     *     see them.
     */
    LaunchReporter(final StartNotices notices, final PrintWriter out, final PrintWriter err) {
        this.notices = notices;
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
        notices.notice(Notice.said(line));
    }

    /** Says an empty line, without flushing. */
    void blank() {
        notices.notice(Notice.blank());
    }

    /** Flushes what was said. */
    void flushSaid() {
        notices.flush();
    }

    /**
     * Refuses the start.
     *
     * @param reason Why.
     * @param nothingCreated Whether a person is told that nothing of the task was made.
     * @param detail The lines about it, in order, without Porelo's prefix.
     * @return The refusal, for the launch to end with.
     */
    StartResult.Refused refuse(
            final StartRefusal reason, final boolean nothingCreated, final String... detail) {
        return new StartResult.Refused(reason, java.util.List.of(detail), nothingCreated);
    }

    /**
     * Prints a refusal, line by line, and answers its exit code: for the parts of the start that
     * still end with a code of their own.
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
     * Says lines that warn, line by line, and flushes them.
     *
     * @param lines The lines, in order.
     */
    void warn(final String... lines) {
        for (final String line : lines) {
            notices.notice(Notice.warning(line));
        }
        notices.flush();
    }
}
