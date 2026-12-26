package org.fuin.porelo.app.task;

import java.util.List;
import java.util.Objects;
import org.fuin.porelo.agent.api.ContainerFile;
import org.fuin.porelo.app.certify.TaskCertification;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.jspecify.annotations.Nullable;

/**
 * What starting a task's helpers reads.
 *
 * @param project The project the task runs under.
 * @param repository The repository the task works on.
 * @param workspace The workspace behind the task's gate, or {@code null} for a task without one.
 * @param toolFiles The tool settings to place in the container.
 * @param issued The certificate the task was issued, or {@code null} for an uncertified task.
 * @param mcp The task's MCP endpoint, or {@code null} for none.
 * @param containers The port held for the helper that starts a build's containers, or zero for a
 *     task without one.
 * @param startsFromBranch Whether the workspace settled a branch to start from.
 */
record HelpersToStart(
        Project project,
        Repository repository,
        @Nullable TaskWorkspace workspace,
        List<ContainerFile> toolFiles,
        TaskCertification.@Nullable Issued issued,
        McpWiring.@Nullable Endpoint mcp,
        int containers,
        boolean startsFromBranch) {

    /** Refuses a missing part. */
    HelpersToStart {
        Objects.requireNonNull(project, "project");
        Objects.requireNonNull(repository, "repository");
        Objects.requireNonNull(toolFiles, "toolFiles");
    }
}
