package org.fuin.porelo.app.gate;

import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.TaskTarget;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.gate.review.PlaceUnreadable;
import org.fuin.porelo.gate.review.PullRequestRef;
import org.fuin.porelo.gate.review.PullRequestState;
import org.fuin.porelo.gate.review.TaskParts;
import org.jspecify.annotations.Nullable;

/** A checkout {@code /shop} of a repository at a forge, with tasks and pull requests to choose. */
public final class BranchReviewsRig {

    /** The checkout's own repository. */
    public static final String SHOP = "https://forge.example/uc/shop";

    /** The pages the forge gives, by the cursor they start at; "" for the first. */
    public final Map<String, OpenPullRequests.Page> pages = new HashMap<>();

    /** What the forge is asked, in order. */
    public final List<String> asked = new ArrayList<>();

    /** The containers whose agent works. */
    public final Set<String> working = new HashSet<>();

    /** The names other tasks have. */
    public final Set<String> names = new HashSet<>();

    /** Whether a pull request is open. */
    public PullRequestState state = PullRequestState.OPEN;

    /** Whether the vault is shut. */
    public boolean shut;

    /** Why the forge refuses, or {@code null}. */
    public @Nullable ForgeReviewRefused refuses;

    /** The address of the checkout's repository. */
    public String central = SHOP + ".git";

    private final List<TaskTarget.CheckoutTask> tasks = new ArrayList<>();

    private final Map<String, RunPlace> places = new HashMap<>();

    private final Map<String, SecurityClass> classes = new HashMap<>();

    private final Map<String, Instant> made = new HashMap<>();

    /** Adds a page: what is open from the branch on it, and where the next starts. */
    public void page(final String cursor, final @Nullable String next, final long... numbers) {
        final List<OpenPullRequests.Open> open = new ArrayList<>();
        for (final long number : numbers) {
            open.add(
                    new OpenPullRequests.Open(
                            PullRequestRef.of(URI.create(SHOP + "/pull/" + number)),
                            number,
                            "Change " + number,
                            "main"));
        }
        pages.put(cursor, new OpenPullRequests.Page(open, next));
    }

    /** Adds a task that reviews a pull request. */
    public void review(
            final String name, final String pullRequest, final boolean online, final long madeAt) {
        final String container = "porelo-default_" + name;
        tasks.add(new TaskTarget.CheckoutTask("default", "shop", name, container, true));
        places.put(
                container,
                RunPlace.atPullRequest(
                        TaskParts.anothersWork(
                                Set.copyOf(
                                        online ? CheckoutReview.ONLINE : CheckoutReview.GUARDED)),
                        name,
                        pullRequest));
        classes.put(container, online ? SecurityClass.ONLINE : SecurityClass.GUARDED);
        made.put(container, Instant.ofEpochSecond(madeAt));
    }

    /** Takes the class out of a task's record. */
    public void classless(final String name) {
        classes.remove("porelo-default_" + name);
    }

    /** Returns what is under test over this machine. */
    public BranchReviews reviews() {
        return new BranchReviews(
                new Checkout(), new Forge(), task -> working.contains(task.container()));
    }

    private final class Forge implements BranchReviews.Forge {

        @Override
        public String central(final Path top) {
            return central;
        }

        @Override
        public URI web(final String at) {
            return URI.create(at);
        }

        @Override
        public OpenPullRequests.Page page(
                final String at, final String branch, final @Nullable String cursor)
                throws PlaceUnreadable, OpenPullRequests.CursorRefused {
            asked.add(branch + "@" + cursor);
            answers();
            final OpenPullRequests.Page page = pages.get(cursor == null ? "" : cursor);
            if (page == null) {
                throw new OpenPullRequests.CursorRefused();
            }
            return page;
        }

        @Override
        public PullRequestState state(final PullRequestRef pullRequest) throws PlaceUnreadable {
            asked.add(pullRequest.url().toString());
            answers();
            return state;
        }

        private void answers() throws PlaceUnreadable {
            if (shut) {
                throw new BranchReviews.VaultShut();
            }
            if (refuses != null) {
                final PlaceUnreadable refused =
                        new PlaceUnreadable(
                                refuses.reason() == ForgeReviewRefused.Reason.NO_SUCH_PULL_REQUEST
                                        ? PlaceUnreadable.Reason.NO_SUCH_PULL_REQUEST
                                        : PlaceUnreadable.Reason.UNREACHABLE,
                                "the forge said no");
                refused.initCause(refuses);
                throw refused;
            }
        }

        @Override
        public Instant made(final String container) {
            return made.getOrDefault(container, Instant.EPOCH);
        }
    }

    private final class Checkout implements CheckoutReview.Parts {

        @Override
        public @Nullable Path top(final Path here) {
            return here.startsWith("/shop") ? Path.of("/shop") : null;
        }

        @Override
        public @Nullable String branch(final Path top) {
            throw new AssertionError("the window names the branch");
        }

        @Override
        public List<OpenPullRequests.Open> openFrom(final Path top, final String branch) {
            throw new AssertionError("the window reads page by page");
        }

        @Override
        public List<TaskTarget.CheckoutTask> tasks(final Path top) {
            return List.copyOf(tasks);
        }

        @Override
        public @Nullable RunPlace place(final String container) {
            return places.get(container);
        }

        @Override
        public @Nullable SecurityClass securityClass(final String container) {
            throw new AssertionError("a missing class would be taken for guarded");
        }

        @Override
        public @Nullable SecurityClass recordedClass(final String container) {
            return classes.get(container);
        }

        @Override
        public String id(final String container) {
            return "id of " + container;
        }

        @Override
        public boolean taken(final String task) {
            return names.contains(task);
        }
    }
}
