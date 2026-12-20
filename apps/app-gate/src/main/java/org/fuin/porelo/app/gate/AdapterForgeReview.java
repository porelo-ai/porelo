package org.fuin.porelo.app.gate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.fuin.porelo.app.base.ForgeAdapters;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.HostForgeLending;
import org.fuin.porelo.app.model.NeedCredentials;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.ConversationPage;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.InstalledBuildReader;
import org.fuin.porelo.build.api.InstalledReviewReader;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.core.feature.FeatureLocks;
import org.fuin.porelo.gate.review.ForgeAccount;
import org.fuin.porelo.gate.review.ForgeCredential;
import org.fuin.porelo.gate.review.ForgePages;
import org.fuin.porelo.gate.review.ForgeReview;
import org.fuin.porelo.gate.review.PlaceUnreadable;
import org.fuin.porelo.gate.review.PullRequestFacts;
import org.fuin.porelo.gate.review.PullRequestRef;
import org.fuin.porelo.gate.review.PullRequestState;
import org.fuin.porelo.gate.review.WriteOutcome;
import org.fuin.porelo.wire.Directories;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/**
 * A forge instance's review calls, made through its installed forge adapter: the adapter is started
 * for each call on an owner-only socket of its own, handed the credential lent for that call, and
 * stopped. Nothing of the forge's format is read here: pages and submissions pass as bytes.
 *
 * <p>The adapter's refusals become the contract's: {@code NoSuchPullRequest} and {@code
 * Unreachable} as {@link PlaceUnreadable}, a rate limit while reading as a short conversation, and
 * on a post a refusal by its word, a rate limit as a wait, and anything unclear as {@link
 * WriteOutcome.OutcomeUnknown}. An adapter that fails is unreachable; its message, which may echo
 * the token, is never passed on.
 */
public final class AdapterForgeReview implements ForgeReview {

    /** The most pages one conversation is read in, so an adapter that never ends is cut off. */
    static final int MOST_PAGES = 1000;

    /** One started adapter, asked once and closed. */
    interface Session extends AutoCloseable {

        /**
         * As {@link InstalledReviewReader#pullRequest}.
         *
         * @param access The API and the lent token.
         * @param url The pull request.
         * @return Its facts.
         */
        ReviewFacts pullRequest(ForgeAccess access, String url);

        /**
         * As {@link InstalledReviewReader#comments}.
         *
         * @param access The API and the lent token.
         * @param url The pull request.
         * @param cursor Where the page starts, or null.
         * @return The page.
         */
        ConversationPage comments(ForgeAccess access, String url, @Nullable String cursor);

        /**
         * As {@link InstalledReviewReader#post}.
         *
         * @param access The API and the lent token.
         * @param url The pull request.
         * @param document The submission.
         * @param opens Whether it opens a thread or answers one.
         * @return The thread's native id.
         */
        String post(ForgeAccess access, String url, byte[] document, boolean opens);

        /**
         * As {@link InstalledReviewReader#resolve}.
         *
         * @param access The API and the lent token.
         * @param url The pull request.
         * @param thread The thread's id.
         */
        void resolve(ForgeAccess access, String url, String thread);

        @Override
        void close();
    }

    /** Starts the adapter for one call. */
    @FunctionalInterface
    interface Sessions {

        /**
         * Starts it.
         *
         * @return The started adapter.
         * @throws BuildReaderException When it is not installed or does not start.
         */
        Session open();
    }

    /** Holds what lending a pull request's token needs, for one call. */
    @FunctionalInterface
    interface Lending {

        /**
         * Holds it, or refuses before anything is sent.
         *
         * @param ref The pull request the token is lent for.
         * @return What lets go when the call ends.
         * @throws PlaceUnreadable When no token may be lent to its address.
         */
        HostForgeLending.Held held(PullRequestRef ref) throws PlaceUnreadable;
    }

    private final Sessions sessions;

    private final Lending lending;

    /**
     * Constructor with how the adapter is started; a pull request over plain http is lent nothing,
     * as on a machine whose host names no forge.
     *
     * @param sessions Starts the adapter for each call.
     */
    AdapterForgeReview(final Sessions sessions) {
        // An empty forge file names no port, so nothing is lent over plain http.
        this(sessions, lendingAt(Path.of("/dev/null"), FeatureLocks.system()));
    }

    /**
     * Constructor with how the adapter is started and how a token is lent.
     *
     * @param sessions Starts the adapter for each call.
     * @param lending Holds what lending a token needs, or refuses it.
     */
    AdapterForgeReview(final Sessions sessions, final Lending lending) {
        this.sessions = Objects.requireNonNull(sessions, "sessions");
        this.lending = Objects.requireNonNull(lending, "lending");
    }

    /**
     * Lends a token to a pull request as {@link HostForgeLending#heldForReview} says: over plain
     * http only on the host's own forge, at the port its root-owned file names, while it is held.
     *
     * @param forgeConf Where the host names its forge's port.
     * @param locks The machine's feature locks.
     * @return The lending.
     */
    static Lending lendingAt(final Path forgeConf, final FeatureLocks locks) {
        return ref -> {
            try {
                return HostForgeLending.heldForReview(ref.url().toString(), forgeConf, locks);
            } catch (HostForgeLending.ForgeRefused ex) {
                throw new PlaceUnreadable(
                        PlaceUnreadable.Reason.UNREACHABLE, String.valueOf(ex.getMessage()));
            }
        };
    }

    /**
     * Returns the review calls of an installed adapter on this machine.
     *
     * @param context The machine.
     * @param adapter The adapter's name, which is the forge kind it reads.
     * @return The calls.
     */
    public static AdapterForgeReview of(final PoreloContext context, final String adapter) {
        return new AdapterForgeReview(
                () -> installed(context, adapter),
                lendingAt(
                        context.paths().hostDirectory().resolve("forge.conf"),
                        FeatureLocks.system()));
    }

    /**
     * A pull request's facts with the branch it comes from.
     *
     * @param facts The facts.
     * @param branch The branch's name, or {@code null} when the forge does not say.
     * @param sourceOwner The owner of the repository the branch lies in, or {@code null} when the
     *     forge does not say.
     */
    record Sourced(PullRequestFacts facts, @Nullable String branch, @Nullable String sourceOwner) {}

    @Override
    public PullRequestFacts facts(final PullRequestRef ref, final ForgeCredential credential)
            throws PlaceUnreadable {
        return sourced(ref, credential).facts();
    }

    /**
     * Reads a pull request's facts with the branch it comes from.
     *
     * @param ref The pull request.
     * @param credential The forge's read credential, lent for this call.
     * @return Them.
     * @throws PlaceUnreadable As {@link #facts}.
     */
    Sourced sourced(final PullRequestRef ref, final ForgeCredential credential)
            throws PlaceUnreadable {
        final ReviewFacts facts;
        try (HostForgeLending.Held held = lending.held(ref);
                Session session = open()) {
            facts = session.pullRequest(access(ref, credential), ref.url().toString());
        } catch (ForgeReviewRefused ex) {
            throw unreadable(ex, ref);
        } catch (RuntimeException ex) {
            throw failed(ref);
        }
        try {
            return new Sourced(
                    new PullRequestFacts(
                            ref,
                            facts.repository(),
                            facts.head(),
                            facts.base(),
                            facts.mergeBase(),
                            switch (facts.state()) {
                                case OPEN -> PullRequestState.OPEN;
                                case MERGED -> PullRequestState.MERGED;
                                case CLOSED -> PullRequestState.CLOSED;
                            },
                            facts.approved(),
                            facts.mergeCommit(),
                            facts.mergedHead(),
                            facts.decidedAt(),
                            viewer(facts.account(), ref)),
                    facts.opening().branch(),
                    facts.opening().sourceOwner());
        } catch (IllegalArgumentException ex) {
            throw new PlaceUnreadable(
                    PlaceUnreadable.Reason.UNREACHABLE,
                    "the forge adapter answered facts of " + ref.url() + " that do not read");
        }
    }

    /** The account the token stands for, at the pull request's forge; none when none was said. */
    private static @Nullable ForgeAccount viewer(
            final ReviewFacts.@Nullable Account account, final PullRequestRef ref) {
        return account == null
                ? null
                : new ForgeAccount(ref.forge(), account.id(), account.login());
    }

    @Override
    public ForgePages conversation(final PullRequestRef ref, final ForgeCredential credential)
            throws PlaceUnreadable {
        final List<byte[]> pages = new ArrayList<>();
        try (HostForgeLending.Held held = lending.held(ref);
                Session session = open()) {
            final ForgeAccess access = access(ref, credential);
            String cursor = null;
            do {
                if (pages.size() == MOST_PAGES) {
                    return new ForgePages(pages, ConversationRead.PAGE_PARTIAL);
                }
                final ConversationPage page =
                        session.comments(access, ref.url().toString(), cursor);
                pages.add(page.document());
                cursor = page.cursor();
            } while (cursor != null);
        } catch (ForgeReviewRefused ex) {
            if (pages.isEmpty()) {
                throw unreadable(ex, ref);
            }
            // What was read is handed on; the rest is said to be missing.
            return new ForgePages(
                    pages,
                    ex.reason() == ForgeReviewRefused.Reason.RATE_LIMITED
                            ? ConversationRead.RATE_LIMITED
                            : ConversationRead.PAGE_PARTIAL);
        } catch (RuntimeException ex) {
            if (pages.isEmpty()) {
                throw failed(ref);
            }
            return new ForgePages(pages, ConversationRead.PAGE_PARTIAL);
        }
        return new ForgePages(pages, null);
    }

    /**
     * The refusal of a write whose token may not be lent: nothing was sent, and the lending's
     * reason, which names the address, is kept with it.
     */
    private static WriteOutcome unlent(final PlaceUnreadable refused) {
        return new WriteOutcome.Refused(
                refused.reason().wireName() + ": " + String.valueOf(refused.getMessage()));
    }

    @Override
    public WriteOutcome post(
            final PullRequestRef ref,
            final byte[] document,
            final boolean opens,
            final ForgeCredential credential) {
        final HostForgeLending.Held held;
        try {
            held = lending.held(ref);
        } catch (PlaceUnreadable ex) {
            return unlent(ex);
        }
        try (held) {
            return postHeld(ref, document, opens, credential);
        }
    }

    /** Posts while the token's lending is held. */
    private WriteOutcome postHeld(
            final PullRequestRef ref,
            final byte[] document,
            final boolean opens,
            final ForgeCredential credential) {
        final Session session;
        try {
            session = open();
        } catch (RuntimeException ex) {
            // Never started, so nothing was sent.
            return new WriteOutcome.Refused(PlaceUnreadable.Reason.UNREACHABLE.wireName());
        }
        try (session) {
            return new WriteOutcome.Delivered(
                    session.post(access(ref, credential), ref.url().toString(), document, opens));
        } catch (ForgeReviewRefused ex) {
            return switch (ex.reason()) {
                case RATE_LIMITED ->
                        new WriteOutcome.RateLimited(Duration.ofSeconds(ex.retryAfterSeconds()));
                case WRITE_OUTCOME_UNKNOWN -> new WriteOutcome.OutcomeUnknown();
                default -> new WriteOutcome.Refused(ex.reason().wire());
            };
        } catch (FunctionNotSupported ex) {
            // The adapter writes no such result (a reply where it serves no comment): nothing was
            // sent, and what profile 2 cannot carry to this forge is said so.
            return new WriteOutcome.Refused(ForgeWrite.NOT_IN_PROFILE);
        } catch (IllegalArgumentException ex) {
            // Refused before it was sent: too large or not UTF-8.
            return new WriteOutcome.Refused(ForgeWrite.NOT_IN_PROFILE);
        } catch (RuntimeException ex) {
            // It may have gone out; sending it again could write it twice.
            return new WriteOutcome.OutcomeUnknown();
        }
    }

    @Override
    public WriteOutcome resolve(
            final PullRequestRef ref, final String thread, final ForgeCredential credential) {
        final HostForgeLending.Held held;
        try {
            held = lending.held(ref);
        } catch (PlaceUnreadable ex) {
            return unlent(ex);
        }
        try (held) {
            return resolveHeld(ref, thread, credential);
        }
    }

    /** Resolves while the token's lending is held. */
    private WriteOutcome resolveHeld(
            final PullRequestRef ref, final String thread, final ForgeCredential credential) {
        final Session session;
        try {
            session = open();
        } catch (RuntimeException ex) {
            // Never started, so nothing was sent.
            return new WriteOutcome.Refused(PlaceUnreadable.Reason.UNREACHABLE.wireName());
        }
        try (session) {
            session.resolve(access(ref, credential), ref.url().toString(), thread);
            return new WriteOutcome.Delivered(thread);
        } catch (ForgeReviewRefused ex) {
            return switch (ex.reason()) {
                case RATE_LIMITED ->
                        new WriteOutcome.RateLimited(Duration.ofSeconds(ex.retryAfterSeconds()));
                case WRITE_OUTCOME_UNKNOWN -> new WriteOutcome.OutcomeUnknown();
                default -> new WriteOutcome.Refused(ex.reason().wire());
            };
        } catch (FunctionNotSupported ex) {
            // The adapter serves no thread-resolve: nothing was sent, the thread stays open and it
            // is not sent again.
            return new WriteOutcome.Refused(ForgeReview.RESOLVE_UNSUPPORTED);
        } catch (IllegalArgumentException ex) {
            // Refused before it was sent: no thread id of the contract's shape.
            return new WriteOutcome.Refused(ForgeWrite.NO_SUCH_THREAD);
        } catch (RuntimeException ex) {
            // It may have gone out; whether the thread is resolved is unknown.
            return new WriteOutcome.OutcomeUnknown();
        }
    }

    private Session open() {
        return sessions.open();
    }

    /**
     * The API of the instance the pull request is at, whose credential this is: a token is never
     * handed over with the forge's own public API, which a self-hosted instance is not.
     */
    private static ForgeAccess access(final PullRequestRef ref, final ForgeCredential credential) {
        return new ForgeAccess(NeedCredentials.origin(ref.url()), credential.token());
    }

    private static PlaceUnreadable unreadable(
            final ForgeReviewRefused refused, final PullRequestRef ref) {
        return switch (refused.reason()) {
            case NO_SUCH_PULL_REQUEST ->
                    new PlaceUnreadable(
                            PlaceUnreadable.Reason.NO_SUCH_PULL_REQUEST,
                            "the forge knows no pull request at " + ref.url());
            case CREDENTIAL_REFUSED ->
                    new PlaceUnreadable(
                            PlaceUnreadable.Reason.MISSING_FORGE_TOKEN,
                            "the forge at " + ref.forge() + " refused the token it was lent");
            default ->
                    new PlaceUnreadable(
                            PlaceUnreadable.Reason.UNREACHABLE,
                            "the forge at "
                                    + ref.forge()
                                    + " did not answer: "
                                    + refused.reason().wire());
        };
    }

    /** An adapter that failed; its own words may hold the token and are not repeated. */
    private static PlaceUnreadable failed(final PullRequestRef ref) {
        return new PlaceUnreadable(
                PlaceUnreadable.Reason.UNREACHABLE,
                "the forge adapter for " + ref.forge() + " failed or could not be started");
    }

    private static Session installed(final PoreloContext context, final String adapter) {
        final ForgeAdapters adapters = ForgeAdapters.of(context);
        InstalledBuildReader.find(adapter, adapters.directories());
        final Path directory;
        try {
            final Path root = context.paths().tasks().buildQueries();
            Directories.create(
                    root,
                    PosixFilePermissions.asFileAttribute(
                            PosixFilePermissions.fromString("rwx------")));
            directory =
                    Files.createTempDirectory(
                            root,
                            "review-",
                            PosixFilePermissions.asFileAttribute(
                                    PosixFilePermissions.fromString("rwx------")));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        final InstalledReviewReader reader;
        try {
            reader =
                    new InstalledReviewReader(
                            adapter,
                            adapters.catalog(),
                            directory.resolve("review.sock"),
                            context.limits());
        } catch (RuntimeException ex) {
            removed(directory);
            throw ex;
        }
        return new Session() {
            @Override
            public ReviewFacts pullRequest(final ForgeAccess access, final String url) {
                return reader.pullRequest(access, url);
            }

            @Override
            public ConversationPage comments(
                    final ForgeAccess access, final String url, final @Nullable String cursor) {
                return reader.comments(access, url, cursor);
            }

            @Override
            public String post(
                    final ForgeAccess access,
                    final String url,
                    final byte[] document,
                    final boolean opens) {
                return reader.post(access, url, document, opens);
            }

            @Override
            public void resolve(final ForgeAccess access, final String url, final String thread) {
                reader.resolve(access, url, thread);
            }

            @Override
            public void close() {
                try {
                    reader.close();
                } finally {
                    removed(directory);
                }
            }
        };
    }

    private static void removed(final Path directory) {
        try {
            Files.deleteIfExists(directory.resolve("review.sock"));
            Files.deleteIfExists(directory);
        } catch (IOException ex) {
            // A query directory left behind holds no token: the socket's calls carried it.
        }
    }
}
