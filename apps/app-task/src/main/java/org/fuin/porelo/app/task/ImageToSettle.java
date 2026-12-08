package org.fuin.porelo.app.task;

import java.util.Objects;
import org.fuin.porelo.app.model.ImageChoice;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;
import org.jspecify.annotations.Nullable;

/**
 * What settling the image a fetch brought reads.
 *
 * @param opened Whether a workspace is open; only then did a fetch happen.
 * @param asDeclared The project as its file declares it.
 * @param settled The project with the repository's own settings added.
 * @param project The project to start under so far.
 * @param image The image settled on so far.
 * @param previewRefusal Why the image's mirror was refused, or {@code null}.
 * @param repository The repository the task works on.
 */
record ImageToSettle(
        boolean opened,
        Project asDeclared,
        Project settled,
        Project project,
        ImageChoice image,
        @Nullable ProjectException previewRefusal,
        Repository repository) {

    /** Refuses a missing part. */
    ImageToSettle {
        Objects.requireNonNull(asDeclared, "asDeclared");
        Objects.requireNonNull(settled, "settled");
        Objects.requireNonNull(project, "project");
        Objects.requireNonNull(image, "image");
        Objects.requireNonNull(repository, "repository");
    }
}
