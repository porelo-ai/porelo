package org.fuin.porelo.core.process;

import java.util.List;
import java.util.Map;

/**
 * What each helper of a task may take on the host, by its name in the task's record, at its first
 * start and at every resume alike.
 */
public final class HelperScope {

    /**
     * Ends the one process that took too much and not the whole helper, which is what systemd does
     * to a scope by default.
     */
    private static final String ONE_PROCESS = "OOMPolicy=continue";

    /** What a helper that is not listed by name may take, such as each source's own. */
    private static final List<String> DEFAULT =
            List.of("MemoryMax=1G", "TasksMax=256", ONE_PROCESS);

    /**
     * The gate with every git it starts, the MCP endpoint, and the task's resolver and proxy: the
     * agent can send each as much as it likes, so the daemon and the rest of the machine come
     * first.
     */
    private static final List<String> ASKED_BY_THE_AGENT =
            List.of("MemoryMax=1G", "TasksMax=256", "CPUWeight=50", ONE_PROCESS);

    /**
     * The server of a build's containers: each connection it carries is one podman with sixteen
     * threads and processes and about 11 MiB, and it carries 256 beside 64 calls.
     */
    private static final List<String> CONTAINERS =
            List.of("MemoryMax=4G", "TasksMax=6144", "CPUWeight=50", ONE_PROCESS);

    private static final Map<String, List<String>> BY_NAME =
            Map.of(
                    "gate", ASKED_BY_THE_AGENT,
                    "mcp", ASKED_BY_THE_AGENT,
                    "egress", ASKED_BY_THE_AGENT,
                    "containers", CONTAINERS);

    private HelperScope() {}

    /**
     * Returns the command that starts a task's helper in a session and a scope of its own, held to
     * its bounds.
     *
     * @param container The task's container name.
     * @param helper The helper's name in the task's record.
     * @param command The helper's command.
     * @return The command to start.
     */
    public static List<String> command(
            final String container, final String helper, final List<String> command) {
        return Scope.helper("porelo " + container + " " + helper, command, bounds(helper));
    }

    /**
     * Returns the bounds of a helper.
     *
     * @param helper Its name in the task's record.
     * @return Unit properties, each {@code Name=value}.
     */
    public static List<String> bounds(final String helper) {
        return BY_NAME.getOrDefault(helper, DEFAULT);
    }
}
