package org.fuin.porelo.app.task;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.model.PackagesNeed;
import org.fuin.porelo.core.project.Parameters;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.gate.review.TaskParts;

/**
 * What settling a start's environment reads.
 *
 * @param agents The installed agents, open for the start.
 * @param project The project.
 * @param container The task's container name.
 * @param request The request as it stands.
 * @param parts The parts the start records.
 * @param readBy Which credential reads each tool repository.
 * @param values The values the task is started with, by name.
 * @param wired What wiring the broker made.
 */
record EnvironmentAsked(
        InstalledAgents agents,
        Project project,
        String container,
        LaunchRequest request,
        TaskParts parts,
        List<PackagesNeed.Resolved> readBy,
        Map<String, Parameters.Given> values,
        BrokerWired wired) {

    /** Refuses a missing part. */
    EnvironmentAsked {
        Objects.requireNonNull(agents, "agents");
        Objects.requireNonNull(project, "project");
        Objects.requireNonNull(container, "container");
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(parts, "parts");
        Objects.requireNonNull(readBy, "readBy");
        Objects.requireNonNull(values, "values");
        Objects.requireNonNull(wired, "wired");
    }
}
