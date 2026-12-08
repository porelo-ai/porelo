package org.fuin.porelo.app.task;

import java.util.Objects;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;
import org.jspecify.annotations.Nullable;

/**
 * What opening a start's workspace reads.
 *
 * @param request The request as it stands.
 * @param project The project to start under, with its image applied.
 * @param settled The project with the repository's own settings added, which the branch's tree is
 *     scanned under.
 * @param repository The repository the task works on.
 * @param gated Whether the task has a gate for its pushes.
 * @param previewRefusal Why the image's mirror is refused, or {@code null}.
 */
record WorkspaceToOpen(
        LaunchRequest request,
        Project project,
        Project settled,
        Repository repository,
        boolean gated,
        @Nullable ProjectException previewRefusal) {

    /** Refuses a missing part. */
    WorkspaceToOpen {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(project, "project");
        Objects.requireNonNull(settled, "settled");
        Objects.requireNonNull(repository, "repository");
    }
}
