package org.fuin.porelo.app.model;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.LendingRefused;
import org.fuin.porelo.build.api.PullRequestPage;
import org.fuin.porelo.build.api.PullRequestRow;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/**
 * What the host forge's pull requests are asked and how its answers are held: through its adapter,
 * on the loopback with a person's or a task's token lent for each call. No address of the forge's
 * own API and no JSON of its is known here.
 *
 * <p>Whatever the adapter answers is checked before it is used: a pull request's address must be
 * the host forge's own, on its port, of the repository asked, and end in the row's number; a row is
 * in the state asked, its head a full commit id without the token, no number twice, and no cursor
 * repeated. A list is read to its end within {@link #MOST_PAGES} pages. No word of the adapter's
 * reaches a message.
 */
final class HostReviews {

    /** The most pages one list is read in, so a list that never ends is cut. */
    static final int MOST_PAGES = 100;

    /** Why a call was refused. */
    enum Kind {
        /** The forge refused the token. */
        TOKEN("the host forge refuses the token"),
        /** The repository is not there for the token. */
        ACCESS("the host forge's repository is not there for this token"),
        /** The forge or its adapter did not answer. */
        FORGE("the host forge could not be asked through its adapter"),
        /** The adapter answered something that cannot be taken. */
        ANSWER("the host forge returned an unusable review answer");

        private final String words;

        Kind(final String words) {
            this.words = words;
        }
    }

    /** A call the forge or its adapter refused, or an answer that could not be taken. */
    static final class Refusal extends RuntimeException {
        private static final long serialVersionUID = 1L;

        private final Kind kind;
        private final int exitCode;

        Refusal(final Kind kind) {
            super(kind.words, null, false, false);
            this.kind = kind;
            this.exitCode = 70;
        }

        Refusal(final LendingRefused refused) {
            super(refused.getMessage(), refused, false, false);
            this.kind = Kind.FORGE;
            this.exitCode = refused.exitCode();
        }

        int exitCode() {
            return exitCode;
        }

        /**
         * Returns why.
         *
         * @return The kind.
         */
        Kind kind() {
            return kind;
        }
    }

    private final Supplier<HostReview> reviews;

    private final int port;

    /**
     * Constructor.
     *
     * @param reviews Starts the adapter for one call.
     * @param port The host forge's port on the loopback.
     */
    HostReviews(final Supplier<HostReview> reviews, final int port) {
        this.reviews = Objects.requireNonNull(reviews, "reviews");
        this.port = port;
    }

    /**
     * Returns the host forge's address for a repository, as its git address.
     *
     * @param port The forge's port.
     * @param copy The repository as {@code <owner>/<repo>}.
     * @return The git address.
     */
    static URI address(final int port, final String copy) {
        return URI.create("http://127.0.0.1:" + port + "/" + copy + ".git");
    }

    /**
     * Reads every row of one repository in one state.
     *
     * @param repository The repository's git address on the host forge.
     * @param token The token lent for the calls.
     * @param state The state asked.
     * @return The rows, in the order the pages gave them.
     * @throws Refusal When the forge or its adapter refused, or a row or a page cannot be taken.
     */
    List<PullRequestRow> rows(
            final URI repository, final String token, final ReviewFacts.State state) {
        final ForgeAccess access = access(token);
        final Pattern address = pulls(repository);
        final List<PullRequestRow> rows = new ArrayList<>();
        final Set<Long> numbers = new HashSet<>();
        final Set<String> cursors = new HashSet<>();
        try (HostReview review = reviews.get()) {
            @Nullable String cursor = null;
            for (int page = 0; page < MOST_PAGES; page++) {
                final PullRequestPage read =
                        review.page(access, repository.toString(), state, cursor);
                for (final PullRequestRow row : read.pullRequests()) {
                    if (row.state() != state
                            || !row.head().matches("[0-9a-f]{40}|[0-9a-f]{64}")
                            || row.head().contains(token)
                            || number(address, row.url(), token) != row.number()
                            || !numbers.add(row.number())) {
                        throw new Refusal(Kind.ANSWER);
                    }
                    rows.add(row);
                }
                cursor = read.cursor();
                if (cursor == null) {
                    return rows;
                }
                if (!cursors.add(cursor)) {
                    throw new Refusal(Kind.ANSWER);
                }
            }
            throw new Refusal(Kind.ANSWER);
        } catch (RuntimeException ex) {
            throw refused(ex);
        }
    }

    /**
     * Opens a pull request, or finds the one open from the branch.
     *
     * @param repository The repository's git address on the host forge.
     * @param token The token lent for the call.
     * @param branch The branch.
     * @param title Its title.
     * @param body Its description.
     * @return Its address, checked.
     * @throws Refusal When the forge or its adapter refused, or the address cannot be taken.
     */
    String open(
            final URI repository,
            final String token,
            final String branch,
            final String title,
            final String body) {
        try (HostReview review = reviews.get()) {
            final String url =
                    review.open(access(token), repository.toString(), branch, title, body);
            number(pulls(repository), url, token);
            return url;
        } catch (RuntimeException ex) {
            throw refused(ex);
        }
    }

    private ForgeAccess access(final String token) {
        return new ForgeAccess("http://127.0.0.1:" + port + "/", token);
    }

    /** A pull request's address on the host forge's port, of the repository, as forges shape it. */
    private Pattern pulls(final URI repository) {
        final String path = repository.getPath();
        final String copy = path.substring(1, path.length() - ".git".length());
        return Pattern.compile(
                "http://127\\.0\\.0\\.1:"
                        + port
                        + "/"
                        + Pattern.quote(copy)
                        + "/pulls?/([1-9][0-9]{0,17})",
                Pattern.CASE_INSENSITIVE);
    }

    /** The number an address of the repository's pull requests ends in; none other is taken. */
    private static long number(final Pattern pulls, final String url, final String token) {
        final Matcher matcher = pulls.matcher(url);
        if (!matcher.matches() || url.contains(token)) {
            throw new Refusal(Kind.ANSWER);
        }
        return Long.parseLong(matcher.group(1));
    }

    private static Refusal refused(final RuntimeException ex) {
        if (ex instanceof Refusal refusal) {
            return refusal;
        }
        if (ex instanceof LendingRefused refused) {
            return new Refusal(refused);
        }
        if (ex instanceof ForgeReviewRefused refused) {
            return new Refusal(
                    switch (refused.reason()) {
                        case CREDENTIAL_REFUSED -> Kind.TOKEN;
                        case NO_SUCH_REPOSITORY, NO_SUCH_PULL_REQUEST -> Kind.ACCESS;
                        default -> Kind.FORGE;
                    });
        }
        // Its words may echo what the adapter was sent: none is repeated.
        if (ex instanceof FunctionNotSupported
                || ex instanceof BuildReaderException
                || ex instanceof IllegalArgumentException) {
            return new Refusal(Kind.FORGE);
        }
        return new Refusal(Kind.ANSWER);
    }
}
