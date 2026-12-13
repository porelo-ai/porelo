package org.fuin.porelo.app.task;

import java.util.List;

/**
 * One value a start hands its task's project, with where the client read it.
 *
 * @param values The values, in the order sent.
 * @param origin Where the client read them; {@code client} when the call named nothing.
 */
public record ParameterValue(List<String> values, String origin) {

    /** Copies the values. */
    public ParameterValue {
        values = List.copyOf(values);
    }
}
