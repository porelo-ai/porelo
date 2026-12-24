package org.fuin.porelo.testing;

import java.util.List;
import org.fuin.porelo.core.process.Command;

/** Tells a runner that stands in for the machine's programs which commands ask git. */
public final class GitCalls {

    private GitCalls() {}

    /**
     * Returns whether a command runs git, by itself or held to a limit by {@code prlimit}.
     *
     * @param command The command.
     * @return Whether git is what it runs.
     */
    public static boolean isGit(final Command command) {
        return programOf(command).equals("git");
    }

    /**
     * Returns the program a command runs, by itself or held to a limit by {@code prlimit}.
     *
     * @param command The command.
     * @return The program's name.
     */
    public static String programOf(final Command command) {
        final List<String> words = command.arguments();
        final int end = words.indexOf("--");
        return command.program().endsWith("/prlimit") && end >= 0 && end + 1 < words.size()
                ? words.get(end + 1)
                : command.program();
    }
}
