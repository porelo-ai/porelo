package org.fuin.porelo.app.task;

import java.io.PrintWriter;

/**
 * A start's notices printed as a command line prints them: progress to its output, warnings and
 * refusals to its error writer, in the words {@link StartLines} makes.
 */
final class PrintedNotices implements StartNotices {

    private final PrintWriter out;

    private final PrintWriter err;

    /**
     * Prints to two writers.
     *
     * @param out Progress.
     * @param err Warnings and refusals.
     */
    PrintedNotices(final PrintWriter out, final PrintWriter err) {
        this.out = out;
        this.err = err;
    }

    /** {@inheritDoc} */
    @Override
    public void notice(final Notice notice) {
        final PrintWriter to = notice.stream() == Notice.Stream.OUT ? out : err;
        if (notice.kind() == Notice.Kind.PRINTED) {
            printed(to, notice.stream(), notice.text());
            return;
        }
        if (notice.kind() == Notice.Kind.BLANK) {
            to.println();
            return;
        }
        for (final String line : StartLines.lines(notice)) {
            to.println(line);
        }
    }

    /**
     * Prints text as the part of the start that printed it would have: a line it ended with {@code
     * println}, so a writer that flushes on each line still does, and on the error stream flushed
     * as each such line was, and the start of a line as it came.
     */
    private void printed(final PrintWriter to, final Notice.Stream stream, final String text) {
        int from = 0;
        int end;
        while ((end = text.indexOf('\n', from)) >= 0) {
            to.println(text.substring(from, end));
            if (stream == Notice.Stream.ERR) {
                to.flush();
            }
            from = end + 1;
        }
        if (from < text.length()) {
            to.print(text.substring(from));
        }
    }

    /** {@inheritDoc} */
    @Override
    public void ended(final StartResult result) {
        final java.util.List<String> lines = StartLines.lines(result);
        if (lines.isEmpty()) {
            return;
        }
        for (final String line : lines) {
            err.println(line);
        }
        err.flush();
    }

    /** {@inheritDoc} */
    @Override
    public void flush() {
        out.flush();
        err.flush();
    }
}
