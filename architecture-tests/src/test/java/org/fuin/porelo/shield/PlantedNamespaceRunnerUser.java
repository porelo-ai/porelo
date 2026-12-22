package org.fuin.porelo.shield;

import java.util.List;

/**
 * A shield class that builds a way into a task's network from a bare process id, as only {@link
 * TaskEntry} may; read only by {@code NamespaceRunnerUsersTest}.
 */
public final class PlantedNamespaceRunnerUser {

    private PlantedNamespaceRunnerUser() {}

    /**
     * Builds the way in without asking whether the run goes on.
     *
     * @param pid The process id.
     * @return The command.
     */
    public static List<String> enters(final long pid) {
        return NamespaceRunner.inNamespace(pid, List.of("echo", "marker"));
    }
}
