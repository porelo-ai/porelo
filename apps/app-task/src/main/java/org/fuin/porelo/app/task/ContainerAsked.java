package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.app.base.Destination;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.runtime.ImageLayers;
import org.jspecify.annotations.Nullable;

/**
 * What certifying a start's task and creating its container reads.
 *
 * @param project The project.
 * @param repository The repository the task works on.
 * @param container The task's container name.
 * @param workspace The task's workspace, or {@code null} for a task without a gate.
 * @param selected The agent the start works with, or {@code null}.
 * @param request The request as it stands.
 * @param parts The parts the start records.
 * @param workedOn The repository the task works on, or {@code null} before it is settled.
 * @param verifiedAt The commit the project was verified at.
 * @param extras The credentials the task is given, by name.
 * @param layers The image layers.
 * @param wired What wiring the broker made; its environment is complete by now.
 * @param out Where the container's start says its lines.
 */
record ContainerAsked(
        Project project,
        Repository repository,
        String container,
        @Nullable TaskWorkspace workspace,
        @Nullable InstalledAgent selected,
        LaunchRequest request,
        TaskParts parts,
        @Nullable Repository workedOn,
        String verifiedAt,
        Map<String, Destination> extras,
        ImageLayers layers,
        BrokerWired wired,
        PrintWriter out) {

    /** Refuses a missing part. */
    ContainerAsked {
        Objects.requireNonNull(project, "project");
        Objects.requireNonNull(repository, "repository");
        Objects.requireNonNull(container, "container");
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(parts, "parts");
        Objects.requireNonNull(verifiedAt, "verifiedAt");
        Objects.requireNonNull(extras, "extras");
        Objects.requireNonNull(layers, "layers");
        Objects.requireNonNull(wired, "wired");
        Objects.requireNonNull(out, "out");
    }
}
