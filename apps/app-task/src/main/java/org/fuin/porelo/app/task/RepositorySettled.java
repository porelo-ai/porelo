package org.fuin.porelo.app.task;

import java.nio.file.Path;
import java.util.Objects;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;

/**
 * What settling a start's repository came to.
 *
 * @param request The request as it stands once the task's key was claimed, which may have renamed
 *     the task.
 * @param project The project.
 * @param projectFile The file it was read from.
 * @param repository The repository the task works on.
 */
record RepositorySettled(
        LaunchRequest request, Project project, Path projectFile, Repository repository) {

    /** Refuses a missing part. */
    RepositorySettled {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(project, "project");
        Objects.requireNonNull(projectFile, "projectFile");
        Objects.requireNonNull(repository, "repository");
    }
}
