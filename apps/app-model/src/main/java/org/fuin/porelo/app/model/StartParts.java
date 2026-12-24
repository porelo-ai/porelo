package org.fuin.porelo.app.model;

import java.util.Objects;
import org.fuin.porelo.core.project.ToolRelease;
import org.fuin.porelo.gate.review.TaskParts;
import org.jspecify.annotations.Nullable;

/**
 * The parts and place a start took once they were checked, before anything is made.
 *
 * @param asked What the start named of the parts, each member named or absent: a start that brings
 *     a task back is held to its recorded parts by it.
 * @param parts The parts a new task records: the named ones, the rest by their default for the
 *     workspace.
 * @param place The place the start named, with the parts, or {@code null} where it named none: a
 *     task with a gate then works at its own gate push, one without has no place.
 * @param commit The commit the start named another task's waiting push at, whole, or {@code null}:
 *     the run's pinned head is held to it once the run began, so what is tried is what was read.
 */
public record StartParts(
        TaskParts.Asked asked, TaskParts parts, @Nullable RunPlace place, @Nullable String commit) {

    /**
     * Parts and a place that name no commit.
     *
     * @param asked What the start named of the parts.
     * @param parts The parts a new task records.
     * @param place The place the start named, or {@code null}.
     */
    public StartParts(
            final TaskParts.Asked asked, final TaskParts parts, final @Nullable RunPlace place) {
        this(asked, parts, place, null);
    }

    /** Refuses a missing part. */
    public StartParts {
        Objects.requireNonNull(asked, "asked");
        Objects.requireNonNull(parts, "parts");
    }

    /**
     * Returns these with other grants, in the parts and in the place that carries them.
     *
     * @param grants What the task may call of each service.
     * @return A copy.
     */
    public StartParts granted(final java.util.Map<String, ToolRelease> grants) {
        final TaskParts with = parts.granted(grants);
        return new StartParts(asked, with, place == null ? null : place.with(with), commit);
    }

    /**
     * Returns what a start naming no part and no place takes at its own work.
     *
     * @return It.
     */
    public static StartParts ownWork() {
        final TaskParts.Asked nothing = TaskParts.Asked.nothing();
        return new StartParts(nothing, nothing.atOwnWork(), null);
    }
}
