package org.fuin.porelo.app.gate;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.fuin.porelo.gate.review.Decision;
import org.fuin.porelo.gate.review.Task;

/**
 * What a call of {@code DecideItem} asks.
 *
 * @param task The task whose item is decided.
 * @param id The hold's id; "" when the call sent no string.
 * @param digest The digest the decider was shown; "" when the call sent no string.
 * @param decision The decision.
 */
public record DecideItemRequest(String task, String id, String digest, Decision decision) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest Naming, in this order, a task that is no task's name and a decision that
     *     is none of release, refuse, pass and dismiss.
     */
    public static DecideItemRequest from(final Map<String, Object> fields) {
        final String task = RequestFields.text(fields, "task");
        if (!task.matches(Task.NAME)) {
            throw new BadRequest("task");
        }
        final Decision decision;
        try {
            decision = HeldItemRows.decision(RequestFields.text(fields, "decision"));
        } catch (IllegalArgumentException ex) {
            throw new BadRequest("decision");
        }
        return new DecideItemRequest(
                task,
                RequestFields.text(fields, "id"),
                RequestFields.text(fields, "digest"),
                decision);
    }
}
