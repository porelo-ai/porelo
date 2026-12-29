package org.fuin.porelo.app.gate;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.OnlineStart;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.app.model.TaskTarget;
import org.fuin.porelo.app.model.WorkTarget;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.core.process.LocalRepository;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.gate.review.PullRequestRef;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.TaskParts;
import org.jspecify.annotations.Nullable;

/**
 * Settles what {@code porelo review} starts from the checkout it is typed in: the pull request, and
 * whether a task that reviewed it before is run again.
 */
final class CheckoutReview {

    /** What a review may do where its changes of code wait for approval. */
    static final List<Right> GUARDED = List.of(Right.REPLY, Right.OPEN_THREADS, Right.PUSH);

    /** What a review may do whose comments go out at once: no change of code does. */
    static final List<Right> ONLINE = List.of(Right.REPLY, Right.OPEN_THREADS);

    private final Parts parts;

    CheckoutReview(final Parts parts) {
        this.parts = Objects.requireNonNull(parts, "parts");
    }

    /** What the choice reads of the machine. */
    interface Parts {

        /** The checkout's top folder, or {@code null} outside one. */
        @Nullable Path top(Path here);

        /** The branch the checkout stands on, or {@code null} when it stands on none. */
        @Nullable String branch(Path top);

        /**
         * The pull requests open from a branch at the checkout's central repository, at least one.
         *
         * @throws RunPlaceCheck.Refused When none is open or it cannot be read.
         */
        List<OpenPullRequests.Open> openFrom(Path top, String branch);

        /** The tasks started from the checkout. */
        List<TaskTarget.CheckoutTask> tasks(Path top);

        /** A task's recorded place, or {@code null} when it has none that reads. */
        @Nullable RunPlace place(String container);

        /** A task's recorded class, or {@code null} when none reads. */
        @Nullable SecurityClass securityClass(String container);

        /**
         * The class a task's record names, or {@code null} when it names none or does not read:
         * never guarded for want of one, as {@link #securityClass} answers.
         */
        @Nullable SecurityClass recordedClass(String container);

        /** The id Porelo recorded of a task's container, or {@code null} without one. */
        @Nullable String id(String container);

        /** Whether a task of {@code default} has a name already. */
        boolean taken(String task);

        static Parts of(final PoreloContext context) {
            return new Parts() {

                @Override
                public @Nullable Path top(final Path here) {
                    return LocalRepository.topLevel(context.runner(), here);
                }

                @Override
                public @Nullable String branch(final Path top) {
                    return TaskBase.branchOf(context.runner(), top);
                }

                @Override
                public List<OpenPullRequests.Open> openFrom(final Path top, final String branch) {
                    return RunPlaceCheck.of(context)
                            .everyOpenFrom(
                                    OpenPullRequests.of(context),
                                    OnlineStart.central(context.runner(), top),
                                    branch);
                }

                @Override
                public List<TaskTarget.CheckoutTask> tasks(final Path top) {
                    final List<TaskTarget.CheckoutTask> started =
                            TaskTarget.tasksOfCheckout(context, top);
                    return started == null ? List.of() : started;
                }

                @Override
                public @Nullable RunPlace place(final String container) {
                    try {
                        return RunPlace.recordedPlace(context, container);
                    } catch (RuntimeException ex) {
                        // Such a task is never run again as a review.
                        return null;
                    }
                }

                @Override
                public @Nullable SecurityClass securityClass(final String container) {
                    try {
                        final WorkTarget target = WorkTarget.recorded(context, container);
                        return target == null ? null : target.securityClass();
                    } catch (RuntimeException ex) {
                        // As a place that does not read.
                        return null;
                    }
                }

                @Override
                public @Nullable SecurityClass recordedClass(final String container) {
                    try {
                        return WorkTarget.recordedClass(context, container);
                    } catch (RuntimeException ex) {
                        // Not known, which refuses the review; never taken for guarded.
                        return null;
                    }
                }

                @Override
                public @Nullable String id(final String container) {
                    return context.recordedId(container);
                }

                @Override
                public boolean taken(final String task) {
                    return !(new TaskIdentities(context).lookup(task, DefaultProject.NAME)
                                    instanceof TaskIdentities.Refused refused
                            && refused.reason() == TaskIdentities.Reason.MISSING);
                }
            };
        }
    }

    /** Chooses one of several pull requests open from the checkout's branch. */
    @FunctionalInterface
    interface Choice {

        /**
         * Chooses.
         *
         * @param branch The branch.
         * @param open The pull requests, more than one, newest first.
         * @return The one chosen, or {@code null} when none was.
         */
        OpenPullRequests.@Nullable Open of(String branch, List<OpenPullRequests.Open> open);
    }

    /** A review that is not started. */
    static final class Refused extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final int exit;

        Refused(final int exit, final String said) {
            super(said, null, false, false);
            this.exit = exit;
        }

        int exit() {
            return exit;
        }
    }

    /**
     * Returns what is started.
     *
     * @param here Where the person stands.
     * @param address The pull request's address, or {@code null} for the one open from the
     *     checkout's branch.
     * @param online Whether the person asks for an online review.
     * @param agent The agent named, or {@code null}.
     * @param added What the person adds to the prompt, or {@code null}.
     * @param choice Asked where several are open from the checkout's branch.
     * @return The review.
     * @throws Refused When nothing can be started.
     */
    ReviewerStarts.Review chosen(
            final Path here,
            final @Nullable String address,
            final boolean online,
            final @Nullable String agent,
            final @Nullable String added,
            final Choice choice) {
        final Path top = parts.top(here);
        if (top == null) {
            throw new Refused(
                    64, "run it in a checkout of the repository the pull request belongs to");
        }
        final URI pullRequest = address == null ? open(top, choice) : named(address);
        final List<TaskTarget.CheckoutTask> before = reviewing(top, pullRequest);
        if (before.size() > 1) {
            throw new Refused(
                    64,
                    "several tasks of this checkout review "
                            + pullRequest
                            + ": "
                            + String.join(
                                    ", ",
                                    before.stream().map(TaskTarget.CheckoutTask::task).toList())
                            + "; remove all but one with 'porelo task remove'");
        }
        if (before.isEmpty()) {
            return new ReviewerStarts.Review(
                    free(pullRequest, Set.of()),
                    pullRequest.toString(),
                    online ? ONLINE : GUARDED,
                    online,
                    agent,
                    added);
        }
        final TaskTarget.CheckoutTask task = before.getFirst();
        if (online && parts.securityClass(task.container()) != SecurityClass.ONLINE) {
            throw new Refused(
                    64,
                    task.task()
                            + " reviews "
                            + pullRequest
                            + " as a guarded task, and a task keeps its class; leave --online out,"
                            + " or remove it with 'porelo task remove "
                            + task.task()
                            + "' first");
        }
        return new ReviewerStarts.Review(
                task.task(), recorded(task, pullRequest), null, false, agent, added);
    }

    /**
     * What makes two addresses one pull request: neither a port written out that its scheme has
     * anyway tells them apart, nor the case, as {@link RunPlaceCheck#within} compares it.
     */
    static String identity(final URI pullRequest) {
        final URI plain = pullRequest.normalize();
        return (plain.getScheme()
                        + "://"
                        + plain.getHost()
                        + ":"
                        + RunPlaceCheck.port(plain)
                        + plain.getRawPath())
                .toLowerCase(Locale.ROOT);
    }

    /** A task's pull request as its start wrote it, which every later run of it names again. */
    private String recorded(final TaskTarget.CheckoutTask task, final URI pullRequest) {
        final RunPlace place = parts.place(task.container());
        return place == null || place.pullRequest() == null
                ? pullRequest.toString()
                : place.pullRequest();
    }

    /** The tasks of a checkout that review a pull request, the running ones first. */
    private List<TaskTarget.CheckoutTask> reviewing(final Path top, final URI pullRequest) {
        return parts.tasks(top).stream().filter(each -> reviews(each, pullRequest)).toList();
    }

    /**
     * The tasks of a checkout known to review a pull request, the running ones first; one whose
     * class nothing says is among them.
     */
    List<BranchReviews.Reviewer> reviewers(final Path top, final URI pullRequest) {
        return parts.tasks(top).stream()
                .map(each -> reviewer(each, pullRequest))
                .filter(Objects::nonNull)
                .toList();
    }

    /** What a task known to review a pull request recorded, or {@code null} for any other task. */
    BranchReviews.@Nullable Reviewer reviewer(
            final TaskTarget.CheckoutTask task, final URI pullRequest) {
        // First, so a task that takes this one's place while its records are read has another id.
        final String id = parts.id(task.container());
        final RunPlace place = parts.place(task.container());
        final String address = place == null ? null : place.pullRequest();
        if (place == null || address == null || !same(address, pullRequest)) {
            return null;
        }
        final SecurityClass recorded = parts.recordedClass(task.container());
        final boolean itsRights =
                recorded == null
                        ? place.parts().equals(partsOf(ONLINE))
                                || place.parts().equals(partsOf(GUARDED))
                        : place.parts().equals(partsOf(rightsIn(recorded)));
        return itsRights
                ? new BranchReviews.Reviewer(task, id, address, recorded, place.parts())
                : null;
    }

    private URI open(final Path top, final Choice choice) {
        final String branch = parts.branch(top);
        if (branch == null || branch.isEmpty()) {
            throw new Refused(
                    64, "your checkout stands on no branch; name the pull request's address");
        }
        final List<OpenPullRequests.Open> open;
        try {
            open = parts.openFrom(top, branch);
        } catch (RunPlaceCheck.Refused ex) {
            throw new Refused(
                    ex.refusal().typed() ? 64 : 69,
                    ex.refusal().error() + ": " + ex.refusal().said());
        }
        final OpenPullRequests.Open one =
                open.size() == 1 ? open.getFirst() : choice.of(branch, open);
        if (one == null) {
            throw new Refused(64, "name the one to review; run 'porelo review <address>'");
        }
        return one.ref().url().normalize();
    }

    private static URI named(final String address) {
        try {
            return PullRequestRef.of(new URI(address)).url().normalize();
        } catch (URISyntaxException | IllegalArgumentException ex) {
            // Never repeated: what was typed may hold a token.
            throw new Refused(
                    64,
                    "a pull request's https address is needed, without a user or a query, such as"
                            + " https://forge.example.org/owner/repository/pull/7");
        }
    }

    /**
     * Whether a task is one a review started at this pull request: another's work it reads, with
     * the rights of its class and nothing beside them.
     */
    private boolean reviews(final TaskTarget.CheckoutTask task, final URI pullRequest) {
        final RunPlace place = parts.place(task.container());
        if (place == null
                || place.pullRequest() == null
                || !same(place.pullRequest(), pullRequest)) {
            return false;
        }
        final SecurityClass recorded = parts.securityClass(task.container());
        if (recorded == null) {
            return false;
        }
        return place.parts().equals(partsOf(rightsIn(recorded)));
    }

    private static boolean same(final String recorded, final URI pullRequest) {
        return identity(URI.create(recorded)).equals(identity(pullRequest));
    }

    /** What a new review of a class may do. */
    static List<Right> rightsIn(final SecurityClass securityClass) {
        return securityClass == SecurityClass.ONLINE ? ONLINE : GUARDED;
    }

    private static TaskParts partsOf(final List<Right> rights) {
        return TaskParts.anothersWork(Set.copyOf(rights));
    }

    /**
     * The name of a new review: by the pull request's number, the next one that is free.
     *
     * @param pullRequest The pull request.
     * @param given Names given to reviews that are being made and may have no task yet.
     */
    String free(final URI pullRequest, final Set<String> given) {
        final String path = pullRequest.getPath();
        final String wanted = "review-" + path.substring(path.lastIndexOf('/') + 1);
        String name = wanted;
        for (int next = 2; given.contains(name) || parts.taken(name); next++) {
            name = wanted + "-" + next;
        }
        return name;
    }
}
