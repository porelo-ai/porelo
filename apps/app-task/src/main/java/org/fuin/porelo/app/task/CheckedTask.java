package org.fuin.porelo.app.task;

import java.io.UncheckedIOException;
import java.util.Objects;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.WorkTarget;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.gate.review.TaskParts;
import org.jspecify.annotations.Nullable;

/**
 * A task as a caller checked it before it is brought back: what was checked has to hold when it
 * starts, since another task may have taken its name in between.
 *
 * @param id The id Porelo recorded of its container; {@code null} is no task's and refuses.
 * @param securityClass Its class.
 * @param parts What it may do.
 */
public record CheckedTask(@Nullable String id, SecurityClass securityClass, TaskParts parts) {

    /** Refuses a missing class or missing parts. */
    public CheckedTask {
        Objects.requireNonNull(securityClass, "securityClass");
        Objects.requireNonNull(parts, "parts");
    }

    /**
     * Tells whether the task that has the name now is this one, unchanged.
     *
     * @param context The machine.
     * @param project The project in the class the start goes on with.
     * @param container The task's container, whose name is reserved.
     * @return Whether it is; a record that does not read is a change.
     */
    boolean stands(final PoreloContext context, final Project project, final String container) {
        try {
            return id != null
                    && id.equals(context.recordedId(container))
                    && securityClass == project.securityClass()
                    && securityClass == WorkTarget.recordedClass(context, container)
                    && parts.equals(RunPlace.recordedParts(context, container));
        } catch (final ProjectException | UncheckedIOException | IllegalStateException ex) {
            return false;
        }
    }
}
