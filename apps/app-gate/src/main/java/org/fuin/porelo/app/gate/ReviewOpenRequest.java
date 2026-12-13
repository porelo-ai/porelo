package org.fuin.porelo.app.gate;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.fuin.porelo.gate.review.PullRequestRef;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code ReviewOpen} asks.
 *
 * @param project The project's name; "" when the call sent no string.
 * @param place The place asked about.
 * @param task The asking task as sent, "" included, or {@code null} when the call sent none.
 */
public record ReviewOpenRequest(String project, Place place, @Nullable String task) {

    /**
     * The place a call names, exactly one of the contract's fields set: a record of its own so the
     * request's components follow the contract's named type, which the gate's own place does not.
     *
     * @param named The place.
     */
    public record Place(ReviewOpen.Place named) {}

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest Naming, in this order, a place that sets none or several fields or one it
     *     cannot read; a task sent as no string, or none at a pull request; and a {@code role},
     *     which the method no longer takes.
     */
    public static ReviewOpenRequest from(final Map<String, Object> fields) {
        final ReviewOpen.Place place = place(fields.get("place"));
        final String task = RequestFields.textOrNothing(fields, "task");
        // A pull request's open points are its asking task's: its side and its held items.
        if (!(place instanceof ReviewOpen.GatePush) && (task == null || task.isEmpty())) {
            throw new BadRequest("task");
        }
        final String project = RequestFields.text(fields, "project");
        if (fields.containsKey("role")) {
            // No member of the contract any more: the answer follows the task's recorded parts.
            throw new BadRequest("role");
        }
        return new ReviewOpenRequest(project, new Place(place), task);
    }

    /**
     * Returns the task that asks.
     *
     * @return Its name, or {@code null} when the call named none, as an empty one names none.
     */
    public @Nullable String asking() {
        return task == null || task.isEmpty() ? null : task;
    }

    /** The place a call names: exactly one field set, else {@code place} is malformed. */
    private static ReviewOpen.Place place(final @Nullable Object value) {
        if (!(value instanceof Map<?, ?> place)) {
            throw new BadRequest("place");
        }
        final Object gatePush = place.get("gatePush");
        final Object pullRequest = place.get("pullRequest");
        final Object ownPullRequest = place.get("ownPullRequest");
        final int set =
                (gatePush == null ? 0 : 1)
                        + (pullRequest == null ? 0 : 1)
                        + (ownPullRequest == null ? 0 : 1);
        if (set != 1) {
            throw new BadRequest("place");
        }
        if (gatePush instanceof Map<?, ?> push) {
            final Object repository = push.get("repository");
            if (!(push.get("name") instanceof String name)
                    || name.isBlank()
                    || (repository != null && !(repository instanceof String))) {
                throw new BadRequest("place");
            }
            final String named = (String) repository;
            return new ReviewOpen.GatePush(named == null || named.isBlank() ? null : named, name);
        }
        if (pullRequest instanceof String address) {
            try {
                return new ReviewOpen.PullRequest(PullRequestRef.of(new URI(address)));
            } catch (URISyntaxException | IllegalArgumentException ex) {
                throw new BadRequest("place");
            }
        }
        if (Boolean.TRUE.equals(ownPullRequest)) {
            return new ReviewOpen.OwnPullRequest();
        }
        throw new BadRequest("place");
    }
}
