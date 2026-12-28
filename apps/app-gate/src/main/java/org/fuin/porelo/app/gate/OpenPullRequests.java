package org.fuin.porelo.app.gate;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.PullRequestPage;
import org.fuin.porelo.build.api.PullRequestRow;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.gate.review.ForgeCredential;
import org.fuin.porelo.gate.review.ForgeInstance;
import org.fuin.porelo.gate.review.PlaceUnreadable;
import org.fuin.porelo.gate.review.PullRequestRef;
import org.jspecify.annotations.Nullable;

/**
 * Finds every pull request open from one branch of a repository itself.
 *
 * <p>A forge's adapter lists all open ones of the repository, page by page, newest first; the
 * branch's own are picked out here. One from a fork, whose branch may have the same name, is left
 * out, and so is one whose branch or owner the forge does not say.
 */
final class OpenPullRequests {

    /** How many pages are read at most, so an adapter whose list never ends ends the lookup. */
    static final int MOST_PAGES = 100;

    private final Parts parts;

    OpenPullRequests(final Parts parts) {
        this.parts = Objects.requireNonNull(parts, "parts");
    }

    static OpenPullRequests of(final PoreloContext context) {
        return new OpenPullRequests(Parts.of(context));
    }

    /**
     * What the lookup asks.
     *
     * @param lists Opens a forge's list.
     * @param credentials Lends the token answering a review need.
     */
    record Parts(Lists lists, OwnPullRequests.Credentials credentials) {

        static Parts of(final PoreloContext context) {
            return new Parts(Lists.of(context), OwnPullRequests.Credentials.of(context));
        }
    }

    /** Opens the list of a repository's open pull requests. */
    @FunctionalInterface
    interface Lists {

        /**
         * Opens the list.
         *
         * @param adapter The adapter's name.
         * @param api The address of the instance the credential was answered for.
         * @param credential The forge's read credential, lent for this lookup.
         * @param repository The repository's address at that instance.
         * @return The list, nothing of it read yet.
         * @throws PlaceUnreadable When the adapter is not there.
         */
        Listing open(String adapter, String api, ForgeCredential credential, String repository)
                throws PlaceUnreadable;

        static Lists of(final PoreloContext context) {
            return (name, api, credential, repository) -> {
                final ReviewAdapter adapter = ReviewAdapter.open(context, name);
                return new Listing() {

                    @Override
                    public PullRequestPage page(final @Nullable String cursor)
                            throws PlaceUnreadable {
                        return adapter.ask(
                                credential,
                                "which pull requests are open",
                                reader ->
                                        reader.pullRequests(
                                                new ForgeAccess(api, credential.token()),
                                                repository,
                                                ReviewFacts.State.OPEN,
                                                null,
                                                cursor));
                    }

                    @Override
                    public void close() {
                        adapter.close();
                    }
                };
            };
        }
    }

    /** One repository's list, read page by page. */
    interface Listing extends AutoCloseable {

        /**
         * Reads a page.
         *
         * @param cursor Where it starts, as the page before said; {@code null} for the first.
         * @return The page, every open pull request of the repository on it.
         * @throws PlaceUnreadable When the adapter or the forge does not answer.
         */
        PullRequestPage page(@Nullable String cursor) throws PlaceUnreadable;

        @Override
        void close();
    }

    /**
     * One pull request open from the branch.
     *
     * @param ref Its address.
     * @param number Its number.
     * @param title Its title, empty when the forge gives none.
     * @param target The branch it goes into, or {@code null} when the forge does not say.
     */
    record Open(PullRequestRef ref, long number, String title, @Nullable String target) {}

    /**
     * The branch's own of one page of the forge's list.
     *
     * @param open Them, newest first; empty where the page holds only others.
     * @param cursor Where the next page starts, or {@code null} after the last.
     */
    record Page(List<Open> open, @Nullable String cursor) {}

    /** The adapter reads the list, and only not from this cursor. */
    static final class CursorRefused extends Exception {

        private static final long serialVersionUID = 1L;

        CursorRefused() {
            super("the forge's list of open pull requests does not go on there");
        }
    }

    /**
     * Reads the branch's own on one page.
     *
     * @param forge The forge the repository is at.
     * @param upstream The repository, as its git address names it.
     * @param branch The branch.
     * @param cursor Where the page starts, or {@code null} for the first.
     * @return The page.
     * @throws PlaceUnreadable When it cannot be read.
     * @throws CursorRefused When the adapter takes the cursor for none of its own.
     */
    Page page(
            final ForgeInstance forge,
            final String upstream,
            final String branch,
            final @Nullable String cursor)
            throws PlaceUnreadable, CursorRefused {
        try (Listing listing = listing(forge, upstream)) {
            final PullRequestPage read;
            try {
                read = listing.page(cursor);
            } catch (final PlaceUnreadable ex) {
                if (cursor == null || !answeredThatItFailed(ex)) {
                    throw ex;
                }
                // The adapter's contract has no error for a cursor it does not know, so that looks
                // like an adapter that is broken. One that gives the first page is not.
                listing.page(null);
                throw new CursorRefused();
            }
            return own(forge, upstream, branch, read);
        }
    }

    /** Whether the adapter itself said the call failed, rather than the forge or nobody. */
    private static boolean answeredThatItFailed(final PlaceUnreadable failure) {
        return failure.getCause() instanceof BuildReaderException said && !said.unanswered();
    }

    /**
     * Reads every one of the branch's own.
     *
     * @param forge The forge the repository is at.
     * @param upstream The repository, as its git address names it.
     * @param branch The branch.
     * @return Them, newest first; empty when none is open.
     * @throws PlaceUnreadable When the list cannot be read to its end.
     */
    List<Open> all(final ForgeInstance forge, final String upstream, final String branch)
            throws PlaceUnreadable {
        final List<Open> found = new ArrayList<>();
        // One that moves on to the next page while the list is read stands on both.
        final Set<URI> seen = new HashSet<>();
        final Set<String> cursors = new HashSet<>();
        try (Listing listing = listing(forge, upstream)) {
            @Nullable String cursor = null;
            for (int read = 0; read < MOST_PAGES; read++) {
                final Page page = own(forge, upstream, branch, listing.page(cursor));
                for (final Open each : page.open()) {
                    if (seen.add(each.ref().url())) {
                        found.add(each);
                    }
                }
                cursor = page.cursor();
                if (cursor == null) {
                    return List.copyOf(found);
                }
                if (!cursors.add(cursor)) {
                    break;
                }
            }
        }
        throw new PlaceUnreadable(
                PlaceUnreadable.Reason.UNREACHABLE,
                "the forge's list of open pull requests could not be read to its end");
    }

    private Listing listing(final ForgeInstance forge, final String upstream)
            throws PlaceUnreadable {
        return parts.lists()
                .open(
                        forge.adapter(),
                        forge.service().address(),
                        OwnPullRequests.lent(parts.credentials(), forge, upstream),
                        OwnPullRequests.target(forge, upstream));
    }

    private static Page own(
            final ForgeInstance forge,
            final String upstream,
            final String branch,
            final PullRequestPage page)
            throws PlaceUnreadable {
        final String owner = owner(OwnPullRequests.target(forge, upstream));
        final List<Open> own = new ArrayList<>();
        for (final PullRequestRow row : page.pullRequests()) {
            final String from = row.opening().sourceOwner();
            if (row.state() == ReviewFacts.State.OPEN
                    && branch.equals(row.opening().branch())
                    && from != null
                    && from.equalsIgnoreCase(owner)) {
                own.add(
                        new Open(
                                OwnPullRequests.checked(forge, upstream, row.url()),
                                row.number(),
                                row.title(),
                                row.opening().baseBranch()));
            }
        }
        return new Page(List.copyOf(own), page.cursor());
    }

    /** Whose a repository is: its path without its own name. */
    private static String owner(final String repository) {
        final String path =
                String.valueOf(URI.create(repository).getPath()).replaceFirst("^/+", "");
        final int name = path.replaceFirst("/+$", "").lastIndexOf('/');
        return name < 0 ? "" : path.substring(0, name);
    }
}
