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
 * @param project The project's name.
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
     * @throws BadRequest Naming, in this order, a project that is missing or no string; a place of
     *     another shape, that sets none or several fields or one it cannot read; a task sent as no
     *     string, or none at a pull request; and a {@code role}, which the contract does not have.
     */
    public static ReviewOpenRequest from(final Map<String, Object> fields) {
        final String project = RequestFields.text(fields, "project");
        final ReviewOpen.Place place =
                RequestFields.object(fields, "place", ReviewOpenRequest::place);
        final String task = asking(place, RequestFields.optionalText(fields, "task"));
        // No member of the contract: the answer follows the task's recorded parts.
        RequestFields.gone(fields, "role");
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

    /** The asking task, which a pull request's open points need: its side and its held items. */
    private static @Nullable String asking(
            final ReviewOpen.Place place, final @Nullable String task) {
        if (!(place instanceof ReviewOpen.GatePush) && (task == null || task.isEmpty())) {
            throw new BadRequest("task");
        }
        return task;
    }

    /** The place a call names: exactly one field set, each of its type, else it is malformed. */
    private static ReviewOpen.Place place(final Map<String, Object> place) {
        final ReviewOpen.GatePush gatePush =
                RequestFields.optionalObject(place, "gatePush", ReviewOpenRequest::gatePush);
        final String pullRequest = RequestFields.optionalText(place, "pullRequest");
        final Boolean ownPullRequest = RequestFields.optionalFlag(place, "ownPullRequest");
        final int set =
                (gatePush == null ? 0 : 1)
                        + (pullRequest == null ? 0 : 1)
                        + (ownPullRequest == null ? 0 : 1);
        if (set != 1) {
            throw new BadRequest("place");
        }
        if (gatePush != null) {
            return gatePush;
        }
        if (pullRequest != null) {
            try {
                return new ReviewOpen.PullRequest(PullRequestRef.of(new URI(pullRequest)));
            } catch (URISyntaxException | IllegalArgumentException ex) {
                throw new BadRequest("place");
            }
        }
        if (Boolean.TRUE.equals(ownPullRequest)) {
            return new ReviewOpen.OwnPullRequest();
        }
        throw new BadRequest("place");
    }

    /** A push waiting at the gate, by its name and the repository it is in. */
    private static ReviewOpen.GatePush gatePush(final Map<String, Object> push) {
        final String name = RequestFields.text(push, "name");
        final String repository = RequestFields.optionalText(push, "repository");
        // Sent by a client, never read: held to its type alone.
        RequestFields.optionalText(push, "commit");
        if (name.isBlank()) {
            throw new BadRequest("gatePush");
        }
        return new ReviewOpen.GatePush(
                repository == null || repository.isBlank() ? null : repository, name);
    }
}
