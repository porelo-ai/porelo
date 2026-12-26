package org.fuin.porelo.core.process;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import org.fuin.porelo.core.config.RealAccount;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.wire.BoundedCommand;
import org.fuin.porelo.wire.HostSystem;

/**
 * Which programs Porelo holds to a bound of memory, to how much, and what git says when it meets
 * it.
 *
 * <p>Podman, conmon and pasta are not among them, since a container would inherit the bound.
 */
public final class BoundedPrograms {

    /**
     * The most bytes of memory of one git the daemon runs: the fetch of a repository as large as
     * the Linux kernel's takes 2.54 GB.
     */
    public static final long GIT = 3_000_000_000L;

    /** The most bytes of memory of one git that reads what a task pushed. */
    public static final long READING_GIT = 2_000_000_000L;

    /** The most bytes of memory of one of the short helpers. */
    public static final long HELPER = 1L << 30;

    /** Git's own options under a bound of memory: a large repository's packs are read in parts. */
    public static final List<String> FRUGAL =
            List.of(
                    "-c",
                    "pack.threads=2",
                    "-c",
                    "core.packedGitWindowSize=32m",
                    "-c",
                    "core.packedGitLimit=256m");

    private static final String GIT_NAME = "git";

    private static final Set<String> HELPERS =
            Set.of("ssh", "ssh-add", "ssh-keygen", "ssh-keyscan");

    /** The program that ends another one after a time, which stands before that one. */
    private static final String TIMEOUT = "timeout";

    /**
     * A line, in lower case, of a git or an ssh tool the system gave no more memory. Only git's own
     * form tells: a commit's subject or a file's name in an error can hold the same words.
     */
    private static final Pattern EXHAUSTED =
            Pattern.compile(
                    "(?:fatal|error): (?:(?:(?:in|de)flate: )?out of memory\\b.*"
                            + "|.*: cannot allocate memory)"
                            + "|x[a-z]+: out of memory \\(allocating .*");

    /** What stands before a line that another machine said, which is no word of this git's. */
    private static final String REMOTE = "remote:";

    /** The most bytes kept of what a program says as its error. */
    private static final int MOST_SAID = 64 * 1024;

    private static final long SAID_SECONDS = 2;

    private BoundedPrograms() {}

    /**
     * Returns the bound of one git the daemon runs here.
     *
     * @return The most bytes of memory it may take.
     */
    public static long git() {
        return git(person());
    }

    /**
     * Leaves half of what the person may use to their tasks, so that git is refused in words before
     * the kernel ends one of them.
     */
    static long git(final OptionalLong person) {
        return person.isPresent() ? Math.min(GIT, person.getAsLong() / 2) : GIT;
    }

    /** What the person may use on this machine, in bytes; empty where no bound is known. */
    private static OptionalLong person() {
        // Only Linux keeps such a bound where it is read.
        return HostSystem.current() != HostSystem.LINUX || RealAccount.refused()
                ? OptionalLong.empty()
                : PersonMemory.ofAccount(XdgPaths.current()).bound();
    }

    /**
     * Returns a command behind the bound its program has.
     *
     * @param command The program and its arguments.
     * @return The command behind its bound, or the same one where it is bounded already.
     * @throws IOException If the program that sets the bound is missing.
     * @throws IllegalArgumentException If its program has no bound: a start that names one must
     *     have it.
     */
    public static List<String> held(final List<String> command) throws IOException {
        if (bound(command) == 0 && !BoundedCommand.isBounded(command)) {
            throw new IllegalArgumentException(
                    "no bound of memory is set for " + command.getFirst());
        }
        return heldIfNamed(command, git());
    }

    /**
     * Returns a command behind the bound its program has, for a runner of any program.
     *
     * @param command The program and its arguments.
     * @return The command behind its bound, or the same one where its program has none or it is
     *     bounded already.
     * @throws IOException If the program that sets the bound is missing.
     */
    public static List<String> heldIfNamed(final List<String> command) throws IOException {
        return heldIfNamed(command, git());
    }

    /** Holds each git to a bound of its own, for a test that holds it to less. */
    static List<String> heldIfNamed(final List<String> command, final long git) throws IOException {
        final long bound = bound(command, git);
        if (bound == 0 || BoundedCommand.isBounded(command)) {
            return command;
        }
        return BoundedCommand.toHold(
                bound, isGit(name(command.getFirst())) ? frugal(command) : command);
    }

    /** Puts git's own options first, so that one of the same name in the command wins. */
    private static List<String> frugal(final List<String> command) {
        final List<String> words = new ArrayList<>();
        words.add(command.getFirst());
        words.addAll(FRUGAL);
        words.addAll(command.subList(1, command.size()));
        return words;
    }

    /**
     * Returns the bound of a command's program.
     *
     * @param command The program and its arguments, behind a bound or not.
     * @return The most bytes of memory it may take, or 0 when it has no bound.
     */
    public static long bound(final List<String> command) {
        return bound(command, git());
    }

    static long bound(final List<String> command, final long git) {
        final String program = program(command);
        if (isGit(program)) {
            return git;
        }
        return HELPERS.contains(program) ? HELPER : 0;
    }

    private static String program(final List<String> command) {
        final int at = BoundedCommand.programIn(command);
        final String program = name(command.get(at));
        // Its own first word is the time.
        return program.equals(TIMEOUT) && command.size() > at + 2
                ? name(command.get(at + 2))
                : program;
    }

    private static String name(final String path) {
        return name(path, HostSystem.current());
    }

    /** Takes the system, for a test: Windows parts a path otherwise and ends a program's name. */
    static String name(final String path, final HostSystem system) {
        if (system != HostSystem.WINDOWS) {
            return path.substring(path.lastIndexOf('/') + 1);
        }
        final String file =
                path.substring(Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1)
                        .toLowerCase(Locale.ROOT);
        return file.endsWith(".exe") ? file.substring(0, file.length() - 4) : file;
    }

    private static boolean isGit(final String program) {
        return program.equals(GIT_NAME);
    }

    /**
     * Returns whether a git that failed says that it got no more memory, itself or a git it
     * started.
     *
     * @param said What it said as its error.
     * @return Whether it does.
     */
    public static boolean exhausted(final String said) {
        return said.lines().anyMatch(BoundedPrograms::exhaustedIn);
    }

    /**
     * Returns whether a git that failed says that it got no more memory, where both ends of a fetch
     * run here under the bound, so that the word of either counts.
     *
     * @param said What it said as its error.
     * @return Whether it does.
     */
    public static boolean exhaustedAtEitherEnd(final String said) {
        return said.lines()
                .map(line -> line.startsWith(REMOTE) ? line.substring(REMOTE.length()) : line)
                .anyMatch(BoundedPrograms::exhaustedIn);
    }

    private static boolean exhaustedIn(final String line) {
        return EXHAUSTED.matcher(line.strip().toLowerCase(Locale.ROOT)).matches();
    }

    /**
     * Refuses a program that failed for want of memory.
     *
     * @param result How it ended.
     * @param git The bound a git had.
     * @return The same result, when it did not.
     * @throws CommandException When it did, naming the program and its bound.
     */
    static CommandResult judged(final CommandResult result, final long git) {
        final long bound = bound(result.command().arguments(), git);
        if (bound > 0 && !result.successful() && exhausted(result.standardError())) {
            throw CommandException.outOfMemory(result, bound);
        }
        return result;
    }

    /**
     * Reads what a program started without the runner says as its error, while it runs: it is only
     * judged, never shown.
     *
     * @param process The program, its error not redirected.
     * @return What tells whether it ran out of memory.
     */
    public static Said reading(final Process process) {
        final FutureTask<String> said = new FutureTask<>(() -> words(process));
        Thread.ofVirtual().start(said);
        return new Said(said);
    }

    private static String words(final Process process) throws IOException {
        try (InputStream error = process.getErrorStream()) {
            final byte[] start = error.readNBytes(MOST_SAID);
            error.transferTo(OutputStream.nullOutputStream());
            return new String(start, StandardCharsets.UTF_8);
        }
    }

    /** What a program started without the runner said as its error. */
    public static final class Said {

        private final FutureTask<String> words;

        private Said(final FutureTask<String> words) {
            this.words = words;
        }

        /**
         * Returns whether the program, which failed, ran out of memory.
         *
         * @return Whether it said so.
         * @throws InterruptedException When the wait for its words was interrupted.
         */
        public boolean outOfMemory() throws InterruptedException {
            try {
                return exhausted(words.get(SAID_SECONDS, TimeUnit.SECONDS));
            } catch (ExecutionException | TimeoutException ex) {
                return false;
            }
        }
    }
}
