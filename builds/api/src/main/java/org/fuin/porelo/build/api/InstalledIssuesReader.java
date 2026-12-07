package org.fuin.porelo.build.api;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/**
 * Porelo's and the planner's side of {@link IssuesProtocol#INTERFACE}: one issue tracker adapter
 * executable, started on an owner-only socket, handshaken, and asked about issues.
 *
 * <p>Every write is sent once. A write whose answer never came, or whose connection broke with the
 * request out, is {@link ForgeIssuesRefused.Reason#WRITE_OUTCOME_UNKNOWN}: the caller reads before
 * it decides, and never sends the write again blindly. The token is lent in a call's parameters
 * alone and is in no message. An answer beyond the contract's bounds (a page of more than 100
 * issues or comments or more than 1 MiB of text, a text of more than 1 MiB, a cursor of more than
 * 256 characters) is the adapter's fault, refused as {@link BuildReaderException}.
 */
public final class InstalledIssuesReader extends InstalledForgeService {

    private static final String SERVICE = ForgeContracts.ISSUES.name();

    /**
     * Starts an adapter and completes its handshake, every time limit at its default.
     *
     * @param executable The adapter.
     * @param tracker The tracker it must read.
     * @param socket Where it creates its socket; owner-only.
     * @throws BuildReaderException When it does not start, serves no issues, or reads another
     *     tracker.
     */
    public InstalledIssuesReader(final Path executable, final String tracker, final Path socket) {
        this(executable, tracker, socket, LimitFactors.DEFAULT);
    }

    /**
     * Starts an adapter and completes its handshake.
     *
     * @param executable The adapter.
     * @param tracker The tracker it must read.
     * @param socket Where it creates its socket; owner-only.
     * @param limits The factors its time limits follow.
     * @throws BuildReaderException When it does not start, serves no issues, or reads another
     *     tracker.
     */
    public InstalledIssuesReader(
            final Path executable,
            final String tracker,
            final Path socket,
            final LimitFactors limits) {
        super(executable, tracker, SERVICE, socket, limits);
    }

    /**
     * Reads one issue; function {@code read}.
     *
     * @param access The tracker's API and the token, lent for this call.
     * @param reference The tracker's own text for the issue.
     * @return The issue.
     * @throws ForgeIssuesRefused When the tracker would not answer.
     * @throws BuildReaderException When the adapter failed or answered no issue.
     */
    public TrackerIssue issue(final ForgeAccess access, final String reference) {
        requireServes("read");
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("reference", IssuesProtocol.reference(reference));
        return issueOf(call(IssuesProtocol.ISSUE, parameters, access.token(), false));
    }

    /**
     * Creates an issue in a scope and places it on its board; sent once. Function {@code create}.
     *
     * @param access The tracker's API and the token, lent for this call.
     * @param scope The tracker's container of issues.
     * @param issue The issue to create.
     * @return The issue as read back.
     * @throws FunctionNotSupported When the adapter does not serve {@code create}; nothing is sent.
     * @throws ForgeIssuesRefused When the tracker would not create it, or its outcome is unknown.
     */
    public TrackerIssue create(final ForgeAccess access, final String scope, final NewIssue issue) {
        requireServes("create");
        if (!IssuesProtocol.holds(issue)) {
            throw new IllegalArgumentException(
                    "An issue to create is beyond the contract's bounds or names no reference");
        }
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("scope", scope);
        parameters.put("issue", IssuesWire.newIssue(issue));
        return issueOf(call(IssuesProtocol.CREATE, parameters, access.token(), true));
    }

    /**
     * Changes an issue at the version read; sent once. Function {@code edit}.
     *
     * @param access The tracker's API and the token, lent for this call.
     * @param reference The issue.
     * @param changes The members it sets.
     * @param version The version read.
     * @return The issue as read back.
     * @throws FunctionNotSupported When the adapter does not serve {@code edit}; nothing is sent.
     * @throws ForgeIssuesRefused With a conflict, a refusal naming a member, or an unknown outcome.
     */
    public TrackerIssue edit(
            final ForgeAccess access,
            final String reference,
            final IssueChanges changes,
            final String version) {
        requireServes("edit");
        if (!IssuesProtocol.holds(changes)) {
            throw new IllegalArgumentException(
                    "An edit's changes are beyond the contract's bounds or name no reference");
        }
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("reference", IssuesProtocol.reference(reference));
        parameters.put("changes", IssuesWire.changes(changes));
        parameters.put("version", version);
        return issueOf(call(IssuesProtocol.EDIT, parameters, access.token(), true));
    }

    /**
     * Posts a Markdown comment to an issue; sent once. Function {@code comment}.
     *
     * @param access The tracker's API and the token, lent for this call.
     * @param reference The issue.
     * @param text The comment, at most 1 MiB.
     * @return The comment posted.
     * @throws FunctionNotSupported When the adapter does not serve {@code comment}.
     * @throws ForgeIssuesRefused When the tracker would not post it, or its outcome is unknown.
     */
    public IssueComment comment(
            final ForgeAccess access, final String reference, final String text) {
        requireServes("comment");
        if (!IssuesProtocol.fits(text)) {
            throw new IllegalArgumentException("A comment holds more than 1 MiB");
        }
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("reference", IssuesProtocol.reference(reference));
        parameters.put("text", text);
        final Map<String, Object> answer =
                call(IssuesProtocol.COMMENT, parameters, access.token(), true);
        return answered(
                "a comment",
                () ->
                        new IssueComment(
                                IssuesWire.text(answer, "id"),
                                IssuesWire.optionalText(answer, "url")));
    }

    /**
     * Reads one page of an issue's comments, oldest first; function {@code comment}.
     *
     * @param access The tracker's API and the token, lent for this call.
     * @param reference The issue.
     * @param cursor Where the page starts; {@code null} for the first.
     * @return The page.
     * @throws FunctionNotSupported When the adapter does not serve {@code comment}.
     * @throws ForgeIssuesRefused When the tracker would not answer.
     */
    public CommentPage issueComments(
            final ForgeAccess access, final String reference, final @Nullable String cursor) {
        requireServes("comment");
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("reference", IssuesProtocol.reference(reference));
        putCursor(parameters, "cursor", cursor);
        final Map<String, Object> answer =
                call(IssuesProtocol.COMMENTS, parameters, access.token(), false);
        final CommentPage page =
                answered(
                        "a page of comments",
                        () ->
                                new CommentPage(
                                        IssuesWire.each(answer, "comments", IssuesWire::comment),
                                        IssuesWire.optionalText(answer, "cursor")));
        long bytes = 0;
        for (final TrackerComment each : page.comments()) {
            bytes += each.body().getBytes(StandardCharsets.UTF_8).length;
        }
        bounded(bytes, page.cursor());
        return page;
    }

    /**
     * Reads one page of the issues on a scope's board, or of the scope's open issues not on its
     * board; function {@code board}.
     *
     * @param access The tracker's API and the token, lent for this call.
     * @param scope The board's scope, or for {@link BoardSide#UNLISTED} the repository.
     * @param which The board, or the open issues not on it.
     * @param board For {@link BoardSide#UNLISTED}, the board's scope; ignored otherwise.
     * @param cursor Where the page starts; {@code null} for the first.
     * @param since A read's change token, asked with on a first page; {@code null} for none.
     * @return The page.
     * @throws FunctionNotSupported When the adapter does not serve {@code board}.
     * @throws ForgeIssuesRefused When the tracker would not answer.
     */
    public IssuePage board(
            final ForgeAccess access,
            final String scope,
            final BoardSide which,
            final @Nullable String board,
            final @Nullable String cursor,
            final @Nullable String since) {
        requireServes("board");
        if (which == BoardSide.UNLISTED && board == null) {
            throw new IllegalArgumentException("An unlisted read names the board");
        }
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("scope", scope);
        parameters.put("which", IssuesWire.wire(which));
        if (board != null && which == BoardSide.UNLISTED) {
            parameters.put("board", board);
        }
        putCursor(parameters, "cursor", cursor);
        putCursor(parameters, "since", since);
        final Map<String, Object> answer =
                call(IssuesProtocol.BOARD, parameters, access.token(), false);
        final IssuePage page =
                answered(
                        "a page of issues",
                        () ->
                                new IssuePage(
                                        IssuesWire.each(answer, "issues", IssuesWire::issue),
                                        IssuesWire.optionalText(answer, "cursor"),
                                        flag(answer, "unchanged"),
                                        IssuesWire.optionalText(answer, "changes"),
                                        answer.get("fields") == null
                                                ? null
                                                : IssuesWire.each(
                                                        answer, "fields", IssuesWire::field)));
        long bytes = 0;
        for (final TrackerIssue each : page.issues()) {
            held(each);
            bytes += textBytes(each);
        }
        bounded(bytes, page.cursor());
        if (page.changes() != null && !IssuesProtocol.isCursor(page.changes())) {
            throw new BuildReaderException(forge() + " answered a change token beyond its bound");
        }
        return page;
    }

    /**
     * Writes up to 100 changes to a scope's board, each sent once and in order; function {@code
     * board}.
     *
     * @param access The tracker's API and the token, lent for this call.
     * @param scope The board's scope.
     * @param changes The changes, at most 100.
     * @return Each change's outcome, in the same order.
     * @throws FunctionNotSupported When the adapter does not serve {@code board}.
     * @throws ForgeIssuesRefused When the tracker would not answer at all.
     */
    public List<BoardOutcome> boardWrite(
            final ForgeAccess access, final String scope, final List<BoardChange> changes) {
        requireServes("board");
        if (changes.size() > IssuesProtocol.MAX_BOARD_CHANGES) {
            throw new IllegalArgumentException(
                    "More than " + IssuesProtocol.MAX_BOARD_CHANGES + " board changes");
        }
        for (final BoardChange each : changes) {
            IssuesProtocol.reference(each.reference());
        }
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("scope", scope);
        final List<Object> sent = new ArrayList<>();
        for (final BoardChange each : changes) {
            sent.add(IssuesWire.boardChange(each));
        }
        parameters.put("changes", sent);
        final Map<String, Object> answer =
                call(IssuesProtocol.BOARD_WRITE, parameters, access.token(), true);
        final List<BoardOutcome> outcomes =
                answered(
                        "the board's outcomes",
                        () -> IssuesWire.each(answer, "outcomes", IssuesWire::outcome));
        if (outcomes.size() != changes.size()) {
            throw new BuildReaderException(
                    forge() + " answered another number of outcomes than changes sent");
        }
        for (int at = 0; at < outcomes.size(); at++) {
            if (!outcomes.get(at).reference().equals(changes.get(at).reference())) {
                throw new BuildReaderException(
                        forge() + " answered the outcomes in another order than the changes");
            }
        }
        return List.copyOf(outcomes);
    }

    /**
     * Reads the scope's labels; function {@code labels}.
     *
     * @param access The tracker's API and the token, lent for this call.
     * @param scope The scope.
     * @return Its labels.
     * @throws FunctionNotSupported When the adapter does not serve {@code labels}.
     * @throws ForgeIssuesRefused When the tracker would not answer.
     */
    public List<IssueLabel> labels(final ForgeAccess access, final String scope) {
        requireServes("labels");
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("scope", scope);
        final Map<String, Object> answer =
                call(IssuesProtocol.LABELS, parameters, access.token(), false);
        return List.copyOf(
                answered(
                        "a list of labels",
                        () -> IssuesWire.each(answer, "labels", IssuesWire::label)));
    }

    /**
     * Adds a label to the scope, or answers the one already there; sent once. Function {@code
     * labels}.
     *
     * @param access The tracker's API and the token, lent for this call.
     * @param scope The scope.
     * @param label The label.
     * @return Whether this call added it.
     * @throws FunctionNotSupported When the adapter does not serve {@code labels}.
     * @throws ForgeIssuesRefused When the tracker would not add it, or its outcome is unknown.
     */
    public boolean addLabel(final ForgeAccess access, final String scope, final IssueLabel label) {
        requireServes("labels");
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("scope", scope);
        parameters.put("label", IssuesWire.label(label));
        final Map<String, Object> answer =
                call(IssuesProtocol.ADD_LABEL, parameters, access.token(), true);
        if (!(answer.get("added") instanceof Boolean added)) {
            throw new BuildReaderException(forge() + " answered no added label");
        }
        return added.booleanValue();
    }

    /**
     * Deletes the scope's label of that name, which every issue carrying it loses; sent once.
     * Function {@code label-edit}.
     *
     * @param access The tracker's API and the token, lent for this call.
     * @param scope The scope.
     * @param name The label's name.
     * @return Whether this call deleted it; {@code false} when the scope has no label of that name.
     * @throws FunctionNotSupported When the adapter does not serve {@code label-edit}.
     * @throws ForgeIssuesRefused When the tracker would not delete it, or its outcome is unknown.
     */
    public boolean deleteLabel(final ForgeAccess access, final String scope, final String name) {
        requireServes("label-edit");
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("scope", scope);
        parameters.put("name", name);
        final Map<String, Object> answer =
                call(IssuesProtocol.DELETE_LABEL, parameters, access.token(), true);
        if (!(answer.get("deleted") instanceof Boolean deleted)) {
            throw new BuildReaderException(forge() + " answered no deleted label");
        }
        return deleted.booleanValue();
    }

    /**
     * Updates the scope's label of that name, which every issue carrying it keeps; sent once.
     * Function {@code label-edit}.
     *
     * @param access The tracker's API and the token, lent for this call.
     * @param scope The scope.
     * @param name The label's name.
     * @param changes The members to set.
     * @return The label as the tracker holds it after the write; {@code null} when the scope has no
     *     label of that name.
     * @throws FunctionNotSupported When the adapter does not serve {@code label-edit}.
     * @throws ForgeIssuesRefused When the tracker would not update it, or its outcome is unknown; a
     *     new name the scope already has is {@link ForgeIssuesRefused.Reason#REFUSED} for the field
     *     {@code name}.
     */
    public @Nullable IssueLabel updateLabel(
            final ForgeAccess access,
            final String scope,
            final String name,
            final LabelChanges changes) {
        requireServes("label-edit");
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("scope", scope);
        parameters.put("name", name);
        parameters.put("changes", IssuesWire.labelChanges(changes));
        final Map<String, Object> answer =
                call(IssuesProtocol.UPDATE_LABEL, parameters, access.token(), true);
        final Object label = answer.get("label");
        return label == null ? null : answered("a label", () -> IssuesWire.label(label));
    }

    /**
     * Reads the account the lent token stands for; function {@code account}.
     *
     * @param access The tracker's API and the token, lent for this call.
     * @return The account.
     * @throws FunctionNotSupported When the adapter does not serve {@code account}.
     * @throws ForgeIssuesRefused When the tracker would not answer.
     */
    public ReviewAccount account(final ForgeAccess access) {
        requireServes("account");
        final Map<String, Object> answer =
                call(
                        IssuesProtocol.ACCOUNT,
                        parameters(access.api(), access.token()),
                        access.token(),
                        false);
        return answered(
                "an account",
                () ->
                        new ReviewAccount(
                                IssuesWire.text(answer, "id"), IssuesWire.text(answer, "login")));
    }

    /**
     * Asks how the tracker grants a token to a person's sign-in; function {@code sign-in}. No token
     * is lent: none exists yet.
     *
     * @param api The tracker's address.
     * @param clientId The client id the person's settings name, or {@code null}.
     * @return How the tracker grants a token.
     * @throws FunctionNotSupported When the adapter does not serve {@code sign-in}.
     */
    public SignInGrant signIn(final String api, final @Nullable String clientId) {
        requireServes("sign-in");
        final Map<String, Object> parameters = parameters(api, null);
        if (clientId != null) {
            parameters.put("clientId", clientId);
        }
        final Map<String, Object> answer = call(IssuesProtocol.SIGN_IN, parameters, null, false);
        return answered("a sign-in", () -> SignInGrant.of(answer));
    }

    private TrackerIssue issueOf(final Map<String, Object> answer) {
        return held(answered("an issue", () -> IssuesWire.issue(answer.get("issue"))));
    }

    /** An issue answered, if its text and every reference it names hold to the contract. */
    private TrackerIssue held(final TrackerIssue issue) {
        if (!IssuesProtocol.fits(issue.title(), issue.body())) {
            throw new BuildReaderException(forge() + " answered an issue beyond 1 MiB");
        }
        if (!IssuesProtocol.holds(issue)) {
            throw new BuildReaderException(forge() + " answered an issue naming no reference");
        }
        return issue;
    }

    private void bounded(final long bytes, final @Nullable String cursor) {
        if (bytes > IssuesProtocol.MAX_TEXT_BYTES) {
            throw new BuildReaderException(forge() + " answered a page beyond 1 MiB");
        }
        if (cursor != null && !IssuesProtocol.isCursor(cursor)) {
            throw new BuildReaderException(forge() + " answered a cursor beyond its bound");
        }
    }

    private static boolean flag(final Map<String, Object> answer, final String name) {
        if (!(answer.get(name) instanceof Boolean flag)) {
            throw new IllegalArgumentException(name + " is no boolean");
        }
        return flag.booleanValue();
    }

    private static long textBytes(final TrackerIssue issue) {
        return issue.body().getBytes(StandardCharsets.UTF_8).length
                + (long) issue.title().getBytes(StandardCharsets.UTF_8).length;
    }

    private static void putCursor(
            final Map<String, Object> parameters, final String name, final @Nullable String value) {
        if (value != null) {
            if (!IssuesProtocol.isCursor(value)) {
                throw new IllegalArgumentException(
                        "A " + name + " is plain text of 1 to 256 characters");
            }
            parameters.put(name, value);
        }
    }

    /** An answer of the wrong shape is the adapter's fault, never a refusal by the tracker. */
    private <T> T answered(final String what, final java.util.function.Supplier<T> read) {
        try {
            return read.get();
        } catch (IllegalArgumentException | NullPointerException ex) {
            throw new BuildReaderException(forge() + " answered something that is not " + what, ex);
        }
    }

    @Override
    RuntimeException outcomeUnknown() {
        return new ForgeIssuesRefused(ForgeIssuesRefused.Reason.WRITE_OUTCOME_UNKNOWN);
    }

    @Override
    @Nullable RuntimeException contractRefusal(
            final String errorName, final Map<String, Object> said, final @Nullable String token) {
        for (final ForgeIssuesRefused.Reason reason : ForgeIssuesRefused.Reason.values()) {
            if (IssuesProtocol.error(reason).equals(errorName)) {
                return switch (reason) {
                    case RATE_LIMITED ->
                            ForgeIssuesRefused.rateLimited(InstalledBuildReader.retryAfter(said));
                    case CONFLICT ->
                            ForgeIssuesRefused.conflict(
                                    plain(
                                            said.get("version"),
                                            IssuesProtocol.MAX_VERSION_CHARACTERS,
                                            "version",
                                            token));
                    case REFUSED ->
                            ForgeIssuesRefused.refused(
                                    plain(
                                            said.get("field"),
                                            AdapterText.MOST_FIELD,
                                            "field",
                                            token),
                                    made(said.get("reference"), token));
                    default -> new ForgeIssuesRefused(reason);
                };
            }
        }
        return null;
    }

    /** A refusal's text without the token and within its bound; else the answer is malformed. */
    private static String plain(
            final @Nullable Object given,
            final int most,
            final String what,
            final @Nullable String token) {
        if (given instanceof String text) {
            final String scrubbed = AdapterText.scrubbed(text, token);
            if (AdapterText.isPlain(scrubbed, most)) {
                return scrubbed;
            }
        }
        throw new BuildReaderException(what + " is plain text of at most " + most + " characters");
    }

    /** The reference a refused create made, absent or one as the contract takes it. */
    private static @Nullable String made(
            final @Nullable Object given, final @Nullable String token) {
        if (given == null) {
            return null;
        }
        if (given instanceof String text) {
            final String scrubbed = AdapterText.scrubbed(text, token);
            if (IssuesProtocol.isReference(scrubbed)) {
                return scrubbed;
            }
        }
        throw new BuildReaderException("reference is no issue's reference");
    }
}
