package org.fuin.porelo.app.task;

import java.util.Objects;
import org.fuin.porelo.app.model.ImageChoice;
import org.fuin.porelo.core.project.Project;

/**
 * What settling the task's image layers reads.
 *
 * @param project The project to start under, with the image applied.
 * @param image The image the start settled on.
 */
record LayersToSettle(Project project, ImageChoice image) {

    /** Refuses a missing part. */
    LayersToSettle {
        Objects.requireNonNull(project, "project");
        Objects.requireNonNull(image, "image");
    }
}
