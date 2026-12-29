package org.fuin.porelo.legs;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.jspecify.annotations.Nullable;

/**
 * Standard output with the part of the leg in front of each line, so the lines of several machines
 * can be told apart in one log. A thread a part starts writes under the part's name too.
 */
final class PartLines extends OutputStream {

    private static final InheritableThreadLocal<@Nullable String> PART =
            new InheritableThreadLocal<>();

    private final ThreadLocal<ByteArrayOutputStream> begun =
            ThreadLocal.withInitial(ByteArrayOutputStream::new);

    private final PrintStream log;

    PartLines(final PrintStream log) {
        this.log = log;
    }

    /**
     * Names the part this thread, and every thread it starts, writes for.
     *
     * @param name Its name.
     */
    static void of(final String name) {
        PART.set(name);
    }

    /**
     * Returns a stream that writes whole lines, each under its part's name.
     *
     * @param log Where they go.
     * @return The stream.
     */
    static PrintStream over(final PrintStream log) {
        return new PrintStream(new PartLines(log), true, StandardCharsets.UTF_8);
    }

    @Override
    public void write(final int one) {
        final ByteArrayOutputStream line = begun.get();
        if (one != '\n') {
            line.write(one);
            return;
        }
        final String part = PART.get();
        final String text = line.toString(StandardCharsets.UTF_8);
        line.reset();
        log.println(part == null ? text : "[" + part + "] " + text);
    }
}
