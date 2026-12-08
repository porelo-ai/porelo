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

    /** Whether the start's end was said already, ahead of its clean-up. */
    private boolean ended;

    /** Whether the end said is still being said, or its saying threw. */
    private boolean saying;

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
     * Says a refusal, once, in the words of {@link StartLines}, after what the writers hold of a
     * line.
     *
     * @param reason Why.
     * @param nothingCreated Whether a person is told that nothing of the task was made.
     * @param detail The lines about it, in order, without Porelo's prefix.
     * @return {@code reason}.
     */
    StartRefusal say(
            final StartRefusal reason, final boolean nothingCreated, final String... detail) {
        flushSaid();
        TaskLaunch.warn(
                notices,
                StartLines.lines(
                                new StartResult.Refused(
                                        reason, java.util.List.of(detail), nothingCreated))
                        .toArray(String[]::new));
        return reason;
    }

    /**
     * Refuses the start for a given file the message filter stopped.
     *
     * @param stopped What stopped it.
     * @return The refusal, naming the file alone.
     */
    StartResult.Refused refuse(final GivenScreen.Stopped stopped) {
        return new StartResult.Refused(
                stopped.reason(), java.util.List.of(stopped.line()), true, stopped.file());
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
        TaskLaunch.warn(notices, lines);
        return code;
    }

    /**
     * Where a part of the start says its notices itself: each goes to the notices this reporter
     * forwards to, in the order it is said.
     *
     * @return The notices, in the order they are said.
     */
    StartNotices notices() {
        return new StartNotices() {
            /** {@inheritDoc} */
            @Override
            public void notice(final Notice notice) {
                notices.notice(notice);
            }

            /** {@inheritDoc} */
            @Override
            public void ended(final StartResult result) {
                endNow(result);
            }

            /** {@inheritDoc} */
            @Override
            public void flush() {
                flushSaid();
            }
        };
    }

    /**
     * Ends the start now, before what its clean-up says: once, and the launch then ends with it
     * without saying it again. An end whose saying threw is not said again, and is not an error to
     * end a second time: the clean-up that follows the failure goes on, and the failure is its
     * cause.
     *
     * @param result How it ended.
     * @param <T> Its kind.
     * @return {@code result}.
     */
    <T extends StartResult> T endNow(final T result) {
        if (ended) {
            if (saying) {
                // The first end threw: its cause is what ends the start now, and nothing may stop
                // the clean-up that follows.
                saying = false;
                return result;
            }
            throw new IllegalStateException("a start ends once");
        }
        ended = true;
        saying = true;
        notices.ended(result);
        saying = false;
        return result;
    }

    /**
     * Says whether the start's end was said already, by {@link #endNow}.
     *
     * @return {@code true} once it was.
     */
    boolean endSaid() {
        return ended;
    }
}
