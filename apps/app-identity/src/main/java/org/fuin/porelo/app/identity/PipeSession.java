package org.fuin.porelo.app.identity;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.KeePassXcPrograms;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.OfferedPipe;
import org.fuin.porelo.core.process.ToTheEnd;
import org.fuin.porelo.core.process.WindowsConsole;
import org.jspecify.annotations.Nullable;

/**
 * The session of Windows, which has neither a shell nor pipes a program inherits as files. This
 * process asks for the password itself and holds it for the seconds of its calls, and offers the
 * key on a named pipe: the key is made only once the program that opened the pipe is the {@code
 * keepassxc-cli} started for it.
 *
 * @param password Reads the master password without showing it; {@code null} for none in time.
 * @param pipes Makes a pipe that offers up to some number of bytes once.
 * @param starts Starts a program; a test's own runs a stand-in.
 */
record PipeSession(Password password, Pipes pipes, Starts starts) implements KeePassXcSession {

    /** Asks the person. */
    @FunctionalInterface
    interface Password {
        char @Nullable [] read(String prompt, Duration limit) throws IOException;
    }

    /** Makes a pipe. */
    @FunctionalInterface
    interface Pipes {
        Pipe open(int room) throws IOException;
    }

    /** Starts a program. */
    @FunctionalInterface
    interface Starts {
        Process start(Command command) throws IOException;
    }

    /** A pipe that offers some bytes once. */
    interface Pipe extends AutoCloseable {

        /** Returns the name a program opens it by. */
        String name();

        /** Returns the process that opened it; 0 while none has. */
        long opener() throws IOException;

        /** Gives the bytes and closes it. */
        void give(byte[] bytes) throws IOException;

        @Override
        void close() throws IOException;
    }

    /** The real one. */
    static PipeSession real() {
        return new PipeSession(
                (prompt, limit) -> {
                    final ConsoleTerminal terminal = new ConsoleTerminal();
                    terminal.say(prompt);
                    final char @Nullable [] typed = WindowsConsole.hidden(limit);
                    terminal.say(System.lineSeparator());
                    return typed;
                },
                room -> new Offered(OfferedPipe.open(room)),
                command ->
                        KeePassXcPrograms.builder(command)
                                .redirectError(ProcessBuilder.Redirect.INHERIT)
                                .start());
    }

    /** The pipe Windows itself keeps. */
    private record Offered(OfferedPipe pipe) implements Pipe {

        @Override
        public String name() {
            return pipe.name();
        }

        @Override
        public long opener() throws IOException {
            return pipe.opener();
        }

        @Override
        public void give(final byte[] bytes) throws IOException {
            pipe.give(bytes);
        }

        @Override
        public void close() throws IOException {
            pipe.close();
        }
    }

    /** More than a key or the settings take. */
    private static final int ROOM = 16 * 1024;

    /** How long one call of {@code keepassxc-cli} may take: opening a database takes seconds. */
    static final Duration CALL = Duration.ofSeconds(120);

    private static final long LOOK_MILLIS = 20;

    /** How a call ends that was ended here. */
    private static final String ENDED = "124";

    /** How a call ends whose pipe failed. */
    private static final String REFUSED = "1";

    @Override
    public Map<String, String> run(
            final AccountContext context,
            final KeePassXcPrograms programs,
            final NewKey key,
            final String database,
            final String entry,
            final Duration typing)
            throws IdentityChange.Refused {
        final Map<String, String> ended = new LinkedHashMap<>();
        final char @Nullable [] typed;
        try {
            typed = password.read("Enter password to unlock " + database + ": ", typing);
        } catch (IOException ex) {
            throw KeePassXcTerminal.none(String.valueOf(ex.getMessage()));
        }
        if (typed == null) {
            ended.put(TYPED, "1");
            return ended;
        }
        final byte[] line = line(typed);
        final Calls calls = new Calls(context, programs, line, context.limits().machines(CALL));
        try {
            ended.put(ADD, calls.plain("add", "-q", database, entry));
            if (!"0".equals(ended.get(ADD))) {
                return ended;
            }
            try {
                ended.put(KEY, calls.attached(database, entry, KeePassXcKey.KEY_ATTACHMENT, key));
            } catch (IdentityChange.Refused ex) {
                // No key was made for it, so the entry goes again.
                throw STAYS.equals(calls.removed(database, entry))
                        ? ex.goingOn(
                                "The entry made for the key is still in KeePassXC without one; "
                                        + KeePassXcKey.removal(
                                                STAYS, String.valueOf(AnswerText.printable(entry))))
                        : ex;
            }
            if ("0".equals(ended.get(KEY))) {
                ended.put(
                        SETTINGS,
                        calls.attached(
                                database,
                                entry,
                                KeePassXcKey.SETTINGS_ATTACHMENT,
                                KeePassXcKey::settings));
            }
            if (!"0".equals(ended.get(SETTINGS))) {
                ended.put(REMOVED, calls.removed(database, entry));
            }
            return ended;
        } catch (IOException ex) {
            // Nothing more can be started; what ran is said.
            return ended;
        } finally {
            Arrays.fill(line, (byte) 0);
        }
    }

    /** The password as the line {@code keepassxc-cli} reads; the letters are cleared. */
    private static byte[] line(final char[] typed) {
        final ByteBuffer encoded = StandardCharsets.UTF_8.encode(CharBuffer.wrap(typed));
        Arrays.fill(typed, (char) 0);
        final byte[] line = new byte[encoded.remaining() + 1];
        encoded.get(line, 0, line.length - 1);
        line[line.length - 1] = '\n';
        Arrays.fill(encoded.array(), (byte) 0);
        return line;
    }

    /** The calls of one session, each given the password on its standard input. */
    private final class Calls {

        private final AccountContext context;

        private final KeePassXcPrograms programs;

        private final byte[] line;

        private final Duration limit;

        Calls(
                final AccountContext context,
                final KeePassXcPrograms programs,
                final byte[] line,
                final Duration limit) {
            this.context = context;
            this.programs = programs;
            this.line = line;
            this.limit = limit;
        }

        /**
         * Starts a call and gives it the password. One that does not take it within the limit is
         * ended: a password longer than the pipe is given only as far as it is read.
         */
        private Process started(final long since, final String... arguments) throws IOException {
            final Process process = starts.start(programs.call(context, programs.cli(), arguments));
            final Thread giving =
                    Thread.ofPlatform()
                            .daemon()
                            .name("keepassxc-password")
                            .start(() -> give(process));
            try {
                if (giving.join(Duration.ofNanos(Math.max(left(since), 0)))) {
                    return process;
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            process.destroyForcibly();
            // Its end closes the pipe; the letters are cleared only once nobody reads them here.
            ToTheEnd.of(
                    RuntimeException.class,
                    () -> {
                        joined(giving);
                        return Boolean.TRUE;
                    });
            return process;
        }

        private void give(final Process process) {
            try (OutputStream input = process.getOutputStream()) {
                input.write(line);
            } catch (IOException ex) {
                // It ended before it read the password; its exit says why.
            }
        }

        private static void joined(final Thread giving) {
            try {
                giving.join();
            } catch (InterruptedException ex) {
                // Nobody interrupts the thread this runs on.
                throw new IllegalStateException(ex);
            }
        }

        private long left(final long since) {
            return limit.toNanos() - (System.nanoTime() - since);
        }

        /** Waits for its end, within the limit counted from {@code since}. */
        private String exit(final Process process, final long since) {
            try {
                final long left = left(since);
                // One ended here for its time ends with no exit of its own.
                if (left > 0 && process.waitFor(left, TimeUnit.NANOSECONDS)) {
                    return Integer.toString(process.exitValue());
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            process.destroyForcibly();
            return ENDED;
        }

        String plain(final String... arguments) throws IOException {
            final long since = System.nanoTime();
            return exit(started(since, arguments), since);
        }

        String attached(
                final String database,
                final String entry,
                final String attachment,
                final NewKey bytes)
                throws IdentityChange.Refused {
            final long since = System.nanoTime();
            try (Pipe pipe = pipes.open(ROOM)) {
                final Process process =
                        started(
                                since,
                                "attachment-import",
                                "-q",
                                database,
                                entry,
                                attachment,
                                pipe.name());
                try {
                    if (!opened(pipe, process, since)) {
                        return ENDED;
                    }
                    final byte[] given = bytes.bytes();
                    try {
                        pipe.give(given);
                    } finally {
                        Arrays.fill(given, (byte) 0);
                    }
                    return exit(process, since);
                } finally {
                    ended(process);
                }
            } catch (IOException ex) {
                // Never a file instead: the entry goes again.
                return REFUSED;
            }
        }

        /** Waits until the started program, and no other, has opened the pipe. */
        private boolean opened(final Pipe pipe, final Process process, final long since)
                throws IOException {
            while (System.nanoTime() - since < limit.toNanos()) {
                final long opener = pipe.opener();
                if (opener != 0) {
                    return opener == process.pid();
                }
                try {
                    if (process.waitFor(LOOK_MILLIS, TimeUnit.MILLISECONDS)) {
                        return false;
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            return false;
        }

        /** Ends a call and waits for that, so that no two of them write the database at once. */
        private void ended(final Process process) {
            process.destroyForcibly();
            ToTheEnd.of(RuntimeException.class, () -> exit(process, System.nanoTime()));
        }

        /**
         * Takes the entry out again and returns what was said of it. An interrupt neither ends the
         * removal nor keeps it from starting; it stands again afterwards.
         */
        String removed(final String database, final String entry) {
            return ToTheEnd.of(RuntimeException.class, () -> removedNow(database, entry));
        }

        private String removedNow(final String database, final String entry) {
            final long since = System.nanoTime();
            try {
                final Process process = started(since, "rm", database, entry);
                // One short line: it fits in the pipe, so it can be read once the program has
                // ended.
                return "0".equals(exit(process, since))
                        ? new String(
                                        process.getInputStream().readAllBytes(),
                                        StandardCharsets.UTF_8)
                                .strip()
                        : STAYS;
            } catch (IOException ex) {
                return STAYS;
            }
        }
    }
}
