package org.fuin.porelo.wire;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Puts a bound of memory before a program, so that one that takes too much fails by itself and
 * nothing else on the machine suffers.
 *
 * <p>The bound counts what one process writes to, not the addresses it reserves, and what the
 * program starts in turn has the same bound for itself. The program keeps the started process's id,
 * since {@code prlimit} is replaced by it in place.
 *
 * <p>macOS has no such bound, so a program runs without one there. Windows sets it on the running
 * process: a command made by {@link #toHold} is started and handed to {@link #held} at once.
 *
 * <p>What the daemon's service starts is also ended before the daemon where the whole machine runs
 * out of memory.
 */
public final class BoundedCommand {

    /** The program that sets the bound, as util-linux installs it. */
    public static final Path PRLIMIT = Path.of("/usr/bin/prlimit");

    /** The most bytes of memory of one adapter's process: 1 GiB. */
    public static final long ADAPTER = 1L << 30;

    /** The program that says which process the system ends first, as util-linux installs it. */
    private static final Path CHOOM = Path.of("/usr/bin/choom");

    /** What the daemon's service gives the daemon itself; no other process of Porelo has it. */
    private static final String DAEMON_SCORE = "100";

    /** Above the daemon's, so that a program it started is ended before it. */
    private static final String PROGRAM_SCORE = "200";

    /** This process's own score, or an empty word where it cannot be read. */
    private static final String OWN_SCORE = ownScore();

    private static final long MEBIBYTE = 1L << 20;

    private static final long GIBIBYTE = 1L << 30;

    private static final long MEGABYTE = 1_000_000L;

    private static final long GIGABYTE = 1_000 * MEGABYTE;

    /** The option of the bound, which is always the first. */
    private static final String DATA = "--data=";

    private static final Pattern BOUND = Pattern.compile(DATA + "\\d+");

    /** What ends the words before the bounded program. */
    private static final String END = "--";

    /**
     * A line of a program the system gave no more memory: only its beginning or its end tells,
     * since a name or a message in the middle of one can hold the same words.
     */
    private static final Pattern EXHAUSTED =
            Pattern.compile(
                    "(?:#\\s*)?(?:(?:exception in thread \"[^\"]*\" |exception: |uncaught exception while"
                            + " initializing isolate: |caused by: |fatal error: |fatal: |error: )?"
                            + "(?:java\\.lang\\.)?(?:outofmemoryerror|out of memory)\\b"
                            // A native image that cannot make its heap larger, before it aborts.
                            + "|fatal error: (?:[\\w.$]+: )?could not commit an (?:un)?aligned heap"
                            + " chunk\\b"
                            + "|there is insufficient memory for the java runtime).*"
                            + "|.*: cannot allocate memory");

    /** Where a line ends, also in an output whose lines were joined to be shown. */
    private static final Pattern LINES = Pattern.compile("\\R|; ");

    private BoundedCommand() {}

    private static String ownScore() {
        try {
            return Files.readString(Path.of("/proc/self/oom_score_adj")).strip();
        } catch (IOException ex) {
            return "";
        }
    }

    /**
     * Returns a command that runs under a bound of memory.
     *
     * <p>The program is found as a start without the bound finds it, on this process's {@code
     * PATH}. One that is not there is returned as it is, so its start fails in the words it always
     * did.
     *
     * @param bytes The most bytes of memory one process may take.
     * @param command The program and its arguments.
     * @return The command behind the bound, or the same one where it is bounded already.
     * @throws IOException If the program that sets the bound is missing: nothing runs without it.
     *     On Windows always, where no command carries a bound.
     */
    public static List<String> of(final long bytes, final List<String> command) throws IOException {
        return of(bytes, command, HostSystem.current());
    }

    /** Takes the system, for a test. */
    static List<String> of(final long bytes, final List<String> command, final HostSystem system)
            throws IOException {
        if (system == HostSystem.MACOS || isBounded(command)) {
            return command;
        }
        if (system == HostSystem.WINDOWS) {
            throw new IOException(
                    "no program runs without a bound of memory, and on Windows a command carries"
                            + " none");
        }
        final String program = found(command.getFirst());
        if (program == null) {
            return command;
        }
        if (!Files.isExecutable(PRLIMIT)) {
            throw new IOException(missing(PRLIMIT));
        }
        final List<String> bounded = prefix(PRLIMIT, bytes, List.of());
        bounded.add(program);
        bounded.addAll(command.subList(1, command.size()));
        return List.copyOf(bounded);
    }

    /**
     * Returns a command whose started process is handed to {@link #held} at once: bounded as {@link
     * #of(long, List)} does it, and on Windows unchanged, since the bound is set there.
     *
     * @param bytes The most bytes of memory one process may take.
     * @param command The program and its arguments.
     * @return The command to start.
     * @throws IOException If the program that sets the bound is missing.
     */
    public static List<String> toHold(final long bytes, final List<String> command)
            throws IOException {
        return HostSystem.current() == HostSystem.WINDOWS ? command : of(bytes, command);
    }

    /**
     * Holds a process just started to its bound of memory where its command carries none.
     *
     * @param bytes The most bytes of memory one process may take.
     * @param process The process of a command made by {@link #toHold}.
     * @return The same process.
     * @throws IOException If the bound cannot be set; the process is ended.
     */
    public static Process held(final long bytes, final Process process) throws IOException {
        return HostSystem.current() == HostSystem.WINDOWS
                ? held(bytes, process, WindowsCalls::brought)
                : process;
    }

    /** Gives the calls of Windows. */
    @FunctionalInterface
    interface Calls {
        WindowsCalls get() throws IOException;
    }

    /** Takes the calls, for a test. */
    static Process held(final long bytes, final Process process, final Calls calls)
            throws IOException {
        try {
            calls.get().hold(process, bytes);
            return process;
        } catch (IOException | RuntimeException ex) {
            process.destroyForcibly();
            throw ex;
        }
    }

    private static @Nullable String found(final String program) {
        if (program.indexOf('/') >= 0) {
            // A relative one is looked up from the program's own directory, which is not known
            // here.
            return !program.startsWith("/") || executable(Path.of(program)) ? program : null;
        }
        final String path = System.getenv("PATH");
        for (final String directory : (path == null ? "/usr/bin:/bin" : path).split(":")) {
            if (directory.startsWith("/") && executable(Path.of(directory, program))) {
                return Path.of(directory, program).toString();
            }
        }
        return null;
    }

    private static boolean executable(final Path file) {
        return Files.isRegularFile(file) && Files.isExecutable(file);
    }

    /**
     * Returns the words that stand before a bounded program: the one place they are spelled.
     *
     * @param prlimit The program that sets the bound.
     * @param bytes The most bytes of memory one process may take.
     * @param more Further options of that program, each one word.
     * @return The words, to be added to.
     */
    public static List<String> prefix(
            final Path prlimit, final long bytes, final List<String> more) {
        return prefix(prlimit, bytes, more, OWN_SCORE);
    }

    /** Takes this process's own score, for a test that is no daemon. */
    static List<String> prefix(
            final Path prlimit, final long bytes, final List<String> more, final String own) {
        final List<String> words = new ArrayList<>(List.of(prlimit.toString(), DATA + bytes));
        words.addAll(more);
        words.add(END);
        if (own.equals(DAEMON_SCORE) && Files.isExecutable(CHOOM)) {
            words.addAll(List.of(CHOOM.toString(), "-n", PROGRAM_SCORE, END));
        }
        return words;
    }

    /**
     * Returns whether a command runs under a bound already.
     *
     * @param command The program and its arguments.
     * @return Whether it does.
     */
    public static boolean isBounded(final List<String> command) {
        return programIn(command) > 0;
    }

    /**
     * Returns where a command names the program it is about, behind a bound or by itself.
     *
     * @param command The program and its arguments.
     * @return The index of the program among the words; 0 when it is not bounded.
     */
    public static int programIn(final List<String> command) {
        // By the option and not by the path, which a caller may hand in.
        if (command.size() < 2 || !BOUND.matcher(command.get(1)).matches()) {
            return 0;
        }
        final int bounded = after(command, 0);
        return bounded > 0 && command.get(bounded).equals(CHOOM.toString())
                ? after(command, bounded)
                : bounded;
    }

    /** Returns where the words behind the next end start, or 0 when there are none. */
    private static int after(final List<String> command, final int from) {
        final int end = command.subList(from, command.size()).indexOf(END);
        return end < 0 || from + end + 1 == command.size() ? 0 : from + end + 1;
    }

    /**
     * Returns the words for a program that is not run because its bound cannot be set.
     *
     * @param prlimit The program that sets the bound.
     * @return The words.
     */
    public static String missing(final Path prlimit) {
        return "no program runs without "
                + prlimit
                + ", which holds it to its memory: install util-linux";
    }

    /**
     * Returns whether a program that failed says that it got no more memory.
     *
     * @param said What it said.
     * @return Whether it does.
     */
    public static boolean exhausted(final String said) {
        return LINES.splitAsStream(said)
                .map(line -> line.strip().toLowerCase(Locale.ROOT))
                .anyMatch(line -> EXHAUSTED.matcher(line).matches());
    }

    /**
     * Returns the bound a command runs under.
     *
     * @param command The program and its arguments.
     * @return The most bytes of memory it may take, or 0 when it is not bounded.
     */
    public static long boundIn(final List<String> command) {
        return isBounded(command) ? Long.parseLong(command.get(1).substring(DATA.length())) : 0;
    }

    /**
     * Returns the words for a program that ended for want of memory.
     *
     * @param bytes The bound it met.
     * @return The words, to follow the program's name.
     */
    public static String reached(final long bytes) {
        return "reached its memory bound of " + size(bytes);
    }

    private static String size(final long bytes) {
        if (bytes % GIBIBYTE == 0) {
            return bytes / GIBIBYTE + " GiB";
        }
        if (bytes % MEBIBYTE == 0) {
            return bytes / MEBIBYTE + " MiB";
        }
        if (bytes % GIGABYTE == 0) {
            return bytes / GIGABYTE + " GB";
        }
        if (bytes % MEGABYTE == 0) {
            return bytes / MEGABYTE + " MB";
        }
        return bytes < MEBIBYTE ? bytes + " bytes" : bytes / MEBIBYTE + " MiB";
    }
}
