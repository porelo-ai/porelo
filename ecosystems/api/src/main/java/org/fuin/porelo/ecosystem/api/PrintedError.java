package org.fuin.porelo.ecosystem.api;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Reads what a plugin prints, so that it never meets a full pipe, and keeps nothing of it but the
 * name of the last error it printed: a plugin reads a person's settings files, and what it prints
 * may quote a password.
 */
final class PrintedError {

    /** The most of one line that is looked at; an error's name stands at its start. */
    private static final int LINE = 1024;

    /**
     * A line as a stack trace begins: a class's full name that says it is an error, with nothing or
     * a colon behind it. Only the name is ever taken.
     */
    private static final Pattern ERROR =
            Pattern.compile(
                    "(?:Exception in thread \"[^\"]*\" )?"
                            + "((?:[a-z][a-z0-9_]{0,63}\\.){1,16}"
                            + "[A-Z][A-Za-z0-9_$]{0,127}(?<=Exception|Error))"
                            + "(?::.*)?");

    private final Thread reader;

    private volatile @Nullable String last;

    private PrintedError(final InputStream output) {
        this.reader =
                Thread.ofPlatform()
                        .daemon()
                        .name("porelo-ecosystem-output")
                        .unstarted(() -> read(output));
    }

    /**
     * Starts reading what a plugin prints, until it ends.
     *
     * @param output Its output.
     * @return What keeps the name.
     */
    static PrintedError of(final InputStream output) {
        final PrintedError printed = new PrintedError(output);
        printed.reader.start();
        return printed;
    }

    /**
     * Returns the name of the last error an ended plugin printed.
     *
     * @param limit How long the rest of its output may take to be read.
     * @return The name, or {@code null} when it printed none.
     * @throws InterruptedException When the wait is interrupted.
     */
    @Nullable String afterItsEnd(final Duration limit) throws InterruptedException {
        reader.join(limit);
        return last;
    }

    /**
     * Returns the name of the last error in a text.
     *
     * @param text What a plugin said.
     * @return The name, or {@code null} when it holds none.
     */
    static @Nullable String in(final String text) {
        return text.lines()
                .map(PrintedError::nameAt)
                .filter(java.util.Objects::nonNull)
                .reduce((before, after) -> after)
                .orElse(null);
    }

    private static @Nullable String nameAt(final String line) {
        final Matcher matcher = ERROR.matcher(line);
        return matcher.matches() ? matcher.group(1) : null;
    }

    private void read(final InputStream output) {
        try (output;
                Lines lines = new Lines()) {
            output.transferTo(lines);
        } catch (IOException ex) {
            // The plugin ended.
        }
    }

    /** Looks at each line as it ends and forgets it. */
    private final class Lines extends OutputStream {

        private final byte[] line = new byte[LINE];

        private int length;

        @Override
        public void write(final int each) {
            if (each == '\n') {
                close();
            } else if (length < LINE && each != '\r') {
                line[length++] = (byte) each;
            }
        }

        @Override
        public void close() {
            final String name = nameAt(new String(line, 0, length, StandardCharsets.ISO_8859_1));
            if (name != null) {
                last = name;
            }
            length = 0;
        }
    }
}
