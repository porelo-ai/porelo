package org.fuin.porelo.app;

import java.nio.file.Path;
import java.util.Set;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;

/**
 * Whether the machine's git has its {@code subtree} command, which some distributions package apart
 * from git.
 */
final class GitSubtree {

    /** What {@code porelo doctor} reports this under. */
    static final String NAME = "git subtree";

    /** What to do where git does not have it. */
    static final String INSTALL =
            "install the package git-subtree; on Debian and Ubuntu it is part of the package git";

    /**
     * Git's exit codes for a command that printed its usage: 0 from git 2.56 on, 129 before. For a
     * command it does not have it is 1.
     */
    private static final Set<Integer> USAGE = Set.of(0, 129);

    private GitSubtree() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Asks the machine, through its runner.
     *
     * @param runner Runs git.
     * @return Whether git has the command; an answer that does not prove it counts as no.
     */
    static boolean installed(final CommandRunner runner) {
        final CommandResult result;
        try {
            // Not --help, which opens the manual; its words are translated, the command is not.
            // From / because the caller's folder may be a repository that stops git.
            result = runner.run(Command.of("git", "subtree", "-h").in(Path.of("/")));
        } catch (final RuntimeException ex) {
            return false;
        }
        return USAGE.contains(result.exitCode()) && result.standardOutput().contains("git subtree");
    }
}
