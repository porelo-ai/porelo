package org.fuin.porelo.app.task;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.core.project.Parameters;
import org.jspecify.annotations.Nullable;

/**
 * What settling a start's values and branch came to.
 *
 * @param values The values the task is started with, by name.
 * @param trailers The trailers every commit carries, by name; none for a task without a gate.
 * @param forgeBranch The task's branch at the forge, or {@code null} for a task without a gate.
 */
record ValuesSettled(
        Map<String, Parameters.Given> values,
        Map<String, List<String>> trailers,
        @Nullable String forgeBranch) {

    /** Refuses a missing part. */
    ValuesSettled {
        Objects.requireNonNull(values, "values");
        Objects.requireNonNull(trailers, "trailers");
    }
}
