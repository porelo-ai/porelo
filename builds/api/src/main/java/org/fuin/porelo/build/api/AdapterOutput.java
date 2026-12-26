package org.fuin.porelo.build.api;

import java.io.IOException;
import java.io.Reader;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * What an adapter writes after it is ready, its standard error merged in: read to its end, so a
 * line more never meets a full pipe, and logged line by line under the adapter's file name, since
 * it is where an adapter says what it measured. Every token lent to the adapter is scrubbed.
 *
 * <p>Two threads per adapter process: one reads, scrubs and cuts lines and hands them on without
 * ever waiting, so a log sink that blocks never stops the adapter; the other logs them. At most
 * {@link #QUEUE_LINES} lines wait and at most {@link #LINES_PER_MINUTE} are logged in a minute; the
 * rest are dropped and counted, and the next time logging goes on one line says how many.
 */
final class AdapterOutput {

    /** What ends a line of an adapter's output that was cut at {@link #LINE_LIMIT} characters. */
    static final String CUT = " [cut]";

    /** The most characters of one line of an adapter's output that reach the caller's log. */
    static final int LINE_LIMIT = 1_000;

    /** What stands in a logged line for a token lent to the adapter. */
    static final String TOKEN = "[token]";

    /**
     * How many characters past {@link #LINE_LIMIT} a line is read before it is scrubbed, so that a
     * token beginning within the bound is read whole, even one lent while the line was written.
     */
    static final int READ_MARGIN = 4_096;

    /** The most lines waiting to be logged; a line beyond them is dropped and counted. */
    static final int QUEUE_LINES = 256;

    /** The most lines of one adapter process logged in a minute; the rest are dropped, counted. */
    static final int LINES_PER_MINUTE = 600;

    /** How long the logging thread waits for a line before it reports drops and looks again. */
    private static final long IDLE_MILLIS = 1_000;

    private static final long MINUTE_NANOS = TimeUnit.MINUTES.toNanos(1);

    private static final System.Logger LOG = System.getLogger(AdapterOutput.class.getName());

    private final String name;

    private final BlockingQueue<String> waiting = new ArrayBlockingQueue<>(QUEUE_LINES);

    private final AtomicLong dropped = new AtomicLong();

    private final AtomicBoolean ended = new AtomicBoolean();

    private AdapterOutput(final String name) {
        this.name = name;
    }

    /**
     * Logs what went wrong with an adapter's process.
     *
     * @param text What, without a token.
     */
    static void warn(final String text) {
        LOG.log(System.Logger.Level.WARNING, text);
    }

    /**
     * Starts reading and logging an adapter's output.
     *
     * @param name The adapter's file name, which each logged line starts with.
     * @param reader Its output, after its ready line; closed at its end.
     * @param lent The tokens lent to it so far, longest first.
     */
    static void start(final String name, final Reader reader, final Supplier<List<String>> lent) {
        final AdapterOutput output = new AdapterOutput(name);
        Thread.ofPlatform().daemon().name("porelo-adapter-output-log").start(output::log);
        Thread.ofPlatform()
                .daemon()
                .name("porelo-adapter-output")
                .start(() -> output.read(reader, lent));
    }

    /** Reads lines and hands each on without waiting, dropping what is beyond the bounds. */
    private void read(final Reader reader, final Supplier<List<String>> lent) {
        long minute = System.nanoTime();
        int inMinute = 0;
        try (reader) {
            String line;
            while ((line = boundedLine(reader, lent)) != null) {
                if (line.isEmpty()) {
                    continue;
                }
                final long now = System.nanoTime();
                if (now - minute >= MINUTE_NANOS) {
                    minute = now;
                    inMinute = 0;
                }
                if (inMinute < LINES_PER_MINUTE && waiting.offer(line)) {
                    inMinute++;
                } else {
                    dropped.incrementAndGet();
                }
            }
        } catch (IOException ex) {
            // The adapter ended.
        } finally {
            ended.set(true);
        }
    }

    /** Logs the lines handed on, and how many were dropped, until the output has ended. */
    private void log() {
        try {
            while (true) {
                // Read before waiting: once it is set, every drop is counted before the wait.
                final boolean done = ended.get();
                final String line = waiting.poll(IDLE_MILLIS, TimeUnit.MILLISECONDS);
                final long gone = dropped.getAndSet(0);
                if (gone > 0) {
                    LOG.log(System.Logger.Level.INFO, name + ": [" + gone + " lines dropped]");
                }
                if (line != null) {
                    LOG.log(System.Logger.Level.INFO, name + ": " + line);
                } else if (done) {
                    return;
                }
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Reads one line, keeping at most {@link #LINE_LIMIT} characters of it, each lent token as
     * {@link #TOKEN} and each control, separator or format character as a space, so one line of the
     * adapter stays one bounded line of the log that holds no token, nor the start of one.
     *
     * <p>Tokens are replaced before the line is cut: up to {@link #LINE_LIMIT} and {@link
     * #READ_MARGIN} characters are read, at least the longest token's length past the bound, so a
     * token that begins within the bound is read whole. The tokens are asked for again when the
     * line has ended, so one lent while it was written is scrubbed too. Of a line read only in
     * part, an end that begins a token is dropped too; a cut never leaves half a character.
     *
     * @param reader The adapter's output.
     * @param lent The tokens lent to it so far, longest first.
     * @return The line, stripped and ending in {@link #CUT} when it was longer; {@code null} at the
     *     end of the output.
     * @throws IOException When the output cannot be read.
     */
    static @Nullable String boundedLine(final Reader reader, final Supplier<List<String>> lent)
            throws IOException {
        int read = reader.read();
        if (read == -1) {
            return null;
        }
        final int window = LINE_LIMIT + Math.max(READ_MARGIN, longest(lent.get()));
        final StringBuilder kept = new StringBuilder();
        boolean cut = false;
        for (; read != -1 && read != '\n'; read = reader.read()) {
            if (kept.length() < window) {
                kept.append((char) read);
            } else {
                cut = true;
            }
        }
        final List<String> tokens = lent.get();
        String line = scrubbed(kept.toString(), tokens);
        if (cut) {
            line = line.substring(0, line.length() - begunToken(line, tokens));
        }
        line = shown(line).strip();
        if (line.length() > LINE_LIMIT) {
            line = line.substring(0, LINE_LIMIT);
            cut = true;
        }
        if (cut && !line.isEmpty() && Character.isHighSurrogate(line.charAt(line.length() - 1))) {
            line = line.substring(0, line.length() - 1);
        }
        return cut ? line.strip() + CUT : line;
    }

    private static int longest(final List<String> tokens) {
        return tokens.isEmpty() ? 0 : tokens.get(0).length();
    }

    /**
     * Returns a text with every span of lent tokens replaced by one {@link #TOKEN}: read from the
     * left, at each place the longest token there starts a span, and every token that begins within
     * the span and reaches past it widens it, so overlapping tokens leave no tail.
     */
    static String scrubbed(final String text, final List<String> tokens) {
        if (tokens.isEmpty()) {
            return text;
        }
        final StringBuilder out = new StringBuilder(text.length());
        int at = 0;
        while (at < text.length()) {
            int end = matchEnd(text, at, tokens);
            if (end == at) {
                out.append(text.charAt(at));
                at++;
                continue;
            }
            for (int inner = at + 1; inner < end; inner++) {
                end = Math.max(end, matchEnd(text, inner, tokens));
            }
            out.append(TOKEN);
            at = end;
        }
        return out.toString();
    }

    /** Returns where the longest token starting at a place ends, or the place for none. */
    private static int matchEnd(final String text, final int at, final List<String> tokens) {
        int end = at;
        for (final String token : tokens) {
            if (text.startsWith(token, at)) {
                end = Math.max(end, at + token.length());
            }
        }
        return end;
    }

    /**
     * Returns a text with each control, line or paragraph separator and format character a space.
     */
    private static String shown(final String text) {
        final StringBuilder shown = new StringBuilder(text.length());
        text.codePoints()
                .forEach(
                        each -> {
                            if (Character.isISOControl(each)
                                    || each == 0x2028
                                    || each == 0x2029
                                    || Character.getType(each) == Character.FORMAT) {
                                shown.append(' ');
                            } else {
                                shown.appendCodePoint(each);
                            }
                        });
        return shown.toString();
    }

    /** Returns how many characters at a text's end begin one of the tokens, the most of them. */
    private static int begunToken(final String text, final List<String> tokens) {
        int most = 0;
        for (final String token : tokens) {
            for (int length = Math.min(token.length() - 1, text.length());
                    length > most;
                    length--) {
                if (text.endsWith(token.substring(0, length))) {
                    most = length;
                    break;
                }
            }
        }
        return most;
    }
}
