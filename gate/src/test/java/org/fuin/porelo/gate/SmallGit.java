package org.fuin.porelo.gate;

import java.time.Duration;
import java.util.List;
import org.fuin.porelo.core.process.ProcessCommandRunner;

/** A held git of little memory, for the tests of what reads through one. */
public final class SmallGit {

    private SmallGit() {}

    /** Returns a git held to so many bytes. */
    public static GitSubprocess within(final long memory) {
        return new BoundedGit(
                        new ProcessCommandRunner(),
                        new BoundedGit.Limit(
                                memory, Duration.ofMinutes(1), BoundedGit.Limit.PRLIMIT))
                .streaming();
    }

    /** Returns the words that start a git. */
    public static List<String> words(final GitSubprocess git) {
        return git.program();
    }

    /** Returns the word that holds a git to the memory one may take on a task's work. */
    public static String limit() {
        return "--data=" + BoundedGit.Limit.MEMORY;
    }
}
