package org.fuin.porelo.build.api;

import static org.fuin.porelo.build.api.Parameters.accessAt;
import static org.fuin.porelo.build.api.Parameters.api;
import static org.fuin.porelo.build.api.Parameters.choice;
import static org.fuin.porelo.build.api.Parameters.optional;
import static org.fuin.porelo.build.api.Parameters.required;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;

/**
 * The adapter's side of {@link IssuesProtocol#INTERFACE}, served beside other services or alone.
 */
final class IssuesMethods {

    private static final String SERVICE = ForgeContracts.ISSUES.name();

    private static final String IFACE = IssuesProtocol.INTERFACE;

    private IssuesMethods() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Serves the issues contract on the adapter's server.
     *
     * @param server The adapter's one server.
     * @param reader What answers.
     * @param description The adapter's describe; a call to a function it does not name is answered
     *     {@code NotSupported} without calling the reader.
     */
    static void register(
            final VarlinkServer server,
            final IssuesReader reader,
            final AdapterDescription description) {
        server.serving(IFACE, BuildServer.idl(IFACE));

        server.method(
                IFACE,
                "SignIn",
                (parameters, replies) -> {
                    serving(description, "sign-in");
                    final String api = api(parameters);
                    final String clientId = optional(parameters, "clientId");
                    final SignInGrant grant =
                            answering("", false, () -> reader.signIn(api, clientId));
                    replies.last(grant.asMap());
                });

        server.method(
                IFACE,
                "Account",
                (parameters, replies) -> {
                    serving(description, "account");
                    final ForgeAccess access = accessAt(parameters);
                    final ReviewAccount account =
                            answering(access.token(), false, () -> reader.account(access));
                    replies.last(Map.of("id", account.id(), "login", account.login()));
                });

        server.method(
                IFACE,
                "Issue",
                (parameters, replies) -> {
                    serving(description, "read");
                    final ForgeAccess access = accessAt(parameters);
                    final String reference = reference(parameters);
                    final TrackerIssue issue =
                            answering(access.token(), false, () -> reader.issue(access, reference));
                    replies.last(Map.of("issue", answered(issue)));
                });

        server.method(
                IFACE,
                "Create",
                (parameters, replies) -> {
                    serving(description, "create");
                    final ForgeAccess access = accessAt(parameters);
                    final String scope = required(parameters, "scope");
                    final NewIssue issue =
                            shaped("issue", () -> IssuesWire.newIssue(parameters.get("issue")));
                    if (!IssuesProtocol.holds(issue)) {
                        throw invalid("issue");
                    }
                    final TrackerIssue created =
                            answering(
                                    access.token(),
                                    true,
                                    () -> reader.create(access, scope, issue));
                    replies.last(Map.of("issue", answered(created)));
                });

        server.method(
                IFACE,
                "Edit",
                (parameters, replies) -> {
                    serving(description, "edit");
                    final ForgeAccess access = accessAt(parameters);
                    final String reference = reference(parameters);
                    final String version = required(parameters, "version");
                    final IssueChanges changes =
                            shaped("changes", () -> IssuesWire.changes(parameters.get("changes")));
                    if (!IssuesProtocol.holds(changes)) {
                        throw invalid("changes");
                    }
                    final TrackerIssue edited =
                            answering(
                                    access.token(),
                                    true,
                                    () -> reader.edit(access, reference, changes, version));
                    replies.last(Map.of("issue", answered(edited)));
                });

        server.method(
                IFACE,
                "Comment",
                (parameters, replies) -> {
                    serving(description, "comment");
                    final ForgeAccess access = accessAt(parameters);
                    final String reference = reference(parameters);
                    final String text = required(parameters, "text");
                    if (!IssuesProtocol.fits(text)) {
                        throw invalid("text");
                    }
                    final IssueComment posted =
                            answering(
                                    access.token(),
                                    true,
                                    () -> reader.comment(access, reference, text));
                    final Map<String, Object> answer = new LinkedHashMap<>();
                    answer.put("id", posted.id());
                    if (posted.url() != null) {
                        answer.put("url", posted.url());
                    }
                    replies.last(answer);
                });

        server.method(
                IFACE,
                "Comments",
                (parameters, replies) -> {
                    serving(description, "comment");
                    final ForgeAccess access = accessAt(parameters);
                    final String reference = reference(parameters);
                    final String cursor = cursor(parameters, "cursor");
                    final CommentPage page =
                            answering(
                                    access.token(),
                                    false,
                                    () -> reader.issueComments(access, reference, cursor));
                    final List<Object> comments = new ArrayList<>();
                    for (final TrackerComment each : page.comments()) {
                        comments.add(IssuesWire.comment(each));
                    }
                    final Map<String, Object> answer = new LinkedHashMap<>();
                    answer.put("comments", comments);
                    if (page.cursor() != null) {
                        answer.put("cursor", answeredCursor(page.cursor()));
                    }
                    replies.last(answer);
                });

        server.method(
                IFACE,
                "Board",
                (parameters, replies) -> {
                    serving(description, "board");
                    final ForgeAccess access = accessAt(parameters);
                    final String scope = required(parameters, "scope");
                    final BoardSide which = choice(parameters, "which", BoardSide.class);
                    final String board = optional(parameters, "board");
                    if (which == BoardSide.UNLISTED && board == null) {
                        throw invalid("board");
                    }
                    final String cursor = cursor(parameters, "cursor");
                    final String since = cursor(parameters, "since");
                    final IssuePage page =
                            answering(
                                    access.token(),
                                    false,
                                    () -> reader.board(access, scope, which, board, cursor, since));
                    final List<Object> issues = new ArrayList<>();
                    for (final TrackerIssue each : page.issues()) {
                        issues.add(answered(each));
                    }
                    final Map<String, Object> answer = new LinkedHashMap<>();
                    answer.put("issues", issues);
                    if (page.cursor() != null) {
                        answer.put("cursor", answeredCursor(page.cursor()));
                    }
                    answer.put("unchanged", Boolean.valueOf(page.unchanged()));
                    if (page.changes() != null) {
                        answer.put("changes", answeredCursor(page.changes()));
                    }
                    if (page.fields() != null) {
                        final List<Object> fields = new ArrayList<>();
                        for (final BoardField each : page.fields()) {
                            fields.add(IssuesWire.field(each));
                        }
                        answer.put("fields", fields);
                    }
                    replies.last(answer);
                });

        server.method(
                IFACE,
                "BoardWrite",
                (parameters, replies) -> {
                    serving(description, "board");
                    final ForgeAccess access = accessAt(parameters);
                    final String scope = required(parameters, "scope");
                    final List<BoardChange> changes =
                            shaped(
                                    "changes",
                                    () ->
                                            IssuesWire.each(
                                                    parameters,
                                                    "changes",
                                                    IssuesWire::boardChange));
                    for (final BoardChange each : changes) {
                        if (!IssuesProtocol.isReference(each.reference())) {
                            throw invalid("changes");
                        }
                    }
                    if (changes.size() > IssuesProtocol.MAX_BOARD_CHANGES) {
                        throw Dispatch.failed(
                                IFACE,
                                "More than "
                                        + IssuesProtocol.MAX_BOARD_CHANGES
                                        + " board changes in one call");
                    }
                    final List<BoardOutcome> outcomes =
                            answering(
                                    access.token(),
                                    true,
                                    () -> reader.boardWrite(access, scope, changes));
                    final List<Object> answer = new ArrayList<>();
                    for (final BoardOutcome each : outcomes) {
                        answer.add(IssuesWire.outcome(each));
                    }
                    replies.last(Map.of("outcomes", answer));
                });

        server.method(
                IFACE,
                "Labels",
                (parameters, replies) -> {
                    serving(description, "labels");
                    final ForgeAccess access = accessAt(parameters);
                    final String scope = required(parameters, "scope");
                    final List<IssueLabel> labels =
                            answering(access.token(), false, () -> reader.labels(access, scope));
                    final List<Object> answer = new ArrayList<>();
                    for (final IssueLabel each : labels) {
                        answer.add(IssuesWire.label(each));
                    }
                    replies.last(Map.of("labels", answer));
                });

        server.method(
                IFACE,
                "AddLabel",
                (parameters, replies) -> {
                    serving(description, "labels");
                    final ForgeAccess access = accessAt(parameters);
                    final String scope = required(parameters, "scope");
                    final IssueLabel label =
                            shaped("label", () -> IssuesWire.label(parameters.get("label")));
                    final Boolean added =
                            answering(
                                    access.token(),
                                    true,
                                    () -> Boolean.valueOf(reader.addLabel(access, scope, label)));
                    replies.last(Map.of("added", added));
                });

        server.method(
                IFACE,
                "DeleteLabel",
                (parameters, replies) -> {
                    serving(description, "label-edit");
                    final ForgeAccess access = accessAt(parameters);
                    final String scope = required(parameters, "scope");
                    final String name = required(parameters, "name");
                    final Boolean deleted =
                            answering(
                                    access.token(),
                                    true,
                                    () -> Boolean.valueOf(reader.deleteLabel(access, scope, name)));
                    replies.last(Map.of("deleted", deleted));
                });

        server.method(
                IFACE,
                "UpdateLabel",
                (parameters, replies) -> {
                    serving(description, "label-edit");
                    final ForgeAccess access = accessAt(parameters);
                    final String scope = required(parameters, "scope");
                    final String name = required(parameters, "name");
                    final LabelChanges changes =
                            shaped(
                                    "changes",
                                    () -> IssuesWire.labelChanges(parameters.get("changes")));
                    final Optional<IssueLabel> updated =
                            answering(
                                    access.token(),
                                    true,
                                    () ->
                                            Optional.ofNullable(
                                                    reader.updateLabel(
                                                            access, scope, name, changes)));
                    final Map<String, Object> answer = new LinkedHashMap<>();
                    updated.ifPresent(label -> answer.put("label", IssuesWire.label(label)));
                    replies.last(answer);
                });
    }

    /**
     * A class that serves review and issues answers {@code account} and {@code sign-in} once, for
     * both, and refuses as the review contract does: a refusal the issues contract names alike
     * travels as its own, any other as the adapter's failure.
     */
    private static RuntimeException sharedRefusal(final ForgeReviewRefused ex) {
        for (final ForgeIssuesRefused.Reason reason : ForgeIssuesRefused.Reason.values()) {
            if (reason.wire().equals(ex.reason().wire())) {
                return reason == ForgeIssuesRefused.Reason.RATE_LIMITED
                        ? ForgeIssuesRefused.rateLimited(ex.retryAfterSeconds())
                        : new ForgeIssuesRefused(reason);
            }
        }
        return new IllegalStateException(
                "The adapter answered an issues call with the review contract's "
                        + ex.reason().wire());
    }

    private static void serving(final AdapterDescription description, final String function) {
        BuildServer.serving(description, SERVICE, function);
    }

    /** A refusal's text, without the token and within its bound, or the adapter's failure. */
    private static String plain(
            final @Nullable String text, final int most, final String what, final String token) {
        final String scrubbed = AdapterText.scrubbed(String.valueOf(text), token);
        if (text == null || !AdapterText.isPlain(scrubbed, most)) {
            throw Dispatch.failed(
                    IFACE,
                    "The adapter refused with a "
                            + what
                            + " that is no plain text of at most "
                            + most
                            + " characters");
        }
        return scrubbed;
    }

    /** A reference parameter, which must be one as the contract takes it. */
    private static String reference(final Map<String, Object> parameters) {
        final String reference = required(parameters, "reference");
        if (!IssuesProtocol.isReference(reference)) {
            throw invalid("reference");
        }
        return reference;
    }

    /** A cursor or change token the call may give: plain text of at most 256 characters. */
    private static @Nullable String cursor(
            final Map<String, Object> parameters, final String name) {
        final String cursor = optional(parameters, name);
        if (cursor != null && !IssuesProtocol.isCursor(cursor)) {
            throw invalid(name);
        }
        return cursor;
    }

    /** An issue the reader answered, on the wire if it holds to the contract's bounds. */
    private static Map<String, Object> answered(final TrackerIssue issue) {
        if (!IssuesProtocol.fits(issue.title(), issue.body())) {
            throw Dispatch.failed(IFACE, "The adapter answered an issue beyond 1 MiB");
        }
        if (!IssuesProtocol.holds(issue)) {
            throw Dispatch.failed(IFACE, "The adapter answered an issue naming no reference");
        }
        return IssuesWire.issue(issue);
    }

    /** A cursor or change token the reader answered, if it holds to the contract's bound. */
    private static String answeredCursor(final String cursor) {
        if (!IssuesProtocol.isCursor(cursor)) {
            throw Dispatch.failed(IFACE, "The adapter answered a cursor beyond its bound");
        }
        return cursor;
    }

    private static VarlinkException invalid(final String name) {
        return new VarlinkException(Parameters.INVALID, Map.of("parameter", name));
    }

    /** A structured parameter of the wrong shape is the caller's, answered InvalidParameter. */
    private static <T> T shaped(final String name, final Supplier<T> read) {
        try {
            return read.get();
        } catch (IllegalArgumentException | NullPointerException ex) {
            throw new VarlinkException(Parameters.INVALID, Map.of("parameter", name));
        }
    }

    /**
     * A refusal travels as the contract's error of that name, carrying only what it declares; any
     * other failure as {@code Failed}, without the token. A read cannot have an unknown outcome:
     * {@code WriteOutcomeUnknown} from one is the adapter's failure.
     */
    private static <T> T answering(
            final String token, final boolean writes, final Supplier<T> call) {
        try {
            try {
                return call.get();
            } catch (ForgeReviewRefused ex) {
                throw sharedRefusal(ex);
            }
        } catch (FunctionNotSupported ex) {
            throw BuildServer.notSupported(SERVICE, ex.function());
        } catch (ForgeIssuesRefused ex) {
            if (!writes
                    && (ex.reason() == ForgeIssuesRefused.Reason.WRITE_OUTCOME_UNKNOWN
                            || ex.reason() == ForgeIssuesRefused.Reason.CONFLICT)) {
                throw Dispatch.failed(
                        IFACE, "The adapter answered a read with " + ex.reason().wire());
            }
            final Map<String, Object> said = new LinkedHashMap<>();
            switch (ex.reason()) {
                case RATE_LIMITED -> said.put("retryAfter", Long.valueOf(ex.retryAfterSeconds()));
                case CONFLICT ->
                        said.put(
                                "version",
                                plain(
                                        ex.version(),
                                        IssuesProtocol.MAX_VERSION_CHARACTERS,
                                        "version",
                                        token));
                case REFUSED -> {
                    said.put("field", plain(ex.field(), AdapterText.MOST_FIELD, "field", token));
                    if (ex.reference() != null) {
                        final String made = AdapterText.scrubbed(ex.reference(), token);
                        if (!IssuesProtocol.isReference(made)) {
                            throw Dispatch.failed(
                                    IFACE, "The adapter refused with a reference that is none");
                        }
                        said.put("reference", made);
                    }
                }
                default -> {}
            }
            throw new VarlinkException(IssuesProtocol.error(ex.reason()), said);
        } catch (VarlinkException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw Dispatch.failed(IFACE, ex, token);
        }
    }
}
