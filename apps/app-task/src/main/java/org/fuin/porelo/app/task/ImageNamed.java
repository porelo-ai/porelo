package org.fuin.porelo.app.task;

import java.util.Objects;
import org.fuin.porelo.app.model.ImageChoice;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.jspecify.annotations.Nullable;

/**
 * What naming a start's task and its image came to.
 *
 * @param gated Whether the task has a gate for its pushes.
 * @param asDeclared The project as its file declares it.
 * @param settled The project with the repository's own settings added.
 * @param image The image the start settled on.
 * @param previewRefusal Why the image's mirror is refused, or {@code null}; a gated start goes on.
 * @param applied The settled project with the image applied: the one to start under.
 */
record ImageNamed(
        boolean gated,
        Project asDeclared,
        Project settled,
        ImageChoice image,
        @Nullable ProjectException previewRefusal,
        Project applied) {

    /** Refuses a missing part. */
    ImageNamed {
        Objects.requireNonNull(asDeclared, "asDeclared");
        Objects.requireNonNull(settled, "settled");
        Objects.requireNonNull(image, "image");
        Objects.requireNonNull(applied, "applied");
    }
}
