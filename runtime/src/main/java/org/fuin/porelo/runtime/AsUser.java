package org.fuin.porelo.runtime;

import java.util.ArrayList;
import java.util.List;

/**
 * Runs a command as one of a container's two users where every command starts as its root: the
 * agent's command becomes one that gives up root first. What it leaves is what {@code podman exec
 * --user agent} gives: the agent's user, groups and home, no capability and no way to gain one.
 *
 * <p>Three things differ. {@link #NOTHING_OF_THE_TASKS} is gone for the command too, a home the
 * caller set gives way to the user's own, and a terminal made for the exec belongs to root.
 */
final class AsUser {

    /**
     * What the short step as root is given last, so that neither its shell nor its loader reads a
     * file the task wrote. Only for the agent: root's own commands start as they always do.
     */
    static final List<String> NOTHING_OF_THE_TASKS =
            List.of(
                    "--env", "LD_PRELOAD=",
                    "--env", "LD_LIBRARY_PATH=",
                    "--env", "LD_AUDIT=",
                    "--env", "LD_DEBUG=",
                    "--env", "LD_PROFILE=",
                    "--env", "GCONV_PATH=",
                    "--env", "LOCPATH=",
                    "--env", "BASH_ENV=",
                    "--env", "ENV=");

    /**
     * Gives up root and becomes the command, whose words it is handed one by one. Until then it
     * runs the shell's own words alone, and {@code setpriv} by its path, only where the file is
     * root's. 125 says that the command was not started, as podman says it.
     */
    private static final String SCRIPT =
            String.join(
                    "\n",
                    // First, since bash takes functions of these names from its environment.
                    "unset -f read echo [",
                    "unset LD_PRELOAD LD_LIBRARY_PATH LD_AUDIT LD_DEBUG LD_PROFILE GCONV_PATH"
                            + " LOCPATH BASH_ENV ENV",
                    "user=$1; shift",
                    "no() { echo \"porelo: $1\" >&2; exit 125; }",
                    "found=",
                    "while IFS=: read -r name _ _ _ _ home _; do",
                    "    [ \"$name\" != \"$user\" ] || { found=$home; break; }",
                    "done </etc/passwd",
                    "[ -n \"$found\" ] || no \"no user $user in the container\"",
                    "for drop in /usr/bin/setpriv /bin/setpriv /usr/sbin/setpriv /sbin/setpriv; do",
                    "    [ ! -x \"$drop\" ] || break",
                    "done",
                    "[ -x \"$drop\" ] || no 'no setpriv in the container'",
                    "[ -O \"$drop\" ] || no \"$drop is not root's\"",
                    "export HOME=\"$found\"",
                    "exec \"$drop\" --reuid=\"$user\" --regid=\"$user\" --init-groups"
                            + " --inh-caps=-all --ambient-caps=-all --no-new-privs -- \"$@\"");

    private AsUser() {}

    /**
     * Returns the command the container's root runs.
     *
     * @param user {@link Podman#AGENT_USER} or {@link Podman#ROOT_USER}.
     * @param command The program and its arguments.
     * @return The command itself for root, and one that becomes it as the agent for the agent.
     * @throws IllegalArgumentException For any other user.
     */
    static List<String> of(final String user, final List<String> command) {
        if (Podman.ROOT_USER.equals(user)) {
            return List.copyOf(command);
        }
        if (!Podman.AGENT_USER.equals(user)) {
            throw new IllegalArgumentException("a task's container has no user '" + user + "'");
        }
        final List<String> all = new ArrayList<>(List.of("/bin/sh", "-c", SCRIPT, "sh", user));
        all.addAll(command);
        return List.copyOf(all);
    }
}
