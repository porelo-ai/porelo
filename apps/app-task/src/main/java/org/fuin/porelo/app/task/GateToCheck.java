package org.fuin.porelo.app.task;

import java.util.Objects;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.wire.TaskMode;

/**
 * What checking that a gated start's gate opened reads.
 *
 * @param project The project to start under.
 * @param gated Whether the task has a gate for its pushes.
 * @param opened Whether the workspace behind the gate is open.
 * @param mode How the task runs.
 */
record GateToCheck(Project project, boolean gated, boolean opened, TaskMode mode) {

    /** Refuses a missing part. */
    GateToCheck {
        Objects.requireNonNull(project, "project");
        Objects.requireNonNull(mode, "mode");
    }
}
