package org.fuin.porelo.core.process;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * Gives what porelod starts the out-of-memory score an account's programs have.
 *
 * <p>{@code porelod.service} sets its own score below them, so the kernel spares porelod when the
 * person's memory bound is hit, and everything porelod starts inherits that score. A git or a
 * helper that kept it would be spared as porelod is. {@code choom} sets the score and then executes
 * the command in place, so the command keeps its PID, its streams and its arguments.
 */
public final class OomScore {

    /** The score {@code porelod.service} sets, and so the only one that is put back. */
    static final String DAEMON = "100";

    /** The score a program of an account has by default. */
    static final String ACCOUNT = "200";

    /** Sets the score; from util-linux, and nothing is put back where it is missing. */
    static final Path CHOOM = Path.of("/usr/bin/choom");

    private static final Path OWN = Path.of("/proc/self/oom_score_adj");

    private OomScore() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Prefixes a command so that it does not keep porelod's score.
     *
     * @param command The command.
     * @return The command, prefixed when this process has porelod's score, or unchanged.
     */
    public static List<String> putBack(final List<String> command) {
        return putBack(command, own(OWN), Files::isExecutable);
    }

    /**
     * As {@link #putBack(List)}, for the score and the machine given.
     *
     * @param command The command.
     * @param own This process's score.
     * @param executable Whether a path is an executable file - asked of {@link #CHOOM}.
     * @return The command, prefixed or unchanged.
     */
    static List<String> putBack(
            final List<String> command, final String own, final Predicate<Path> executable) {
        if (!DAEMON.equals(own) || !executable.test(CHOOM)) {
            return command;
        }
        final List<String> wrapped =
                new ArrayList<>(List.of(CHOOM.toString(), "-n", ACCOUNT, "--"));
        wrapped.addAll(command);
        return List.copyOf(wrapped);
    }

    /** This process's score, or "" where it cannot be read, which changes nothing. */
    static String own(final Path file) {
        try {
            return WorkerLimits.read(file).strip();
        } catch (final IOException ex) {
            return "";
        }
    }
}
