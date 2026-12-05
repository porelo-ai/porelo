package org.fuin.porelo.build.api;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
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
                (parameters, replies) -> {
                    serving(description, "account");
                    final ReviewAccount account =
                            answering(() -> reader.account(access(parameters)));
                    replies.last(Map.of("id", account.id(), "login", account.login()));
                });

        server.method(
                ReviewProtocol.INTERFACE,
                "SignIn",
                (parameters, replies) -> {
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
                (parameters, replies) -> {
                    final String url = required(parameters, "url");
                    replies.last(
                            answering(() -> reader.pullRequest(access(parameters), url)).asMap());
                });

        server.method(
                ReviewProtocol.INTERFACE,
                "PullRequestOf",
                (parameters, replies) -> {
                    final String upstream = required(parameters, "upstream");
                    final String branch = required(parameters, "branch");
                    final String url =
                            answering(
                                    () ->
                                            reader.pullRequestOf(
                                                    access(parameters), upstream, branch));
                    final Map<String, Object> answer = new LinkedHashMap<>();
                    if (url != null) {
                        answer.put("url", url);
                    }
                    replies.last(answer);
                });

        server.method(
                ReviewProtocol.INTERFACE,
                "Comments",
                (parameters, replies) -> {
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
                (parameters, replies) -> {
                    serving(description, "open");
                    final String upstream = required(parameters, "upstream");
                    final String branch = required(parameters, "branch");
                    final Object title = parameters.get("title");
                    final PullRequest opened =
                            answering(
                                    () ->
                                            reader.open(
                                                    access(parameters),
                                                    upstream,
                                                    branch,
                                                    title == null ? null : String.valueOf(title)));
                    final Map<String, Object> answer = new LinkedHashMap<>();
                    answer.put("url", opened.url());
                    answer.put("opened", Boolean.valueOf(opened.opened()));
                    replies.last(answer);
                });

        server.method(
                ReviewProtocol.INTERFACE,
                "Post",
                (parameters, replies) -> {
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
                (parameters, replies) -> {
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
                (parameters, replies) -> {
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
                (parameters, replies) -> {
                    serving(description, "merge");
                    final String url = required(parameters, "url");
                    final String head = required(parameters, "head");
                    replies.last(
                            Map.of(
                                    "mergeCommit",
                                    answering(() -> reader.merge(access(parameters), url, head))));
                });
    }

    private static final String SERVICE = ForgeContracts.REVIEW.name();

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

    private static ForgeAccess access(final Map<String, Object> parameters) {
        try {
            return new ForgeAccess(text(parameters.get("api")), text(parameters.get("token")));
        } catch (IllegalArgumentException ex) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "token"));
        }
    }

    private static String required(final Map<String, Object> parameters, final String name) {
        final String value = text(parameters.get(name));
        if (value.isBlank()) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", name));
        }
        return value;
    }

    private static String text(final @Nullable Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
