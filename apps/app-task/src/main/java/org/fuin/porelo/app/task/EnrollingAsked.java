package org.fuin.porelo.app.task;

import java.util.Objects;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.gate.review.TaskParts;
import org.jspecify.annotations.Nullable;

/**
 * What enrolling a start's task reads.
 *
 * @param open The repository settled and the agents installed, open for the start.
 * @param container The task's container name.
 * @param workspace The task's workspace, or {@code null} for a task without a gate.
 * @param parts The parts the start records.
 * @param callerKey The key the start was given, or {@code null}.
 * @param readable The name the start gave the task for a person, or {@code null}.
 * @param callerKeyClaim The claim the start holds on its key, or {@code null}.
 * @param runPlace The place its run was given, or {@code null}.
 * @param workedOn The repository the task works on, or {@code null} before it is settled.
 */
record EnrollingAsked(
        AgentsOpen open,
        String container,
        @Nullable TaskWorkspace workspace,
        TaskParts parts,
        @Nullable String callerKey,
        @Nullable String readable,
        CallerKeyClaims.@Nullable Held callerKeyClaim,
        @Nullable RunPlace runPlace,
        org.fuin.porelo.core.project.@Nullable Repository workedOn) {

    /** Refuses a missing part. */
    EnrollingAsked {
        Objects.requireNonNull(open, "open");
        Objects.requireNonNull(container, "container");
        Objects.requireNonNull(parts, "parts");
    }
}
