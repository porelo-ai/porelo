package org.fuin.porelo.app.task;

import java.io.PrintWriter;

/**
 * Test helper: a start's notices printed to two writers as a command line prints them, for tests
 * outside this package that read what a start said as text.
 */
public final class PrintingNotices implements StartNotices {

    private final PrintedNotices printed;

    /**
     * Prints to two writers.
     *
     * @param out Progress.
     * @param err Warnings and refusals.
     */
    public PrintingNotices(final PrintWriter out, final PrintWriter err) {
        this.printed = new PrintedNotices(out, err);
    }

    /** {@inheritDoc} */
    @Override
    public void notice(final Notice notice) {
        printed.notice(notice);
    }

    /** {@inheritDoc} */
    @Override
    public void ended(final StartResult result) {
        printed.ended(result);
    }

    /** {@inheritDoc} */
    @Override
    public void flush() {
        printed.flush();
    }
}
