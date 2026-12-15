package org.fuin.porelo.app.task;

import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.fuin.porelo.app.taskstate.TaskDone;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Done} asks.
 *
 * @param task The task declaring.
 * @param outcome How it ended, or {@code null} when the call sent none.
 * @param why Why, or {@code null} when the call sent none.
 */
public record DoneRequest(String task, TaskDone.@Nullable Outcome outcome, @Nullable String why) {

    private static final Set<String> FIELDS = Set.of("task", "outcome", "why");

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest Naming a field Done does not take, then the first field that is missing or
     *     of another type, or an outcome that is neither DONE nor BLOCKED.
     */
    public static DoneRequest from(final Map<String, Object> fields) {
        RequestFields.onlyKnown(fields, FIELDS);
        final String task = RequestFields.text(fields, "task");
        final String outcome =
                RequestFields.optionalOneOf(
                        fields,
                        "outcome",
                        Set.of(TaskDone.Outcome.DONE.name(), TaskDone.Outcome.BLOCKED.name()));
        return new DoneRequest(
                task,
                outcome == null ? null : TaskDone.Outcome.valueOf(outcome),
                RequestFields.optionalText(fields, "why"));
    }

    /**
     * Returns how the task ended.
     *
     * @return The outcome, DONE when the call sent none.
     */
    public TaskDone.Outcome outcomeOrDone() {
        return outcome == null ? TaskDone.Outcome.DONE : outcome;
    }

    /**
     * Returns why.
     *
     * @return The reason, "" when the call sent none.
     */
    public String reason() {
        return why == null ? "" : why;
    }
}
