package org.fuin.porelo.app.task;

import org.jspecify.annotations.Nullable;

/**
 * What Porelo settled about a start before its method ran, which no caller can send: set by the
 * admission of a task's start and handed to the start beside its request.
 *
 * @param nameNote The note that the name chosen first was held, or {@code null}.
 * @param unnamed Whether Porelo chose the task's name, so it is recorded as nobody's.
 */
public record StartTold(@Nullable String nameNote, boolean unnamed) {

    /** Nothing settled: the start's own request says it all. */
    public static final StartTold NOTHING = new StartTold(null, false);
}
