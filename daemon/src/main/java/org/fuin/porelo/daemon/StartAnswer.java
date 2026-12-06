package org.fuin.porelo.daemon;

import java.io.PrintWriter;
import java.io.Writer;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.fuin.porelo.app.task.Notice;
import org.fuin.porelo.app.task.StartLines;
import org.fuin.porelo.app.task.StartNotices;
import org.fuin.porelo.app.task.StartResult;

/**
 * What one {@code Start} call answers with, as its start says it: each line, in the order the
 * notices come, either sent at once to a caller that streams or kept for the final reply's output.
 * Both of the start's streams go to the one answer, as the command line's would to one terminal.
 * Any thread may say a line: every entry point takes the one lock, so a line is never lost, doubled
 * or split. Once the final reply is taken, or {@link #close()} is called, a late notice is dropped,
 * so nothing streams after the final reply.
 */
final class StartAnswer implements StartNotices {

    private final Writer sink =
            new Writer() {
                @Override
                public void write(final char[] chars, final int offset, final int length) {
                    take(new String(chars, offset, length));
                }

                @Override
                public void flush() {
                    // A line goes out once it ends; the start of one waits for its end.
                }

                @Override
                public void close() {
                    // Nothing to release.
                }
            };

    // A print writer locks on the writer it wraps, not on that writer's lock: the answer's lock is
    // that writer itself, so a println and another thread's notice never interleave.
    private final Object lock = sink;

    private final List<String> kept = new ArrayList<>();

    private final StringBuilder line = new StringBuilder();

    private final Consumer<String> sent;

    private final boolean streaming;

    private boolean over;

    private StartAnswer(final Consumer<String> sent, final boolean streaming) {
        this.sent = sent;
        this.streaming = streaming;
    }

    /**
     * An answer whose lines go out one by one as they end.
     *
     * @param sent Sends one line.
     * @return The answer.
     */
    static StartAnswer streamed(final Consumer<String> sent) {
        return new StartAnswer(sent, true);
    }

    /**
     * An answer whose lines are kept for the final reply.
     *
     * @return The answer.
     */
    static StartAnswer collected() {
        return new StartAnswer(each -> {}, false);
    }

    /** {@inheritDoc} */
    @Override
    public void notice(final Notice notice) {
        synchronized (lock) {
            if (notice.kind() == Notice.Kind.PRINTED) {
                take(notice.text());
                return;
            }
            for (final String each : StartLines.lines(notice)) {
                take(each + "\n");
            }
        }
    }

    /** {@inheritDoc} */
    @Override
    public void ended(final StartResult result) {
        synchronized (lock) {
            for (final String each : StartLines.lines(result)) {
                take(each + "\n");
            }
        }
    }

    /**
     * A writer for what the start's steps report themselves, as text of the answer.
     *
     * @return The writer.
     */
    PrintWriter writer() {
        return new PrintWriter(sink, true);
    }

    /**
     * The final reply's output, each line as it was said and what was begun of a line last: empty
     * when the lines went out as they ended.
     *
     * @return The lines.
     */
    List<String> output() {
        synchronized (lock) {
            over = true;
            if (streaming) {
                return List.of();
            }
            final List<String> output = new ArrayList<>(kept);
            output.add(line.toString());
            return List.copyOf(output);
        }
    }

    /**
     * Ends the answer: a notice said after this is dropped. The daemon calls it once the final
     * reply is built from this answer, whichever thread may still be saying lines.
     */
    void close() {
        synchronized (lock) {
            over = true;
        }
    }

    /**
     * The lines said, without an empty end: the output of a start its credentials refused.
     *
     * @return The lines.
     */
    List<String> lines() {
        synchronized (lock) {
            over = true;
            if (streaming) {
                return List.of();
            }
            final List<String> lines = new ArrayList<>(kept);
            if (!line.isEmpty()) {
                lines.add(line.toString());
            }
            return List.copyOf(lines);
        }
    }

    private void take(final String text) {
        synchronized (lock) {
            if (over) {
                return;
            }
            line.append(text);
            int end;
            while ((end = line.indexOf("\n")) >= 0) {
                final String complete = line.substring(0, end);
                line.delete(0, end + 1);
                if (streaming) {
                    sent.accept(complete);
                } else {
                    kept.add(complete);
                }
            }
        }
    }
}
