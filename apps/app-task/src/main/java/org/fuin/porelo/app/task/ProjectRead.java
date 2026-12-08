package org.fuin.porelo.app.task;

import java.nio.file.Path;
import java.util.Objects;
import org.fuin.porelo.core.project.Project;

/**
 * What reading a start's project came to.
 *
 * @param request The request, with the task's name its container name gave and the clearance a
 *     built-in project takes.
 * @param project The project.
 * @param projectFile The file it was read from: the request's, or the organization's judged one.
 * @param verifiedAt The commit of the organization's judged file, or "" for one nobody follows.
 * @param task The task's name after the container it names was taken apart.
 */
record ProjectRead(
        LaunchRequest request, Project project, Path projectFile, String verifiedAt, String task) {

    /** Refuses a missing part. */
    ProjectRead {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(project, "project");
        Objects.requireNonNull(projectFile, "projectFile");
        Objects.requireNonNull(verifiedAt, "verifiedAt");
        Objects.requireNonNull(task, "task");
    }
}
