package org.fuin.porelo.app.gate;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import org.fuin.porelo.app.account.GitCredentialNames;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.OnlineStart;
import org.fuin.porelo.app.model.TaskTarget;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.core.project.ServiceInstance;
import org.fuin.porelo.gate.review.ForgeInstance;
import org.fuin.porelo.gate.review.PlaceUnreadable;
import org.fuin.porelo.gate.review.PullRequestRef;
import org.fuin.porelo.gate.review.PullRequestState;
import org.fuin.porelo.gate.review.ReviewNeed;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.wire.Sidecar;
import org.jspecify.annotations.Nullable;

/**
 * What a window shows of a checkout's reviews and starts from there: the pull requests open from a
 * branch, each with the task that reviews it, and the review of the one a person chose. Settles
 * only; it makes no task.
 *
 * <p>One instance serves a daemon: it knows the reviews that are being started, so two calls at
 * once for one pull request never make two tasks.
 */
public final class BranchReviews {

    /** What a review may do whose changes of code wait for approval. */
    public static final List<Right> RIGHTS = CheckoutReview.GUARDED;

    private static final String UNREADABLE_CHECKOUT = "its repository's address cannot be read: ";

    private final CheckoutReview.Parts parts;

    private final CheckoutReview reviews;

    private final Forge forge;

    private final Predicate<TaskTarget.CheckoutTask> working;

    /** The reviews being started, by checkout and pull request, each with its task's name. */
    private final Map<Key, String> starting = new HashMap<>();

    /**
     * Constructor.
     *
     * @param parts What is read of the checkout and its tasks.
     * @param forge What is read of the forge and of a task's record.
     * @param working Whether a task's agent works now, so a second start of it is refused.
     */
    BranchReviews(
            final CheckoutReview.Parts parts,
            final Forge forge,
            final Predicate<TaskTarget.CheckoutTask> working) {
        this.parts = Objects.requireNonNull(parts, "parts");
        this.reviews = new CheckoutReview(parts);
        this.forge = Objects.requireNonNull(forge, "forge");
        this.working = Objects.requireNonNull(working, "working");
    }

    /**
     * Returns this machine's.
     *
     * @param context The machine.
     * @param working Whether a task's agent works now, so a second start of it is refused.
     * @return It.
     */
    public static BranchReviews of(
            final PoreloContext context, final Predicate<TaskTarget.CheckoutTask> working) {
        return new BranchReviews(CheckoutReview.Parts.of(context), Forge.of(context), working);
    }

    /** What is read of the forge and of a task's record. */
    interface Forge {

        /**
         * The address of a checkout's own repository.
         *
         * @throws ProjectException When it does not read.
         */
        String central(Path top);

        /**
         * A repository's address at its forge's web origin, told from records alone: no credential
         * is lent.
         *
         * @throws RunPlaceCheck.Refused When nothing tells it.
         */
        URI web(String central);

        /**
         * One page of the pull requests open from a branch.
         *
         * @throws RunPlaceCheck.Refused When the forge is not known or nothing reads it.
         * @throws VaultShut When the credential for it lies in a shut vault.
         */
        OpenPullRequests.Page page(String central, String branch, @Nullable String cursor)
                throws PlaceUnreadable, OpenPullRequests.CursorRefused;

        /**
         * Whether a pull request is open.
         *
         * @throws RunPlaceCheck.Refused As {@link #page}.
         * @throws VaultShut As {@link #page}.
         */
        PullRequestState state(PullRequestRef pullRequest) throws PlaceUnreadable;

        /** When a task was made, or the epoch when its record does not say. */
        Instant made(String container);

        static Forge of(final PoreloContext context) {
            final RunPlaceCheck.Forges forges = open(RunPlaceCheck.Forges.of(context));
            return new Forge() {

                @Override
                public String central(final Path top) {
                    return OnlineStart.central(context.runner(), top);
                }

                @Override
                public URI web(final String central) {
                    return new RunPlaceCheck(context, forges, RunPlaceCheck.PullRequestStarts.NONE)
                            .web(central, null);
                }

                @Override
                public OpenPullRequests.Page page(
                        final String central, final String branch, final @Nullable String cursor)
                        throws PlaceUnreadable, OpenPullRequests.CursorRefused {
                    return new RunPlaceCheck(context, forges, RunPlaceCheck.PullRequestStarts.NONE)
                            .pageOpenFrom(OpenPullRequests.of(context), central, branch, cursor);
                }

                @Override
                public PullRequestState state(final PullRequestRef pullRequest)
                        throws PlaceUnreadable {
                    final ForgeInstance instance =
                            RunPlaceCheck.forge(
                                    forges, pullRequest.url(), pullRequest.forge(), null);
                    return AdapterForgeReview.of(context, instance.adapter())
                            .facts(
                                    pullRequest,
                                    MachineTaskRights.lend(
                                            context,
                                            instance.need(pullRequest.url(), "read", null)))
                            .state();
                }

                @Override
                public Instant made(final String container) {
                    try {
                        // Written once, when the container is made.
                        return Files.getLastModifiedTime(
                                        context.paths()
                                                .tasks()
                                                .taskRecord(container)
                                                .resolve(Sidecar.RECORDED_ID))
                                .toInstant();
                    } catch (final IOException ex) {
                        return Instant.EPOCH;
                    }
                }
            };
        }

        /** The machine's forges, a shut vault told apart from a missing credential. */
        private static RunPlaceCheck.Forges open(final RunPlaceCheck.Forges machine) {
            return new RunPlaceCheck.Forges() {

                @Override
                public Optional<ForgeInstance> of(
                        final URI url, final @Nullable ServiceInstance named)
                        throws PlaceUnreadable {
                    return machine.of(url, named);
                }

                @Override
                public boolean installed(final String adapter) {
                    return machine.installed(adapter);
                }

                @Override
                public Optional<Boolean> holds(final ReviewNeed need) throws PlaceUnreadable {
                    final Optional<Boolean> held = machine.holds(need);
                    if (held.isEmpty()) {
                        throw new VaultShut();
                    }
                    return held;
                }
            };
        }
    }

    /** A credential answers, and the vault that holds its secret is shut. */
    static final class VaultShut extends RuntimeException {

        private static final long serialVersionUID = 1L;

        VaultShut() {
            super("the vault is shut", null, false, false);
        }
    }

    /**
     * One pull request open from the branch.
     *
     * @param number Its number.
     * @param url Its address.
     * @param title Its title, empty when the forge gives none.
     * @param target The branch it goes into, or {@code null} when the forge does not say.
     * @param task The task of the checkout that reviews it, or {@code null}.
     * @param working Whether that task's agent works now.
     */
    public record Row(
            long number,
            String url,
            String title,
            @Nullable String target,
            @Nullable String task,
            boolean working) {}

    /**
     * One page of them.
     *
     * @param rows Newest first; empty where the forge's page holds only others.
     * @param cursor Where the next page starts, or {@code null} after the last.
     */
    public record Page(List<Row> rows, @Nullable String cursor) {}

    /**
     * A pull request of a checkout's own repository.
     *
     * @param top The checkout's top folder.
     * @param pullRequest Its address, as given.
     */
    public record At(Path top, URI pullRequest) {}

    /** One pull request of one checkout, however its address is written. */
    private record Key(Path top, String pullRequest) {

        static Key of(final At at) {
            return new Key(at.top(), CheckoutReview.identity(at.pullRequest()));
        }
    }

    /** The review of a pull request that is being started, until it is closed. */
    public final class Starting implements AutoCloseable {

        private final At at;

        private final String task;

        private final TaskTarget.@Nullable CheckoutTask again;

        private Starting(
                final At at, final String task, final TaskTarget.@Nullable CheckoutTask again) {
            this.at = at;
            this.task = task;
            this.again = again;
        }

        /**
         * Returns the task's name.
         *
         * @return It.
         */
        public String task() {
            return task;
        }

        /**
         * Returns the task that is run again.
         *
         * @return It, or {@code null} for a new one.
         */
        public TaskTarget.@Nullable CheckoutTask again() {
            return again;
        }

        /**
         * Returns the pull request's address the start names.
         *
         * @return It: as given, or as the task that is run again recorded it.
         */
        public String pullRequest() {
            return again == null
                    ? at.pullRequest().toString()
                    : reviews.recorded(again, at.pullRequest());
        }

        /**
         * Whether the task that is run again is an online one, whose comments go out at once.
         *
         * @return It.
         */
        public boolean online() {
            return again != null && parts.securityClass(again.container()) == SecurityClass.ONLINE;
        }

        /** Lets the next start of this pull request in. */
        @Override
        public void close() {
            synchronized (starting) {
                starting.remove(Key.of(at), task);
            }
        }
    }

    /**
     * Reads one page of the pull requests open from a branch of a checkout's own repository.
     *
     * @param checkout A folder of the checkout.
     * @param branch The branch.
     * @param cursor Where the page starts, or {@code null} for the first.
     * @return The page.
     * @throws RunPlaceCheck.Refused By the name the contract gives it.
     */
    public Page find(final Path checkout, final String branch, final @Nullable String cursor) {
        final Path top = top(checkout);
        final String central = central(top);
        final OpenPullRequests.Page page;
        try {
            page = forge.page(central, branch, cursor);
        } catch (final PlaceUnreadable ex) {
            throw unreadable(ex, host(central), central);
        } catch (final RunPlaceCheck.Refused ex) {
            throw named(ex, host(central));
        } catch (final VaultShut ex) {
            throw vaultLocked();
        } catch (final OpenPullRequests.CursorRefused ex) {
            throw refused(
                    "PageCursorRefused",
                    Map.of(),
                    "the forge's list does not go on from there; read it from its first page"
                            + " again");
        }
        if (page.open().isEmpty()) {
            return new Page(List.of(), page.cursor());
        }
        final List<TaskTarget.CheckoutTask> tasks = parts.tasks(top);
        final List<Row> rows = new ArrayList<>();
        for (final OpenPullRequests.Open each : page.open()) {
            rows.add(row(top, each, tasks));
        }
        return new Page(List.copyOf(rows), page.cursor());
    }

    private Row row(
            final Path top,
            final OpenPullRequests.Open open,
            final List<TaskTarget.CheckoutTask> tasks) {
        final URI url = open.ref().url().normalize();
        final String begun;
        synchronized (starting) {
            begun = starting.get(Key.of(new At(top, url)));
        }
        String task = begun;
        if (begun == null) {
            final List<TaskTarget.CheckoutTask> reviewing =
                    tasks.stream().filter(each -> reviews.reviews(each, url)).toList();
            final Optional<TaskTarget.CheckoutTask> works =
                    reviewing.stream().filter(this::works).findFirst();
            if (works.isPresent()) {
                return row(open, url, works.get().task(), true);
            }
            task =
                    reviewing.stream()
                            .max(Comparator.comparing(each -> forge.made(each.container())))
                            .map(TaskTarget.CheckoutTask::task)
                            .orElse(null);
        }
        return row(open, url, task, begun != null);
    }

    private static Row row(
            final OpenPullRequests.Open open,
            final URI url,
            final @Nullable String task,
            final boolean works) {
        return new Row(open.number(), url.toString(), open.title(), open.target(), task, works);
    }

    private boolean works(final TaskTarget.CheckoutTask task) {
        return task.running() && working.test(task);
    }

    /**
     * Settles which pull request of which checkout is meant; the forge is not asked.
     *
     * @param checkout A folder of the checkout.
     * @param url The pull request's address.
     * @return Both.
     * @throws RunPlaceCheck.Refused By the name the contract gives it.
     */
    public At at(final Path checkout, final String url) {
        final PullRequestRef ref;
        try {
            ref = PullRequestRef.of(new URI(url));
        } catch (final URISyntaxException | IllegalArgumentException ex) {
            // Never repeated: what was sent may hold a token.
            throw new RunPlaceCheck.Refused(
                    RunPlaceCheck.Refusal.invalid(
                            "url", "a pull request's https address is needed"));
        }
        final Path top = top(checkout);
        // Compared before any credential is lent for an address the caller chose, and with the web
        // address the pull requests are listed at: an ssh one names another port.
        final String central = central(top);
        final URI web;
        try {
            web = forge.web(central);
        } catch (final RunPlaceCheck.Refused ex) {
            throw named(ex, host(central));
        }
        if (!RunPlaceCheck.within(web.toString(), ref)) {
            throw new RunPlaceCheck.Refused(
                    RunPlaceCheck.unreadable(
                            PlaceUnreadable.Reason.NOT_IN_PROJECT,
                            ref.url() + " is not one of this checkout's repository"));
        }
        return new At(top, ref.url().normalize());
    }

    /**
     * Settles the review of a pull request and keeps every other start of it out until the answer
     * is closed.
     *
     * @param at The pull request, as {@link #at} settled it.
     * @return The review.
     * @throws RunPlaceCheck.Refused By the name the contract gives it; nothing is kept out then.
     */
    public Starting start(final At at) {
        final Starting begun = begin(at);
        boolean settled = false;
        try {
            requireOpen(at.pullRequest());
            settled = true;
            return begun;
        } finally {
            if (!settled) {
                begun.close();
            }
        }
    }

    private Starting begin(final At at) {
        synchronized (starting) {
            final String begun = starting.get(Key.of(at));
            if (begun != null) {
                throw working(begun);
            }
            final List<TaskTarget.CheckoutTask> before =
                    reviews.reviewing(at.top(), at.pullRequest());
            if (before.size() > 1) {
                final List<String> names =
                        before.stream().map(TaskTarget.CheckoutTask::task).toList();
                throw refused(
                        "SeveralReviews",
                        Map.of("url", at.pullRequest().toString(), "tasks", names),
                        "several tasks of this checkout review it: "
                                + String.join(", ", names)
                                + "; remove all but one");
            }
            final TaskTarget.CheckoutTask again = before.isEmpty() ? null : before.getFirst();
            if (again != null && works(again)) {
                throw working(again.task());
            }
            final String task =
                    again != null
                            ? again.task()
                            : reviews.free(at.pullRequest(), Set.copyOf(starting.values()));
            starting.put(Key.of(at), task);
            return new Starting(at, task, again);
        }
    }

    private static RunPlaceCheck.Refused working(final String task) {
        return refused(
                "ReviewWorking",
                Map.of("task", task),
                task + " reviews it right now; wait until it is done, or stop it");
    }

    /** Refuses a pull request there is nothing left to review of. */
    private void requireOpen(final URI pullRequest) {
        final PullRequestRef ref = PullRequestRef.of(pullRequest);
        final PullRequestState state;
        try {
            state = forge.state(ref);
        } catch (final PlaceUnreadable ex) {
            throw unreadable(ex, ref.forge(), pullRequest.toString());
        } catch (final RunPlaceCheck.Refused ex) {
            throw named(ex, ref.forge());
        } catch (final VaultShut ex) {
            throw vaultLocked();
        }
        if (state != PullRequestState.OPEN) {
            throw refused(
                    "PullRequestEnded",
                    Map.of("url", pullRequest.toString()),
                    "the pull request is "
                            + (state == PullRequestState.MERGED ? "merged" : "closed")
                            + " by now, so there is nothing left to review");
        }
    }

    private Path top(final Path checkout) {
        final Path top = parts.top(checkout);
        if (top == null) {
            throw refused(
                    "NotACheckout",
                    Map.of("checkout", checkout.toString()),
                    checkout + " is in no git checkout");
        }
        return top;
    }

    /** The checkout's own repository, at a host. */
    private String central(final Path top) {
        final String central;
        try {
            central = forge.central(top);
        } catch (final ProjectException ex) {
            throw new RunPlaceCheck.Refused(
                    RunPlaceCheck.unreadable(
                            PlaceUnreadable.Reason.NOT_IN_PROJECT,
                            UNREADABLE_CHECKOUT + ex.getMessage()));
        }
        if (GitCredentialNames.hostOf(central) == null) {
            throw new RunPlaceCheck.Refused(
                    RunPlaceCheck.unreadable(
                            PlaceUnreadable.Reason.NOT_IN_PROJECT,
                            top + " names no repository at a forge, so no pull request is its"));
        }
        return central;
    }

    private static String host(final String address) {
        return String.valueOf(GitCredentialNames.hostOf(address));
    }

    /** What the forge or its adapter did not answer, by the name the contract gives it. */
    private static RunPlaceCheck.Refused unreadable(
            final PlaceUnreadable failure, final String host, final String address) {
        final String said = String.valueOf(failure.getMessage());
        if (failure.getCause() instanceof ForgeReviewRefused forge) {
            if (forge.reason() == ForgeReviewRefused.Reason.CREDENTIAL_REFUSED) {
                return refused("ForgeCredentialRefused", Map.of("host", host), said);
            }
            if (forge.reason() == ForgeReviewRefused.Reason.RATE_LIMITED) {
                final long seconds = forge.retryAfterSeconds();
                return refused(
                        "ForgeRateLimited",
                        seconds > 0
                                ? Map.of("host", host, "retryAfter", seconds)
                                : Map.of("host", host),
                        host
                                + " takes no more questions for now"
                                + (seconds > 0
                                        ? "; ask again in " + seconds + " seconds"
                                        : "; ask again later"));
            }
        }
        return switch (failure.reason()) {
            case UNKNOWN_FORGE -> refused("UnknownForge", Map.of("host", host), said);
            case NO_SUCH_PULL_REQUEST -> refused("NoSuchPullRequest", Map.of("url", address), said);
            default -> new RunPlaceCheck.Refused(RunPlaceCheck.unreadable(failure.reason(), said));
        };
    }

    /** An unknown forge by its own name: a repository's ssh address has it as an unread place. */
    private static RunPlaceCheck.Refused named(
            final RunPlaceCheck.Refused refused, final String host) {
        return PlaceUnreadable.Reason.UNKNOWN_FORGE
                        .wireName()
                        .equals(refused.refusal().fields().get("reason"))
                ? refused("UnknownForge", Map.of("host", host), refused.refusal().said())
                : refused;
    }

    private static RunPlaceCheck.Refused vaultLocked() {
        return refused("VaultLocked", Map.of(), "the vault is shut");
    }

    /** A refusal whose words are its detail too. */
    private static RunPlaceCheck.Refused refused(
            final String error, final Map<String, Object> fields, final String detail) {
        final Map<String, Object> all = new HashMap<>(fields);
        all.put("detail", detail);
        return new RunPlaceCheck.Refused(RunPlaceCheck.Refusal.unavailable(error, all, detail));
    }
}
