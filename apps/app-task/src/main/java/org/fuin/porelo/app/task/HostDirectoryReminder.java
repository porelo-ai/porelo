package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import java.util.List;
import java.util.Locale;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.cli.TerminalText;
import org.fuin.porelo.app.taskstate.HostDirectories;

/**
 * What a person is reminded of before a directory of a host is mounted into a task.
 *
 * @param directory The directory, as the person named it.
 * @param host The host it is on, as a person reads it.
 */
record HostDirectoryReminder(String directory, String host) {

    /** The option that accepts it where nobody is asked. */
    static final String ACCEPT = "--accept-reminder";

    /**
     * Shows the reminder and asks; only a yes accepts it.
     *
     * @param asker Who is asked.
     * @param err Where it is shown.
     * @return Whether it was accepted.
     */
    boolean accepted(final Offer.Asker asker, final PrintWriter err) {
        lines().forEach(err::println);
        err.flush();
        final String answer =
                asker.ask("Mount it at " + HostDirectories.MOUNT + " all the same? [y/N]");
        final String given = answer == null ? "" : answer.strip().toLowerCase(Locale.ROOT);
        return given.equals("y") || given.equals("yes");
    }

    /**
     * Says that it was not accepted, and how it is where nobody is asked.
     *
     * @return One line.
     */
    String unaccepted() {
        return String.join(" ", lines()) + " Add " + ACCEPT + " to accept this";
    }

    /**
     * Says that the person said no.
     *
     * @return One line.
     */
    String declined() {
        return "you did not accept that the task works in " + named();
    }

    private String named() {
        // Typed or pasted: a hidden character must not show another directory than is mounted.
        return TerminalText.line(directory) + " of " + TerminalText.line(host);
    }

    private List<String> lines() {
        return List.of(
                "Mounting " + named() + " into a task is potentially insecure.",
                "The task can read, change and delete everything in it.",
                "A program the task leaves there, a git hook for instance, runs as you when you use"
                        + " it.",
                "Porelo changes the directory's access list so that you and the task can both work"
                        + " there; its owner stays the same.");
    }
}
