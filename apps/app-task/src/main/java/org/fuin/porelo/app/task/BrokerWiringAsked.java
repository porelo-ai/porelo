package org.fuin.porelo.app.task;

import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.app.base.Destination;
import org.fuin.porelo.core.project.Parameters;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.gate.review.TaskParts;
import org.jspecify.annotations.Nullable;

/**
 * What wiring a start's broker reads.
 *
 * @param project The project.
 * @param container The task's container name.
 * @param workspace The task's workspace, or {@code null} for a task without a gate.
 * @param selected The agent the start works with, or {@code null}.
 * @param projectOrigins What the project declared it may reach, by host.
 * @param parts The parts the start records.
 * @param values The values the task is started with, by name.
 * @param extras The credentials the task is given, by name.
 */
record BrokerWiringAsked(
        Project project,
        String container,
        @Nullable TaskWorkspace workspace,
        @Nullable InstalledAgent selected,
        Map<String, String> projectOrigins,
        TaskParts parts,
        Map<String, Parameters.Given> values,
        Map<String, Destination> extras) {

    /** Refuses a missing part. */
    BrokerWiringAsked {
        Objects.requireNonNull(project, "project");
        Objects.requireNonNull(container, "container");
        Objects.requireNonNull(projectOrigins, "projectOrigins");
        Objects.requireNonNull(parts, "parts");
        Objects.requireNonNull(values, "values");
        Objects.requireNonNull(extras, "extras");
    }
}
