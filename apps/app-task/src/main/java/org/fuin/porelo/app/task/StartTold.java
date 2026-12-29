package org.fuin.porelo.app.task;

import org.jspecify.annotations.Nullable;

/**
 * What Porelo settled about a start before its method ran, which no caller can send: set by the
 * admission of a task's start and handed to the start beside its request.
 *
 * @param nameNote The note that the name chosen first was held, or {@code null}.
 * @param unnamed Whether Porelo chose the task's name, so it is recorded as nobody's.
 * @param again The task this start brings back and no other, or {@code null} for a start that takes
 *     the one of its name or makes it.
 */
public record StartTold(@Nullable String nameNote, boolean unnamed, @Nullable CheckedTask again) {

    /** Nothing settled: the start's own request says it all. */
    public static final StartTold NOTHING = new StartTold(null, false);

    /**
     * A start of no particular task.
     *
     * @param nameNote The note that the name chosen first was held, or {@code null}.
     * @param unnamed Whether Porelo chose the task's name.
     */
    public StartTold(final @Nullable String nameNote, final boolean unnamed) {
        this(nameNote, unnamed, null);
    }

    /**
     * A start that brings back one checked task, or nothing.
     *
     * @param again The task as it was checked.
     * @return It.
     */
    public static StartTold bringingBack(final CheckedTask again) {
        return new StartTold(null, false, again);
    }
}
