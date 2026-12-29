package org.fuin.porelo.runtime;

import java.util.List;

/**
 * The virtual screen of a task with a view: how its X server is started in the container, and how a
 * view's bytes reach it.
 *
 * <p>Everything of it runs in the container as the agent's user, inside the task's profile: the
 * profile lets a program connect to a socket of its own kind only, so a server outside it is one no
 * program of the agent can open. The server opens no network port. Its picture is on a Unix socket
 * inside the container, which the host never opens by its path, since the agent could put another
 * there; the relay joins it from inside.
 */
public final class ViewScreen {

    /** The display every program of the task finds, set on the container itself. */
    public static final String DISPLAY = ":7";

    /** Where the screen keeps its socket and its logs, in the container. */
    static final String DIRECTORY = "/tmp/.porelo-view";

    /**
     * Starts the server, waits until it answers, sets its keyboard and starts the window manager.
     *
     * <p>What a stopped container left of an earlier one is cleared first. The layout {@code eu}
     * has the letters of most European keyboards: a letter the layout lacks is lost when it is the
     * first one typed. Without {@code -noreset} the server forgets it with its last client.
     */
    static final String START =
            String.join(
                    "\n",
                    "d=$1; n=${2#:}; DISPLAY=$2; export DISPLAY",
                    "for p in Xvnc openbox setxkbmap xdpyinfo; do",
                    "  command -v \"$p\" >/dev/null 2>&1 || { echo \"no $p in the image\" >&2; exit 3; }",
                    "done",
                    "xdpyinfo >/dev/null 2>&1 && exit 0",
                    "umask 077",
                    "rm -rf \"$d\" \"/tmp/.X$n-lock\" \"/tmp/.X11-unix/X$n\" && mkdir \"$d\" || exit 4", // not-a-citation
                    "setsid Xvnc \"$2\" -geometry 1280x800 -depth 24 -SecurityTypes None"
                            + " -rfbunixpath \"$d/rfb.sock\" -rfbunixmode 0600 -rfbport -1"
                            + " -nolisten tcp -nolisten local -noreset"
                            + " </dev/null >\"$d/server.log\" 2>&1 &",
                    "i=0",
                    "until xdpyinfo >/dev/null 2>&1; do",
                    "  i=$((i + 1))",
                    "  [ $i -le 100 ] || { tail -n 1 \"$d/server.log\" >&2; exit 5; }",
                    "  sleep 0.1",
                    "done",
                    "setxkbmap eu || exit 6",
                    "setsid openbox </dev/null >\"$d/windows.log\" 2>&1 &",
                    "exit 0");

    private ViewScreen() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns the command that starts the screen and ends once it answers.
     *
     * @return Program and arguments, for {@link
     *     org.fuin.porelo.runtime.container.TaskCommands#askAsRun}.
     */
    public static List<String> start() {
        return start(DIRECTORY);
    }

    /** As {@link #start()}, its files in a directory a test names. */
    static List<String> start(final String directory) {
        return List.of("sh", "-c", START, "porelo-view", directory, DISPLAY);
    }

    /**
     * Returns the command that joins its standard input and output to the screen's picture, and
     * ends when either side does.
     *
     * @return Program and arguments, for {@link
     *     org.fuin.porelo.runtime.container.TaskCommands#relay}.
     */
    public static List<String> relay() {
        return List.of(Containerfile.SOCAT, "-", "UNIX-CONNECT:" + DIRECTORY + "/rfb.sock");
    }
}
