package org.fuin.porelo.core.process;

import java.io.PrintWriter;
import java.io.Writer;
import java.util.function.Consumer;
import org.fuin.porelo.telemetry.Log;

/**
 * The lines a program writes to its log, which is standard error: each is printed whole, and what a
 * collector receives of it is Porelo's own fixed words, under the trace of the work that says it.
 *
 * <p>Every method that takes a line takes those words beside it, written where the line is: what an
 * exception, a request, a path, a chosen name or another program said is in the line alone.
 */
public final class ProgramLog {

    private ProgramLog() {}

    /**
     * Writes a line that holds nothing but fixed words.
     *
     * @param words The line.
     */
    public static void line(final String words) {
        log().line(words);
    }

    /**
     * Writes a line.
     *
     * @param printed The line, as a person reads it.
     * @param words What leaves this machine of it, fixed words alone.
     */
    public static void line(final String printed, final String words) {
        log().line(printed, words);
    }

    /**
     * Writes a line about a failure, whose class leaves this machine and whose message does not.
     *
     * @param printed The line, as a person reads it.
     * @param words What leaves this machine beside the class, fixed words alone.
     * @param failure The failure.
     */
    public static void failed(final String printed, final String words, final Throwable failure) {
        log().line(printed, words + ": " + failure.getClass().getSimpleName());
    }

    /**
     * Returns what writes each line it is given, for a part that says its lines to its caller.
     *
     * @param prefix What is printed before each, such as {@code "porelod: "}.
     * @param words What leaves this machine for each, fixed words alone.
     * @return The writer of lines.
     */
    public static Consumer<String> lines(final String prefix, final String words) {
        return line -> line(prefix + line, words);
    }

    /**
     * Returns a writer whose every whole line is one of the log, for a part that prints.
     *
     * @param words What leaves this machine for each, fixed words alone.
     * @return The writer.
     */
    public static PrintWriter writer(final String words) {
        return new PrintWriter(new Lines(words), true);
    }

    private static Log log() {
        return RunningTelemetry.current().logger("porelo");
    }

    /** Keeps what was written until its line has ended. */
    private static final class Lines extends Writer {

        private final String words;

        private final StringBuilder begun = new StringBuilder();

        Lines(final String words) {
            this.words = words;
        }

        @Override
        public void write(final char[] text, final int offset, final int length) {
            synchronized (lock) {
                begun.append(text, offset, length);
                int end = begun.indexOf("\n");
                while (end >= 0) {
                    line(begun.substring(0, end), words);
                    begun.delete(0, end + 1);
                    end = begun.indexOf("\n");
                }
            }
        }

        @Override
        public void flush() {
            // A line leaves when it is whole; half of one would be exported as two.
        }

        @Override
        public void close() {
            synchronized (lock) {
                if (!begun.isEmpty()) {
                    line(begun.toString(), words);
                    begun.setLength(0);
                }
            }
        }
    }
}
