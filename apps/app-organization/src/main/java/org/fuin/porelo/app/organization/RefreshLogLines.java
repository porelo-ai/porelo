package org.fuin.porelo.app.organization;

import java.io.IOException;
import java.io.Writer;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.function.Supplier;

/**
 * The standard error of a display refresh, which the organization's refresh log holds: each line
 * begins with the time it was written, in UTC, and the fields that say which credential entries the
 * refresh was lent and the cause of its outcome, so a failed refresh is traced from the log alone.
 *
 * <p>A line is written whole when it ends, and one left open when the stream is flushed is written
 * then, so no text reaches the log without its prefix.
 */
final class RefreshLogLines extends Writer {

    private final Writer target;

    private final Supplier<String> fields;

    private final Clock clock;

    private final StringBuilder line = new StringBuilder();

    /**
     * Prefixes every line written to a target.
     *
     * @param target Where the lines go.
     * @param fields The fields after the time, read when each line is written.
     * @param clock The clock the time is read from.
     */
    RefreshLogLines(final Writer target, final Supplier<String> fields, final Clock clock) {
        this.target = target;
        this.fields = fields;
        this.clock = clock;
    }

    @Override
    public synchronized void write(final char[] text, final int offset, final int length)
            throws IOException {
        for (int at = offset; at < offset + length; at++) {
            final char each = text[at];
            if (each == '\n') {
                emit();
            } else if (each != '\r') {
                line.append(each);
            }
        }
    }

    @Override
    public synchronized void flush() throws IOException {
        if (!line.isEmpty()) emit();
        target.flush();
    }

    @Override
    public synchronized void close() throws IOException {
        flush();
    }

    private void emit() throws IOException {
        target.write(
                clock.instant().truncatedTo(ChronoUnit.SECONDS)
                        + " "
                        + fields.get()
                        + " "
                        + line
                        + "\n");
        line.setLength(0);
    }
}
