package org.fuin.porelo.app.task;

import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.fuin.porelo.app.base.TaskDone;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Done} asks, read leniently: whether it is malformed is judged only after
 * the caller is known to be the task, by {@link #malformed}.
 *
 * @param task The task declaring; "" when the call sent no string.
 * @param outcome How it ended, or {@code null} when the call sent none or another value.
 * @param why Why, or {@code null} when the call sent none or no string.
 */
public record DoneRequest(String task, TaskDone.@Nullable Outcome outcome, @Nullable String why) {

    private static final Set<String> FIELDS = Set.of("task", "outcome", "why");

    /**
     * Reads a call; never refuses one.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static DoneRequest from(final Map<String, Object> fields) {
        final TaskDone.Outcome outcome =
                switch (RequestFields.text(fields, "outcome")) {
                    case "DONE" -> TaskDone.Outcome.DONE;
                    case "BLOCKED" -> TaskDone.Outcome.BLOCKED;
                    default -> null;
                };
        return new DoneRequest(
                RequestFields.text(fields, "task"),
                outcome,
                RequestFields.optionalText(fields, "why"));
    }

    /**
     * Names the call's first malformed field: one Done does not take, in the order sent, then an
     * outcome that is neither DONE nor BLOCKED, then a why that is no string.
     *
     * @param fields What the call carried.
     * @return The refusal, or {@code null} for a call that is well formed.
     */
    public static @Nullable BadRequest malformed(final Map<String, Object> fields) {
        for (final String name : fields.keySet()) {
            if (!FIELDS.contains(name)) {
                return new BadRequest(name);
            }
        }
        if (fields.get("outcome") != null && from(fields).outcome() == null) {
            return new BadRequest("outcome");
        }
        if (fields.get("why") != null && !(fields.get("why") instanceof String)) {
            return new BadRequest("why");
        }
        return null;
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
