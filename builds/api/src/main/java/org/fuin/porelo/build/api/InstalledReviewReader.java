package org.fuin.porelo.build.api;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDirectory;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.jspecify.annotations.Nullable;

/**
 * Porelo's side of {@link ReviewProtocol#INTERFACE}: one installed forge adapter, found in the
 * catalog by the service it offers, started on an owner-only socket, handshaken, and asked.
 *
 * <p>An adapter that will not start, serves no review, speaks another review version, or reads
 * another forge than the one asked for is refused here, with its own name in the message, before
 * anything is asked of it. It hands every document on as bytes and parses none: what a page holds
 * is read elsewhere, and a submission is sent as it was given.
 *
 * <p>One caller at a time: a question and its answer share one connection.
 *
 * <p>Every call with a token asks the supplied {@link Lending} to hold its destinations before
 * anything is sent, and releases those holds after the call. A refusal is passed to the caller
 * unchanged.
 */
public final class InstalledReviewReader extends InstalledService {

    private static final String SERVICE = ForgeContracts.REVIEW.name();

    private final Lending lending;

    /**
     * Finds, starts and checks the installed adapter of a forge in the running account's catalog,
     * on a socket in a fresh owner-only directory removed at {@link #close()}.
     *
     * @param forge The adapter that must serve the forge, by name.
     * @param limits The factors its time limits follow.
     * @param lending What holds each destination while its token is lent.
     * @throws BuildReaderException When that adapter is not installed, is refused, serves no review
     *     service or does not start.
     */
    public InstalledReviewReader(
            final String forge, final LimitFactors limits, final Lending lending) {
        Objects.requireNonNull(lending);
        super(SERVICE, forge, limits);
        this.lending = lending;
    }

    /**
     * Finds, starts and checks the installed adapter of a forge in the running account's catalog,
     * on a socket of the caller's.
     *
     * @param forge The adapter that must serve the forge, by name.
     * @param socket Where it creates its socket; owner-only, since every call carries the token.
     * @param limits The factors its time limits follow.
     * @param lending What holds each destination while its token is lent.
     * @throws BuildReaderException When that adapter is not installed, is refused, serves no review
     *     service or does not start.
     */
    public InstalledReviewReader(
            final String forge,
            final Path socket,
            final LimitFactors limits,
            final Lending lending) {
        Objects.requireNonNull(lending);
        super(SERVICE, forge, AdapterDirectory.account(), socket, limits);
        this.lending = lending;
    }

    /**
     * Finds, starts and checks the installed adapter of a forge in a catalog, every time limit at
     * its default.
     *
     * @param forge The adapter that must serve the forge, by name.
     * @param catalog Where the installed adapters are found.
     * @param socket Where it creates its socket; owner-only, since every call carries the token.
     * @param lending What holds each destination while its token is lent.
     * @throws BuildReaderException As {@link #InstalledReviewReader(String, AdapterDirectory, Path,
     *     LimitFactors, Lending)}.
     */
    public InstalledReviewReader(
            final String forge,
            final AdapterDirectory catalog,
            final Path socket,
            final Lending lending) {
        this(forge, catalog, socket, LimitFactors.DEFAULT, lending);
    }

    /**
     * Finds, starts and checks the installed adapter of a forge in a catalog.
     *
     * @param forge The adapter that must serve the forge, by name.
     * @param catalog Where the installed adapters are found.
     * @param socket Where it creates its socket; owner-only, since every call carries the token.
     * @param limits The factors its time limits follow.
     * @param lending What holds each destination while its token is lent.
     * @throws BuildReaderException When that adapter is not installed, is refused, serves no review
     *     service or does not start.
     */
    public InstalledReviewReader(
            final String forge,
            final AdapterDirectory catalog,
            final Path socket,
            final LimitFactors limits,
            final Lending lending) {
        Objects.requireNonNull(lending);
        super(SERVICE, forge, catalog, socket, limits);
        this.lending = lending;
    }

    /** Starts with the contracts held by the caller, used by contract compatibility tests. */
    InstalledReviewReader(
            final String forge,
            final AdapterDirectory catalog,
            final Path socket,
            final LimitFactors limits,
            final List<ServiceContract> known,
            final Lending lending) {
        Objects.requireNonNull(lending);
        super(SERVICE, forge, catalog, socket, limits, known);
        this.lending = lending;
    }

    /**
     * Asks whose account the lent token belongs to; an omitted account function is never called.
     */
    public ReviewAccount account(final ForgeAccess access) {
        final String method = requireCall(ForgeContracts.REVIEW, "Account");
        final Map<String, Object> answer = read(access, method, parameters(access));
        try {
            return new ReviewAccount(
                    String.valueOf(answer.getOrDefault("id", "")),
                    String.valueOf(answer.getOrDefault("login", "")));
        } catch (IllegalArgumentException ex) {
            throw new BuildReaderException(executable() + " answered no account", ex);
        }
    }

    /**
     * Asks how the instance grants a token to a person's sign-in; an omitted {@code sign-in}
     * function is never called. No token is lent: none exists yet.
     *
     * @param api The forge's REST base URL; "" for the forge's public one.
     * @param clientId The client id the person's settings name for the instance, or {@code null}.
     * @return How the instance grants a token.
     * @throws FunctionNotSupported When the adapter does not serve {@code sign-in}; nothing is
     *     sent.
     * @throws BuildReaderException When the adapter failed, or answered something that is no grant.
     */
    public SignInGrant signIn(final String api, final @Nullable String clientId) {
        final String method = requireCall(ForgeContracts.REVIEW, "SignIn");
        final Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("api", api);
        if (clientId != null) {
            parameters.put("clientId", clientId);
        }
        final Map<String, Object> answer = call(method, parameters, null, false);
        try {
            return SignInGrant.of(answer);
        } catch (IllegalArgumentException ex) {
            throw new BuildReaderException(
                    executable()
                            + " answered something that is no sign-in: "
                            + AdapterText.shown(ex.getMessage(), clientId));
        }
    }

    /**
     * Asks the adapter to open a pull request from a branch into the default branch, or to answer
     * the one open from that owner's branch; a call cut off is safe to make again, since the next
     * finds it open.
     *
     * @param access The forge's API and the token, lent for this call.
     * @param upstream The repository as the project file names it.
     * @param branch The branch.
     * @param title Its title, or {@code null} for the subject of the branch's newest commit.
     * @param from The owner of the fork the branch lies in; {@code null} for upstream itself.
     * @param body Its description, or {@code null} for none.
     * @return The pull request.
     * @throws FunctionNotSupported When the adapter does not serve {@code open}; nothing is sent.
     * @throws ForgeReviewRefused When the forge would not answer or not open it.
     * @throws BuildReaderException When the adapter failed, or answered without an address.
     * @throws IllegalArgumentException When the body is no UTF-8 of at most {@link
     *     ReviewProtocol#MOST_PAGE_BYTES} bytes; nothing is sent.
     */
    public PullRequest open(
            final ForgeAccess access,
            final String upstream,
            final String branch,
            final @Nullable String title,
            final @Nullable String from,
            final @Nullable String body) {
        writable(body, "body");
        final String method = requireCall(ForgeContracts.REVIEW, "OpenPullRequest");
        final Map<String, Object> parameters = parameters(access);
        parameters.put("upstream", upstream);
        parameters.put("branch", branch);
        if (title != null) {
            parameters.put("title", title);
        }
        if (from != null) {
            parameters.put("from", from);
        }
        if (body != null) {
            parameters.put("body", body);
        }
        final Map<String, Object> answer = read(access, method, parameters);
        try {
            return new PullRequest(
                    String.valueOf(answer.getOrDefault("url", "")),
                    Boolean.TRUE.equals(answer.get("opened")));
        } catch (IllegalArgumentException ex) {
            throw new BuildReaderException(
                    executable() + " answered a pull request " + ex.getMessage(), ex);
        }
    }

    /**
     * Approves a pull request at its head, as the account the token stands for.
     *
     * @param access The forge's API and the token, lent for this call.
     * @param url The pull request's review address, at the instance's scheme and port.
     * @param head The full commit id approved.
     * @throws FunctionNotSupported When the adapter does not serve {@code approve}; nothing is
     *     sent.
     * @throws ForgeReviewRefused When the forge would not approve it, the head has moved, or the
     *     outcome is unknown.
     * @throws IllegalArgumentException When the instance is no address a token may be lent for, or
     *     the address lies at another scheme, host or port than it, as {@link ReviewAddress} says;
     *     nothing is sent.
     */
    public void approve(final ForgeAccess access, final String url, final String head) {
        bound(access, url);
        final String method = requireCall(ForgeContracts.REVIEW, "Approve");
        final Map<String, Object> parameters = parameters(access);
        parameters.put("url", url);
        parameters.put("head", head);
        written(access, method, parameters);
    }

    /**
     * Merges a pull request at its head into its base.
     *
     * @param access The forge's API and the token, lent for this call.
     * @param url The pull request's review address, at the instance's scheme and port.
     * @param head The full commit id merged.
     * @return The commit the base points at after the merge.
     * @throws FunctionNotSupported When the adapter does not serve {@code merge}; nothing is sent.
     * @throws ForgeReviewRefused When the forge would not merge it, the head has moved, or the
     *     outcome is unknown.
     * @throws BuildReaderException When the adapter answered no merge commit.
     * @throws IllegalArgumentException When the instance is no address a token may be lent for, or
     *     the address lies at another scheme, host or port than it, as {@link ReviewAddress} says;
     *     nothing is sent.
     */
    public String merge(final ForgeAccess access, final String url, final String head) {
        bound(access, url);
        final String method = requireCall(ForgeContracts.REVIEW, "Merge");
        final Map<String, Object> parameters = parameters(access);
        parameters.put("url", url);
        parameters.put("head", head);
        if (!(written(access, method, parameters).get("mergeCommit") instanceof String commit)
                || !commit.matches("[0-9a-f]{40}|[0-9a-f]{64}")) {
            throw new BuildReaderException(executable() + " answered a merge without its commit");
        }
        return commit;
    }

    private Map<String, Object> written(
            final ForgeAccess access, final String method, final Map<String, Object> parameters) {
        return lent(access, method, parameters, true);
    }

    /**
     * Returns the forge's adapter.
     *
     * @return Its name.
     */
    public String forge() {
        return implementation();
    }

    /**
     * Asks for a pull request's facts.
     *
     * @param access The forge's API and the read token, lent for this call.
     * @param url The pull request's review address, at the instance's scheme and port.
     * @return Its facts now.
     * @throws ForgeReviewRefused When the forge would not answer.
     * @throws BuildReaderException When the adapter failed, or answered something that is not a
     *     pull request's facts.
     * @throws IllegalArgumentException When the instance is no address a token may be lent for, or
     *     the address lies at another scheme, host or port than it, as {@link ReviewAddress} says;
     *     nothing is sent.
     */
    public ReviewFacts pullRequest(final ForgeAccess access, final String url) {
        bound(access, url);
        final Map<String, Object> parameters = parameters(access);
        parameters.put("url", url);
        final Map<String, Object> answer =
                read(access, ForgeContracts.REVIEW.wireName("PullRequest"), parameters);
        try {
            final ReviewFacts facts = ReviewFacts.of(answer);
            if (!ReviewAddress.isAt(facts.repository(), access.api())) {
                throw new IllegalArgumentException(
                        "the repository lies at another scheme or port than the instance");
            }
            return facts;
        } catch (IllegalArgumentException ex) {
            // Not chained: what was refused may hold the adapter's text unscrubbed.
            throw new BuildReaderException(
                    executable()
                            + " answered something that is not a pull request's facts: "
                            + AdapterText.shown(ex.getMessage(), access.token()));
        }
    }

    /**
     * Asks for the open pull request from a branch; none is opened.
     *
     * @param access The forge's API and the read token, lent for this call.
     * @param upstream The repository as the project file names it.
     * @param branch The branch's name.
     * @param from The owner of the repository the branch lies in; {@code null} for upstream itself.
     * @return Its review address, at the instance's scheme and port; {@code null} when none is open
     *     from it.
     * @throws ForgeReviewRefused When the forge would not answer.
     * @throws BuildReaderException When the adapter failed, or answered an address that is no
     *     review address of profile 2's shape at the instance's scheme and port.
     * @throws IllegalArgumentException When the instance is no address a token may be lent for, or
     *     the upstream lies on another host than it, or, where either is plain http, at another
     *     scheme or port, as {@link ReviewAddress} and the contract say; nothing is sent.
     */
    public @Nullable String pullRequestOf(
            final ForgeAccess access,
            final String upstream,
            final String branch,
            final @Nullable String from) {
        lendable(access);
        if (!AdapterText.sameHost(access.api(), upstream)) {
            throw new IllegalArgumentException(
                    "the upstream lies on another host than the instance, or over plain http at"
                            + " another scheme or port");
        }
        final Map<String, Object> parameters = parameters(access);
        parameters.put("upstream", upstream);
        parameters.put("branch", branch);
        if (from != null) {
            parameters.put("from", from);
        }
        final Object url =
                read(access, ForgeContracts.REVIEW.wireName("PullRequestOf"), parameters)
                        .get("url");
        if (url == null) {
            return null;
        }
        if (!(url instanceof String address)
                || !ReviewAddress.isPullRequest(address)
                || !ReviewAddress.isAt(address, access.api())) {
            throw new BuildReaderException(
                    executable()
                            + " answered a pull request's address that is none: "
                            + AdapterText.shown(url, access.token()));
        }
        return address;
    }

    /**
     * Asks for one page of a pull request's conversation.
     *
     * @param access The forge's API and the read token, lent for this call.
     * @param url The pull request's review address, at the instance's scheme and port.
     * @param cursor Where the page starts, as the previous page said; {@code null} for the first.
     * @return The page's document as bytes, unread, and where the next page starts.
     * @throws ForgeReviewRefused When the forge would not answer.
     * @throws BuildReaderException When the adapter failed, or answered no document, one over
     *     {@link ReviewProtocol#MOST_PAGE_BYTES}, or a cursor out of its bounds.
     * @throws IllegalArgumentException When the instance is no address a token may be lent for, or
     *     the address lies at another scheme, host or port than it, as {@link ReviewAddress} says;
     *     nothing is sent.
     */
    public ConversationPage comments(
            final ForgeAccess access, final String url, final @Nullable String cursor) {
        bound(access, url);
        final Map<String, Object> parameters = parameters(access);
        parameters.put("url", url);
        if (cursor != null) {
            parameters.put("cursor", cursor);
        }
        final Map<String, Object> answer =
                read(access, ForgeContracts.REVIEW.wireName("Comments"), parameters);
        if (!(answer.get("document") instanceof String document)) {
            throw new BuildReaderException(executable() + " answered a page without a document");
        }
        final Object next = answer.get("cursor");
        if (next != null && !(next instanceof String)) {
            throw new BuildReaderException(executable() + " answered a cursor that is not text");
        }
        try {
            return ConversationPage.of(document, (String) next);
        } catch (IllegalArgumentException ex) {
            throw new BuildReaderException(
                    executable()
                            + " answered a page that is none: "
                            + AdapterText.shown(ex.getMessage(), access.token()));
        }
    }

    /**
     * Writes one released result, once: a call whose answer never came is {@link
     * ForgeReviewRefused.Reason#WRITE_OUTCOME_UNKNOWN}, never asked again.
     *
     * @param access The forge's API and the write token, lent for this call.
     * @param url The pull request's review address, at the instance's scheme and port.
     * @param document One profile 2 submission of exactly one result, as UTF-8 bytes; sent as
     *     given.
     * @param opens Whether it opens a new thread ({@code thread-open}) or answers one ({@code
     *     comment}); the function the adapter does not serve is never sent.
     * @return The thread answered, or the new thread root's id.
     * @throws ForgeReviewRefused When the forge would not write it, or its outcome is unknown.
     * @throws BuildReaderException When the adapter failed before it wrote, would not start so the
     *     document was never sent, or answered no thread.
     * @throws IllegalArgumentException When the document is over {@link
     *     ReviewProtocol#MOST_PAGE_BYTES} or not UTF-8; it is not sent.
     */
    public String post(
            final ForgeAccess access,
            final String url,
            final byte[] document,
            final boolean opens) {
        bound(access, url);
        if (document.length > ReviewProtocol.MOST_PAGE_BYTES) {
            throw new IllegalArgumentException(
                    "a submission is at most "
                            + ReviewProtocol.MOST_PAGE_BYTES
                            + " bytes, not "
                            + document.length);
        }
        requireServes(ForgeContracts.REVIEW.functionNamed(opens ? "thread-open" : "comment"));
        final Map<String, Object> parameters = parameters(access);
        parameters.put("url", url);
        parameters.put("document", utf8(document));
        parameters.put("opens", Boolean.valueOf(opens));
        final Map<String, Object> answer =
                written(access, ForgeContracts.REVIEW.wireName("Post"), parameters);
        if (!(answer.get("thread") instanceof String thread)
                || !thread.matches("[0-9]{1," + AdapterText.MOST_ID + "}")) {
            throw new BuildReaderException(
                    executable() + " answered a post without a thread's decimal id");
        }
        return thread;
    }

    /**
     * Marks one thread of a pull request resolved: a call whose answer never came is {@link
     * ForgeReviewRefused.Reason#WRITE_OUTCOME_UNKNOWN}, and the conversation read anew says whether
     * the thread is resolved.
     *
     * @param access The forge's API and the write token, lent for this call.
     * @param url The pull request's review address, at the instance's scheme and port.
     * @param thread The thread's id, 1 to 64 digits.
     * @throws ForgeReviewRefused When the forge would not resolve it, cannot resolve a thread, or
     *     the outcome is unknown.
     * @throws BuildReaderException When the adapter failed before it wrote or would not start.
     * @throws IllegalArgumentException When the thread is no decimal id; nothing is sent.
     */
    public void resolve(final ForgeAccess access, final String url, final String thread) {
        bound(access, url);
        if (!thread.matches("[0-9]{1," + AdapterText.MOST_ID + "}")) {
            throw new IllegalArgumentException("a thread's id is 1 to 64 digits");
        }
        final String method = requireCall(ForgeContracts.REVIEW, "Resolve");
        final Map<String, Object> parameters = parameters(access);
        parameters.put("url", url);
        parameters.put("thread", thread);
        written(access, method, parameters);
    }

    /**
     * Asks for one page of a repository's pull requests in one state, newest first.
     *
     * @param access The forge's API and the read token, lent for this call.
     * @param upstream The repository as the project file names it.
     * @param state Which pull requests.
     * @param author The login whose pull requests to list; {@code null} for every author's.
     * @param cursor Where the page starts, as the previous page said; {@code null} for the first.
     * @return The page; each row's address is https, or http at exactly the loopback origin of an
     *     http {@code api}.
     * @throws IllegalArgumentException When {@code api} is plain http anywhere but the loopback
     *     with a port; nothing is sent.
     * @throws FunctionNotSupported When the adapter does not serve {@code list}; nothing is sent.
     * @throws ForgeReviewRefused When the forge would not answer.
     * @throws BuildReaderException When the adapter failed, or answered something that is no page
     *     of pull requests.
     */
    public PullRequestPage pullRequests(
            final ForgeAccess access,
            final String upstream,
            final ReviewFacts.State state,
            final @Nullable String author,
            final @Nullable String cursor) {
        final String method = requireCall(ForgeContracts.REVIEW, "PullRequests");
        if (access.api().regionMatches(true, 0, "http:", 0, 5)
                && AdapterText.loopbackOrigin(access.api()) == null) {
            throw new IllegalArgumentException(
                    "a plain http instance is asked only on this machine's loopback, with a port");
        }
        final Map<String, Object> parameters = parameters(access);
        parameters.put("upstream", upstream);
        parameters.put("state", state.wire());
        if (author != null) {
            parameters.put("author", author);
        }
        if (cursor != null) {
            parameters.put("cursor", cursor);
        }
        final Map<String, Object> answer = read(access, method, parameters);
        try {
            if (!(answer.get("pullRequests") instanceof List<?> listed)) {
                throw new IllegalArgumentException("pullRequests is not a list");
            }
            final List<PullRequestRow> rows = new ArrayList<>();
            for (final Object each : listed) {
                rows.add(row(each, access.api()));
            }
            final Object next = answer.get("cursor");
            if (next != null
                    && (!(next instanceof String text)
                            || !AdapterText.isPlain(text, AdapterText.MOST_CURSOR))) {
                throw new IllegalArgumentException("the cursor is no plain text of its bound");
            }
            return new PullRequestPage(rows, (String) next);
        } catch (IllegalArgumentException ex) {
            throw new BuildReaderException(
                    executable()
                            + " answered something that is no page of pull requests: "
                            + AdapterText.shown(ex.getMessage(), access.token()));
        }
    }

    private static PullRequestRow row(final @Nullable Object value, final String api) {
        if (!(value instanceof Map<?, ?> map)
                || !(map.get("url") instanceof String url)
                || !(map.get("number") instanceof Number number)
                || !(map.get("title") instanceof String title)
                || !(map.get("head") instanceof String head)
                || !(map.get("state") instanceof String state)) {
            throw new IllegalArgumentException(
                    "a row is no object of url, number, title, head and state");
        }
        if (!AdapterText.isPullRequest(url, api)) {
            throw new IllegalArgumentException("a row's url is no pull request's address");
        }
        if (number.longValue() <= 0 || number.doubleValue() != number.longValue()) {
            throw new IllegalArgumentException("a row's number is not positive");
        }
        if (!head.matches("[0-9a-f]{40}|[0-9a-f]{64}")) {
            throw new IllegalArgumentException("a row's head is not a full commit id");
        }
        return new PullRequestRow(
                url,
                number.longValue(),
                title,
                head,
                ReviewFacts.State.of(state),
                PullRequestOpening.of(map));
    }

    /**
     * Closes a pull request without merging it, saying the comment first; a call whose answer never
     * came is {@link ForgeReviewRefused.Reason#WRITE_OUTCOME_UNKNOWN}, and the pull request is read
     * before it is closed again.
     *
     * @param access The forge's API and the write token, lent for this call.
     * @param url The pull request's review address, at the instance's scheme and port.
     * @param comment What is said before it is closed, or {@code null} for nothing.
     * @throws FunctionNotSupported When the adapter does not serve {@code close}; nothing is sent.
     * @throws ForgeReviewRefused When the forge would not close it, or its outcome is unknown.
     * @throws IllegalArgumentException When the comment is no UTF-8 of at most {@link
     *     ReviewProtocol#MOST_PAGE_BYTES} bytes; nothing is sent.
     */
    public void close(final ForgeAccess access, final String url, final @Nullable String comment) {
        bound(access, url);
        writable(comment, "comment");
        final String method = requireCall(ForgeContracts.REVIEW, "Close");
        final Map<String, Object> parameters = parameters(access);
        parameters.put("url", url);
        if (comment != null) {
            parameters.put("comment", comment);
        }
        written(access, method, parameters);
    }

    /**
     * Forks a repository into the account the token stands for, or answers the fork already there.
     *
     * @param access The forge's API and the write token, lent for this call.
     * @param upstream The repository as the project file names it.
     * @return The fork's https address, and whether this call made it.
     * @throws FunctionNotSupported When the adapter does not serve {@code fork}; nothing is sent.
     * @throws ForgeReviewRefused When the forge would not fork it, or its outcome is unknown.
     * @throws BuildReaderException When the adapter answered no repository's address.
     */
    public ForkedRepository fork(final ForgeAccess access, final String upstream) {
        final String method = requireCall(ForgeContracts.REVIEW, "Fork");
        final Map<String, Object> parameters = parameters(access);
        parameters.put("upstream", upstream);
        final Map<String, Object> answer = written(access, method, parameters);
        if (!(answer.get("repository") instanceof String repository)
                || !AdapterText.isRepository(repository)
                || !(answer.get("forked") instanceof Boolean forked)) {
            throw new BuildReaderException(executable() + " answered a fork without its address");
        }
        return new ForkedRepository(repository, forked.booleanValue());
    }

    /**
     * Refuses, before the token goes out, a call lent for an instance that is neither the forge's
     * own public API, nor https, nor this machine's forge.
     */
    private static void lendable(final ForgeAccess access) {
        if (!ReviewAddress.isLendable(access.api())) {
            throw new IllegalArgumentException(
                    "a token is lent only to an https instance or at http://127.0.0.1:<port>");
        }
    }

    /**
     * Refuses, before the token goes out, a call for a pull request at another origin than the
     * instance it was lent for: its scheme, host and port.
     */
    private static void bound(final ForgeAccess access, final String url) {
        lendable(access);
        if (!ReviewAddress.isAt(url, access.api())) {
            throw new IllegalArgumentException(
                    "the pull request lies at another scheme, host or port than the instance");
        }
    }

    /** Refuses a body or a comment a post's document could not be, before anything is sent. */
    private static void writable(final @Nullable String text, final String name) {
        if (text != null && (text.isBlank() || !AdapterText.isWritable(text))) {
            throw new IllegalArgumentException(
                    "a " + name + " is UTF-8 of 1 to " + ReviewProtocol.MOST_PAGE_BYTES + " bytes");
        }
    }

    private static Map<String, Object> parameters(final ForgeAccess access) {
        final Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("api", access.api());
        parameters.put("token", access.token());
        return parameters;
    }

    private static String utf8(final byte[] document) {
        try {
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(document))
                    .toString();
        } catch (CharacterCodingException ex) {
            throw new IllegalArgumentException("a submission is UTF-8", ex);
        }
    }

    private Map<String, Object> read(
            final ForgeAccess access, final String method, final Map<String, Object> parameters) {
        return lent(access, method, parameters, false);
    }

    /** Every token-bearing call passes here, after the method's own argument checks. */
    private Map<String, Object> lent(
            final ForgeAccess access,
            final String method,
            final Map<String, Object> parameters,
            final boolean write) {
        lendable(access);
        final @Nullable String destination;
        if (parameters.get("url") instanceof String url) {
            bound(access, url);
            destination = url;
        } else if (access.api().isEmpty()
                && parameters.get("upstream") instanceof String upstream
                && ReviewAddress.isWeb(upstream)) {
            destination = upstream;
        } else {
            destination = null;
        }
        try (Lending.Held instance = Objects.requireNonNull(lending.hold(access.api()));
                Lending.Held named =
                        destination == null
                                ? () -> {}
                                : Objects.requireNonNull(lending.hold(destination))) {
            return call(method, parameters, access.token(), write);
        }
    }

    @Override
    protected RuntimeException outcomeUnknown() {
        return new ForgeReviewRefused(ForgeReviewRefused.Reason.WRITE_OUTCOME_UNKNOWN);
    }

    /**
     * A contract error as the refusal it names; anything else is the adapter's own fault, which the
     * base says with its text scrubbed of the lent token and bounded.
     */
    @Override
    protected @Nullable RuntimeException contractRefusal(
            final String errorName, final Map<String, Object> said, final @Nullable String token) {
        final ForgeReviewRefused.Reason reason = ForgeReviewRefused.Reason.of(errorName);
        if (reason == ForgeReviewRefused.Reason.HEAD_MOVED) {
            return ForgeReviewRefused.headMoved(field(said.get("head"), token));
        }
        if (reason == ForgeReviewRefused.Reason.RATE_LIMITED) {
            return ForgeReviewRefused.rateLimited(InstalledBuildReader.retryAfter(said));
        }
        if (reason == ForgeReviewRefused.Reason.NOT_IN_PROFILE) {
            return ForgeReviewRefused.notInProfile(field(said.get("field"), token));
        }
        return reason == null ? null : new ForgeReviewRefused(reason);
    }

    /** The field a refusal names: absent when null, else bounded plain text without the token. */
    private static String field(final @Nullable Object given, final @Nullable String token) {
        if (given == null) {
            return "";
        }
        if (given instanceof String text) {
            final String scrubbed = AdapterText.scrubbed(text, token);
            if (text.isEmpty() || AdapterText.isPlain(scrubbed, AdapterText.MOST_FIELD)) {
                return scrubbed;
            }
        }
        throw new BuildReaderException(
                "field is plain text of at most " + AdapterText.MOST_FIELD + " characters");
    }
}
