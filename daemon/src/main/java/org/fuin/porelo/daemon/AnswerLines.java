package org.fuin.porelo.daemon;

import java.io.IOException;
import java.io.Writer;

/**
 * Sends what a call's work prints as it happens, one answer for each line once it ends: a build or
 * a start takes minutes, and showing nothing for that long looks like having hung.
 *
 * <p>A reader that leaves ends the sending alone, never the work.
 */
final class AnswerLines extends Writer {

    /** Sends one line. */
    @FunctionalInterface
    interface Sender {

        /**
         * Sends it.
         *
         * @param line The line, without its end.
         * @throws IOException If the caller is gone.
         */
        void send(String line) throws IOException;
    }

    private final Sender sender;

    private final StringBuilder line = new StringBuilder();

    /** Set once the caller has gone, after which this stops trying to reach it. */
    private boolean gone;

    /**
     * Constructor.
     *
     * @param sender Sends each line.
     */
    AnswerLines(final Sender sender) {
        this.sender = sender;
    }

    @Override
    public void write(final char[] buffer, final int offset, final int length) {
        line.append(buffer, offset, length);
        int end;
        while ((end = line.indexOf("\n")) >= 0) {
            final String complete = line.substring(0, end);
            line.delete(0, end + 1);
            send(complete);
        }
    }

    private void send(final String complete) {
        if (gone) {
            return;
        }
        try {
            sender.send(complete);
        } catch (final IOException ex) {
            // A disconnected client must not cancel the work it asked for.
            gone = true;
        }
    }

    @Override
    public void flush() {
        // A line goes out once it ends; the start of one waits for its end.
    }

    @Override
    public void close() {
        // Nothing to release: the connection belongs to the server.
    }
}
