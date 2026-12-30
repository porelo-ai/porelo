package org.fuin.porelo.wire.adapter;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.List;

/**
 * Ends a serving adapter once the program that started it is gone, however that one ended.
 *
 * <p>The starter holds the other end of the adapter's standard input for as long as it uses the
 * adapter, and writes nothing to it. The system closes that end with the starter, so the end of the
 * input is the sign, and it is still there when the starter went before anyone looked.
 */
public final class StarterWatch {

    /** How long the calls still at work and the telemetry have to end. */
    static final Duration GRACE = Duration.ofSeconds(5);

    /** How often what the adapter started is looked for again, 20 ms apart, until none is left. */
    private static final int LOOKS = 50;

    private static volatile boolean watching;

    private StarterWatch() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Watches this process's standard input when its arguments ask it to serve. Called first in an
     * adapter's own process, never in one it shares.
     *
     * @param arguments The adapter's command line arguments.
     */
    public static void begin(final String[] arguments) {
        if (List.of(arguments).contains("serve")) {
            watching = true;
            thread("porelo-starter-watch", () -> endWith(System.in));
        }
    }

    private static void endWith(final InputStream input) {
        try {
            final byte[] ignored = new byte[256];
            while (input.read(ignored) >= 0) {
                // Nothing is said to an adapter this way.
            }
        } catch (IOException ex) {
            // An input that cannot be read has no starter behind it either.
        }
        // Before anything that may block, so that nothing holds it up.
        thread("porelo-starter-watch-end", StarterWatch::endForGood);
        endStarted();
        // As a stop does: the hook closes the server and ends the telemetry.
        System.exit(0);
    }

    private static void endForGood() {
        try {
            Thread.sleep(GRACE.toMillis());
        } catch (InterruptedException ex) {
            // The process is to end either way.
        }
        endStarted();
        Runtime.getRuntime().halt(1);
    }

    /** Ends what an adapter in its own process started; a process it shares is left alone. */
    static void endStarted() {
        if (!watching) {
            return;
        }
        // Again after each that was found: a call at work may just have started another one.
        for (int look = 0; look < LOOKS; look++) {
            final List<ProcessHandle> started = ProcessHandle.current().descendants().toList();
            if (started.isEmpty()) {
                return;
            }
            started.forEach(ProcessHandle::destroyForcibly);
            try {
                Thread.sleep(20);
            } catch (InterruptedException ex) {
                return;
            }
        }
    }

    private static void thread(final String name, final Runnable work) {
        final Thread thread = new Thread(work, name);
        thread.setDaemon(true);
        thread.start();
    }
}
