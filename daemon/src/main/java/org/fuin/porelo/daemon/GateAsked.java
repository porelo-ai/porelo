package org.fuin.porelo.daemon;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.regex.Pattern;
import org.fuin.porelo.app.gate.ReviewOpen;
import org.fuin.porelo.contracts.daemon.common.GatePush;
import org.fuin.porelo.contracts.daemon.common.Place;
import org.fuin.porelo.contracts.daemon.gate.DecideItemRequest;
import org.fuin.porelo.contracts.daemon.gate.EditItemRequest;
import org.fuin.porelo.contracts.daemon.gate.HeldItemFileRequest;
import org.fuin.porelo.contracts.daemon.gate.HeldItemsRequest;
import org.fuin.porelo.contracts.daemon.gate.ReviewOpenRequest;
import org.fuin.porelo.contracts.daemon.gate.ReviewPageRequest;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.gate.review.Decision;
import org.fuin.porelo.gate.review.PullRequestRef;
import org.fuin.porelo.gate.review.Task;
import org.jspecify.annotations.Nullable;

/**
 * What the gate's calls ask beyond the shape the contract gives them: the values it leaves to the
 * daemon, each refused as {@link InvalidParameter} naming its member before anything is read.
 */
final class GateAsked {

    /** A full commit id, as a page takes its base. */
    private static final Pattern FULL_COMMIT = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");

    private GateAsked() {}

    /**
     * A text that names nothing when it is empty.
     *
     * @param text What the call sent, or {@code null} when it sent none.
     * @return It, or {@code null} for none and for "".
     */
    static @Nullable String named(final @Nullable String text) {
        return text == null || text.isEmpty() ? null : text;
    }

    /**
     * A line of a comment's anchor.
     *
     * @param line The line as sent.
     * @param member The member it was sent as.
     * @return The line, whatever file it lies in.
     * @throws InvalidParameter For a number no line has.
     */
    static int line(final long line, final String member) {
        if (line != (int) line) {
            throw new InvalidParameter(member);
        }
        return (int) line;
    }

    /**
     * One page of a review.
     *
     * @param request The call.
     * @param part Which part is paged.
     * @param base The base the pages are of, or {@code null} for the whole history.
     */
    record Page(ReviewPageRequest request, ReviewPages.Part part, @Nullable String base) {}

    /**
     * Reads which page a call asks for. Its base and switch are the ones Review read with, never a
     * default resolved again, whatever has moved since.
     *
     * @param call The call.
     * @return The page.
     * @throws InvalidParameter Naming, in this order, a part not paged, a position that is absent
     *     or a text, a base that is neither "" nor a full commit, then any other member.
     */
    static Page page(final Call<ReviewPageRequest> call) {
        final ReviewPages.Part part = ReviewPages.Part.of(call.text("part"));
        if (!call.sent().contains("from") || call.text("from") != null) {
            throw new InvalidParameter("from");
        }
        final String against = call.text("against");
        if (against != null && !against.isEmpty() && !FULL_COMMIT.matcher(against).matches()) {
            throw new InvalidParameter("against");
        }
        final ReviewPageRequest request = call.request();
        // A review's parts are counted as ints; a position beyond one is no page's, whatever waits.
        if (request.from() != (int) request.from()) {
            throw new InvalidParameter("from");
        }
        return new Page(request, part, named(request.against()));
    }

    /**
     * Reads whose held items a call lists.
     *
     * @param call The call.
     * @return The request, its task a task's name, "" or none.
     * @throws InvalidParameter Naming a task that is no task's name before a malformed cursor.
     */
    static HeldItemsRequest held(final Call<HeldItemsRequest> call) {
        final String task = call.text("task");
        if (task != null && !task.isEmpty()) {
            taskName(task);
        }
        return call.request();
    }

    /**
     * Reads which held item's file a call asks for.
     *
     * @param call The call.
     * @return The request, its task a task's name.
     * @throws InvalidParameter Naming a task that is no task's name before any other member.
     */
    static HeldItemFileRequest file(final Call<HeldItemFileRequest> call) {
        final String task = call.text("task");
        if (task != null) {
            taskName(task);
        }
        return call.request();
    }

    /**
     * Reads which held item a call decides.
     *
     * @param call The call.
     * @return The request, its task a task's name.
     * @throws InvalidParameter Naming a task that is no task's name before any other member.
     */
    static DecideItemRequest decided(final Call<DecideItemRequest> call) {
        final String task = call.text("task");
        if (task != null) {
            taskName(task);
        }
        return call.request();
    }

    /**
     * Reads which held item's text a call changes.
     *
     * @param call The call.
     * @return The request, its task a task's name.
     * @throws InvalidParameter Naming a task that is no task's name before any other member.
     */
    static EditItemRequest edited(final Call<EditItemRequest> call) {
        final String task = call.text("task");
        if (task != null) {
            taskName(task);
        }
        return call.request();
    }

    /**
     * The decision a call makes.
     *
     * @param request The call.
     * @return It, as the held items know it.
     */
    static Decision decision(final DecideItemRequest request) {
        return switch (request.decision()) {
            case RELEASE -> Decision.RELEASE;
            case REFUSE -> Decision.REFUSE;
            case PASS -> Decision.PASS;
            case DISMISS -> Decision.DISMISS;
        };
    }

    /**
     * What is asked to be open.
     *
     * @param project The project's name.
     * @param place The place asked about.
     * @param task The task that asks, or {@code null} when the call named none.
     */
    record Open(String project, ReviewOpen.Place place, @Nullable String task) {}

    /**
     * Reads which place a call asks about.
     *
     * @param call The call.
     * @return The place and who asks.
     * @throws InvalidParameter Naming a malformed member, {@code place} for any fault inside the
     *     place, for one that names none or several or one that cannot be read; {@code task} when a
     *     pull request is asked about by none; and {@code role}, which the contract does not have.
     */
    static Open open(final Call<ReviewOpenRequest> call) {
        final ReviewOpenRequest request;
        try {
            request = call.request();
        } catch (InvalidParameter bad) {
            throw bad.parameter().startsWith("place.") ? new InvalidParameter("place") : bad;
        }
        final ReviewOpen.Place place = place(request.place());
        final String task = named(request.task());
        // A pull request's open points need the asking task: its side and its held items.
        if (task == null && !(place instanceof ReviewOpen.GatePush)) {
            throw new InvalidParameter("task");
        }
        // The answer follows the task's recorded parts, never a side the caller names.
        if (call.sent().contains("role")) {
            throw new InvalidParameter("role");
        }
        return new Open(request.project(), place, task);
    }

    /** The place a call names: exactly one member set, else it is malformed. */
    private static ReviewOpen.Place place(final Place place) {
        final GatePush gatePush = place.gatePush();
        final String pullRequest = place.pullRequest();
        final Boolean ownPullRequest = place.ownPullRequest();
        final int set =
                (gatePush == null ? 0 : 1)
                        + (pullRequest == null ? 0 : 1)
                        + (ownPullRequest == null ? 0 : 1);
        if (set != 1) {
            throw new InvalidParameter("place");
        }
        if (gatePush != null) {
            return gatePush(gatePush);
        }
        if (pullRequest != null) {
            try {
                return new ReviewOpen.PullRequest(PullRequestRef.of(new URI(pullRequest)));
            } catch (URISyntaxException | IllegalArgumentException ex) {
                throw new InvalidParameter("place");
            }
        }
        if (Boolean.TRUE.equals(ownPullRequest)) {
            return new ReviewOpen.OwnPullRequest();
        }
        throw new InvalidParameter("place");
    }

    /** A push waiting at the gate; the commit a client may send beside it is never read. */
    private static ReviewOpen.GatePush gatePush(final GatePush push) {
        if (push.name().isBlank()) {
            throw new InvalidParameter("place");
        }
        final String repository = push.repository();
        return new ReviewOpen.GatePush(
                repository == null || repository.isBlank() ? null : repository, push.name());
    }

    private static void taskName(final String task) {
        if (!task.matches(Task.NAME)) {
            throw new InvalidParameter("task");
        }
    }
}
