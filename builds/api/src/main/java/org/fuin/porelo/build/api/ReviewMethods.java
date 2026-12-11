package org.fuin.porelo.build.api;

import static org.fuin.porelo.build.api.Parameters.access;
import static org.fuin.porelo.build.api.Parameters.accessAt;
import static org.fuin.porelo.build.api.Parameters.optional;
import static org.fuin.porelo.build.api.Parameters.required;
import static org.fuin.porelo.build.api.Parameters.text;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;

/** The adapter's side of {@link ReviewProtocol#INTERFACE}, served beside the build contract. */
final class ReviewMethods {

    private ReviewMethods() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Serves the review contract on a server that already serves the build contract.
     *
     * @param server The adapter's one server.
     * @param reader What answers.
     * @param description The adapter's describe; a call to a function it does not name is answered
     *     {@code NotSupported} without calling the reader.
     */
    static void register(
            final VarlinkServer server,
            final ReviewReader reader,
            final AdapterDescription description) {
        server.serving(ReviewProtocol.INTERFACE, BuildServer.idl(ReviewProtocol.INTERFACE));

        server.method(
                ReviewProtocol.INTERFACE,
                "Account",
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    serving(description, "account");
                    final ReviewAccount account =
                            answering(() -> reader.account(access(parameters)));
                    replies.last(Map.of("id", account.id(), "login", account.login()));
                });

        server.method(
                ReviewProtocol.INTERFACE,
                "SignIn",
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    serving(description, "sign-in");
                    final String api = text(parameters.get("api"));
                    final Object client = parameters.get("clientId");
                    replies.last(
                            answering(
                                            () ->
                                                    reader.signIn(
                                                            api,
                                                            client == null
                                                                    ? null
                                                                    : String.valueOf(client)))
                                    .asMap());
                });

        server.method(
                ReviewProtocol.INTERFACE,
                "PullRequest",
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    final String url = required(parameters, "url");
                    replies.last(
                            answering(() -> reader.pullRequest(access(parameters), url)).asMap());
                });

        server.method(
                ReviewProtocol.INTERFACE,
                "PullRequestOf",
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    final ForgeAccess access = access(parameters);
                    final String upstream = upstream(parameters, access);
                    final String branch = required(parameters, "branch");
                    final String from = optional(parameters, "from");
                    final String url =
                            answering(() -> reader.pullRequestOf(access, upstream, branch, from));
                    final Map<String, Object> answer = new LinkedHashMap<>();
                    if (url != null) {
                        answer.put("url", url);
                    }
                    replies.last(answer);
                });

        server.method(
                ReviewProtocol.INTERFACE,
                "Comments",
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    final String url = required(parameters, "url");
                    final Object cursor = parameters.get("cursor");
                    final ConversationPage page =
                            answering(
                                    () ->
                                            reader.comments(
                                                    access(parameters),
                                                    url,
                                                    cursor == null
                                                            ? null
                                                            : String.valueOf(cursor)));
                    final Map<String, Object> answer = new LinkedHashMap<>();
                    answer.put("document", new String(page.document(), StandardCharsets.UTF_8));
                    if (page.cursor() != null) {
                        answer.put("cursor", page.cursor());
                    }
                    replies.last(answer);
                });

        server.method(
                ReviewProtocol.INTERFACE,
                "OpenPullRequest",
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    serving(description, "open");
                    final ForgeAccess access = access(parameters);
                    final String upstream = upstream(parameters, access);
                    final String branch = required(parameters, "branch");
                    final Object title = parameters.get("title");
                    final String from = optional(parameters, "from");
                    final String body = written(parameters, "body");
                    final PullRequest opened =
                            answering(
                                    () ->
                                            reader.open(
                                                    access,
                                                    upstream,
                                                    branch,
                                                    title == null ? null : String.valueOf(title),
                                                    from,
                                                    body));
                    final Map<String, Object> answer = new LinkedHashMap<>();
                    answer.put("url", opened.url());
                    answer.put("opened", Boolean.valueOf(opened.opened()));
                    replies.last(answer);
                });

        server.method(
                ReviewProtocol.INTERFACE,
                "Post",
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    if (!(parameters.get("opens") instanceof Boolean opens)) {
                        throw new VarlinkException(
                                "org.varlink.service.InvalidParameter",
                                Map.of("parameter", "opens"));
                    }
                    serving(description, opens ? "thread-open" : "comment");
                    final String url = required(parameters, "url");
                    final String document = required(parameters, "document");
                    replies.last(
                            Map.of(
                                    "thread",
                                    answering(
                                            () ->
                                                    reader.post(
                                                            access(parameters),
                                                            url,
                                                            document,
                                                            opens))));
                });

        server.method(
                ReviewProtocol.INTERFACE,
                "Resolve",
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    serving(description, "thread-resolve");
                    final String url = required(parameters, "url");
                    final String thread = required(parameters, "thread");
                    answering(
                            () -> {
                                reader.resolve(access(parameters), url, thread);
                                return thread;
                            });
                    replies.last(Map.of());
                });

        server.method(
                ReviewProtocol.INTERFACE,
                "Approve",
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    serving(description, "approve");
                    final String url = required(parameters, "url");
                    final String head = required(parameters, "head");
                    answering(
                            () -> {
                                reader.approve(access(parameters), url, head);
                                return head;
                            });
                    replies.last(Map.of());
                });

        server.method(
                ReviewProtocol.INTERFACE,
                "Merge",
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    serving(description, "merge");
                    final String url = required(parameters, "url");
                    final String head = required(parameters, "head");
                    replies.last(
                            Map.of(
                                    "mergeCommit",
                                    answering(() -> reader.merge(access(parameters), url, head))));
                });

        server.method(
                ReviewProtocol.INTERFACE,
                "PullRequests",
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    serving(description, "list");
                    final ForgeAccess access = accessAt(parameters);
                    final String upstream = upstream(parameters, access);
                    final ReviewFacts.State state =
                            Parameters.choice(parameters, "state", ReviewFacts.State.class);
                    final String author = optional(parameters, "author");
                    final String cursor = optional(parameters, "cursor");
                    final PullRequestPage page =
                            answering(
                                    access.token(),
                                    () ->
                                            reader.pullRequests(
                                                    access, upstream, state, author, cursor));
                    final List<Object> rows = new ArrayList<>();
                    for (final PullRequestRow row : page.pullRequests()) {
                        if (row.number() <= 0) {
                            throw Dispatch.failed(
                                    ReviewProtocol.INTERFACE,
                                    "The adapter answered a pull request number that is not"
                                            + " positive");
                        }
                        final Map<String, Object> each = new LinkedHashMap<>();
                        each.put("url", row.url());
                        each.put("number", Long.valueOf(row.number()));
                        each.put("title", row.title());
                        each.put("head", row.head());
                        each.put("state", row.state().wire());
                        row.opening().putInto(each);
                        rows.add(each);
                    }
                    final Map<String, Object> answer = new LinkedHashMap<>();
                    answer.put("pullRequests", rows);
                    if (page.cursor() != null) {
                        answer.put("cursor", page.cursor());
                    }
                    replies.last(answer);
                });

        server.method(
                ReviewProtocol.INTERFACE,
                "Close",
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    serving(description, "close");
                    final ForgeAccess access = accessAt(parameters);
                    final String url = required(parameters, "url");
                    final String comment = written(parameters, "comment");
                    answering(
                            access.token(),
                            () -> {
                                reader.close(access, url, comment);
                                return url;
                            });
                    replies.last(Map.of());
                });

        server.method(
                ReviewProtocol.INTERFACE,
                "Fork",
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    serving(description, "fork");
                    final ForgeAccess access = accessAt(parameters);
                    final String upstream = upstream(parameters, access);
                    final ForkedRepository fork =
                            answering(access.token(), () -> reader.fork(access, upstream));
                    final Map<String, Object> answer = new LinkedHashMap<>();
                    answer.put(
                            "repository",
                            Dispatch.https(ReviewProtocol.INTERFACE, fork.repository()));
                    answer.put("forked", Boolean.valueOf(fork.forked()));
                    replies.last(answer);
                });
    }

    private static final ServiceContract SERVICE = ForgeContracts.REVIEW;

    /**
     * The repository a call names, refused as {@code Failed} before the reader is asked when it
     * lies on another host than the call's api, so the lent token never reaches another host.
     */
    private static String upstream(final Map<String, Object> parameters, final ForgeAccess access) {
        final String upstream = required(parameters, "upstream");
        if (!AdapterText.sameHost(access.api(), upstream)) {
            throw Dispatch.failed(
                    ReviewProtocol.INTERFACE, "The upstream lies on another host than api");
        }
        return upstream;
    }

    /** A body or a comment, held to the rules of a post's document: UTF-8, at most 1 MiB. */
    private static @Nullable String written(
            final Map<String, Object> parameters, final String name) {
        final String text = optional(parameters, name);
        if (text != null && !AdapterText.isWritable(text)) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", name));
        }
        return text;
    }

    private static void serving(final AdapterDescription description, final String function) {
        BuildServer.serving(description, SERVICE, function);
    }

    /** A refusal travels as the contract's error of that name, carrying only what it declares. */
    private static <T> T answering(final Supplier<T> call) {
        try {
            return call.get();
        } catch (FunctionNotSupported ex) {
            throw BuildServer.notSupported(SERVICE, ex.function());
        } catch (ForgeReviewRefused ex) {
            final Map<String, Object> said = new LinkedHashMap<>();
            if (ex.reason() == ForgeReviewRefused.Reason.RATE_LIMITED) {
                said.put("retryAfter", Long.valueOf(ex.retryAfterSeconds()));
            }
            if (ex.reason() == ForgeReviewRefused.Reason.NOT_IN_PROFILE && !ex.field().isEmpty()) {
                said.put("field", ex.field());
            }
            if (ex.reason() == ForgeReviewRefused.Reason.HEAD_MOVED) {
                said.put("head", ex.field());
            }
            throw new VarlinkException(ReviewProtocol.error(ex.reason()), said);
        }
    }

    /**
     * As {@link #answering(Supplier)}, and any other failure answered as {@code Failed} without the
     * token, for the list, close and fork functions.
     */
    private static <T> T answering(final String token, final Supplier<T> call) {
        try {
            return answering(call);
        } catch (VarlinkException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw Dispatch.failed(ReviewProtocol.INTERFACE, ex, token);
        }
    }
}
