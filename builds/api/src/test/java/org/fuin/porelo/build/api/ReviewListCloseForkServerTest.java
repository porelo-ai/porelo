package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The review contract's list, close and fork functions, through the server with a stand-in. */
class ReviewListCloseForkServerTest {

    private static final String API = "https://forge.example/";

    private static final String UPSTREAM = "https://forge.example/owner/name";

    @TempDir Path directory;

    @Test
    void eachCallIsAnsweredAsTheReaderSaid() throws IOException {
        final Lister reader = new Lister(Set.of("read", "list", "close", "fork"));
        try (BuildServer server = new BuildServer(reader, directory.resolve("r.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                final Map<String, Object> first =
                        client.call(ReviewProtocol.PULL_REQUESTS, list("merged", null));
                assertThat(first)
                        .as("the first page names where the next starts")
                        .containsEntry("cursor", "2");
                assertThat(first.get("pullRequests"))
                        .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
                        .hasSize(1);
                final Map<?, ?> row = (Map<?, ?>) ((List<?>) first.get("pullRequests")).get(0);
                assertThat(row.keySet().stream().map(String::valueOf).toList())
                        .containsExactlyInAnyOrder(
                                "url",
                                "number",
                                "title",
                                "head",
                                "state",
                                "author",
                                "authorId",
                                "branch",
                                "sourceOwner",
                                "baseBranch",
                                "openedAt");
                assertThat(row.get("author")).isEqualTo("mia");
                assertThat(row.get("authorId")).isEqualTo("77");
                assertThat(row.get("branch")).isEqualTo("porelo-card-mia");
                assertThat(row.get("sourceOwner")).isEqualTo("mia");
                assertThat(row.get("baseBranch")).isEqualTo("main");
                assertThat(row.get("openedAt")).isEqualTo("2026-11-01T09:00:00Z");
                assertThat(row.get("url")).isEqualTo(UPSTREAM + "/pull/3");
                assertThat(row.get("number"))
                        .asInstanceOf(
                                org.assertj.core.api.InstanceOfAssertFactories.type(Number.class))
                        .extracting(Number::longValue)
                        .isEqualTo(3L);
                assertThat(row.get("title")).isEqualTo("A title");
                assertThat(row.get("head")).isEqualTo("porelo/t");
                assertThat(row.get("state")).isEqualTo("merged");
                assertThat(client.call(ReviewProtocol.PULL_REQUESTS, list("open", "2")))
                        .as("the last page has no cursor")
                        .isEqualTo(Map.of("pullRequests", List.of()));
                assertThat(
                                client.call(
                                        ReviewProtocol.CLOSE,
                                        access(Map.of("url", UPSTREAM + "/pull/3"))))
                        .isEqualTo(Map.of());
                assertThat(
                                client.call(
                                        ReviewProtocol.CLOSE,
                                        access(
                                                Map.of(
                                                        "url",
                                                        UPSTREAM + "/pull/4",
                                                        "comment",
                                                        "Declined."))))
                        .isEqualTo(Map.of());
                assertThat(client.call(ReviewProtocol.FORK, access(Map.of("upstream", UPSTREAM))))
                        .isEqualTo(
                                Map.of(
                                        "repository",
                                        "https://forge.example/me/name",
                                        "forked",
                                        Boolean.TRUE));
                assertThatThrownBy(
                                () ->
                                        client.call(
                                                ReviewProtocol.PULL_REQUESTS, list("other", null)))
                        .as("a state the contract does not know is refused before the reader")
                        .isInstanceOfSatisfying(
                                VarlinkException.class,
                                refused ->
                                        assertThat(refused.getParameters())
                                                .containsEntry("parameter", "state"));
            }
        }
        assertThat(reader.called)
                .containsExactly(
                        "list MERGED null null",
                        "list OPEN null 2",
                        "close " + UPSTREAM + "/pull/3 null",
                        "close " + UPSTREAM + "/pull/4 Declined.",
                        "fork " + UPSTREAM);
    }

    @Test
    void anUpstreamOnAnotherHostThanTheApiIsFailedAndTheReaderIsNeverCalled() throws IOException {
        final Lister reader = new Lister(Set.of("read", "open", "list", "close", "fork"));
        try (BuildServer server = new BuildServer(reader, directory.resolve("r.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                for (final String elsewhere :
                        List.of(
                                "https://other.example/owner/name",
                                "git@other.example:owner/name.git",
                                "ssh://git@other.example/owner/name.git",
                                "not an address")) {
                    final Map<String, Map<String, Object>> calls = new LinkedHashMap<>();
                    calls.put(
                            ReviewProtocol.PULL_REQUEST_OF,
                            access(Map.of("upstream", elsewhere, "branch", "porelo/t")));
                    calls.put(
                            ReviewProtocol.OPEN_PULL_REQUEST,
                            access(Map.of("upstream", elsewhere, "branch", "porelo/t")));
                    calls.put(
                            ReviewProtocol.PULL_REQUESTS,
                            access(Map.of("upstream", elsewhere, "state", "open")));
                    calls.put(ReviewProtocol.FORK, access(Map.of("upstream", elsewhere)));
                    for (final Map.Entry<String, Map<String, Object>> call : calls.entrySet()) {
                        assertThatThrownBy(() -> client.call(call.getKey(), call.getValue()))
                                .as("%s for %s", call.getKey(), elsewhere)
                                .isInstanceOfSatisfying(
                                        VarlinkException.class,
                                        refused ->
                                                assertThat(refused.getErrorName())
                                                        .isEqualTo(
                                                                "org.fuin.porelo.Review2.Failed"));
                    }
                }
                assertThat(
                                client.call(
                                        ReviewProtocol.FORK,
                                        access(Map.of("upstream", "git@FORGE.example:owner/name"))))
                        .as("git's short form on the api's host, in any case, is the same host")
                        .containsEntry("forked", Boolean.TRUE);
            }
        }
        assertThat(reader.called)
                .as("only the call on the api's host reached the reader")
                .containsExactly("fork git@FORGE.example:owner/name");
    }

    @Test
    void aBodyOrACommentPastAPostsBoundIsRefusedBeforeTheReader() throws IOException {
        final Lister reader = new Lister(Set.of("read", "open", "list", "close", "fork"));
        final String past = "x".repeat(ReviewProtocol.MOST_PAGE_BYTES + 1);
        try (BuildServer server = new BuildServer(reader, directory.resolve("r.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                assertThatThrownBy(
                                () ->
                                        client.call(
                                                ReviewProtocol.CLOSE,
                                                access(
                                                        Map.of(
                                                                "url",
                                                                UPSTREAM + "/pull/3",
                                                                "comment",
                                                                past))))
                        .isInstanceOfSatisfying(
                                VarlinkException.class,
                                refused ->
                                        assertThat(refused.getParameters())
                                                .containsEntry("parameter", "comment"));
                assertThatThrownBy(
                                () ->
                                        client.call(
                                                ReviewProtocol.OPEN_PULL_REQUEST,
                                                access(
                                                        Map.of(
                                                                "upstream",
                                                                UPSTREAM,
                                                                "branch",
                                                                "porelo/t",
                                                                "body",
                                                                past))))
                        .isInstanceOfSatisfying(
                                VarlinkException.class,
                                refused ->
                                        assertThat(refused.getParameters())
                                                .containsEntry("parameter", "body"));
            }
        }
        assertThat(reader.called).as("the reader was never called").isEmpty();
    }

    @Test
    void aFunctionTheDescribeLeavesOutIsAnsweredNotSupportedAndTheReaderIsNeverCalled()
            throws IOException {
        final Lister reader = new Lister(Set.of("read"));
        try (BuildServer server = new BuildServer(reader, directory.resolve("r.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                final Map<String, Map<String, Object>> calls = new LinkedHashMap<>();
                calls.put(ReviewProtocol.PULL_REQUESTS, list("open", null));
                calls.put(ReviewProtocol.CLOSE, access(Map.of("url", UPSTREAM + "/pull/3")));
                calls.put(ReviewProtocol.FORK, access(Map.of("upstream", UPSTREAM)));
                final List<String> functions = List.of("list", "close", "fork");
                int index = 0;
                for (final Map.Entry<String, Map<String, Object>> call : calls.entrySet()) {
                    final String function = functions.get(index++);
                    assertThatThrownBy(() -> client.call(call.getKey(), call.getValue()))
                            .as(call.getKey())
                            .isInstanceOfSatisfying(
                                    VarlinkException.class,
                                    refused -> {
                                        assertThat(refused.getErrorName())
                                                .isEqualTo(ReviewProtocol.NOT_SUPPORTED);
                                        assertThat(refused.getParameters())
                                                .containsEntry("function", function);
                                    });
                }
            }
        }
        assertThat(reader.called).as("the reader was never called").isEmpty();
    }

    @Test
    void aRefusalReachesTheWireUnderItsErrorNameAndALostCloseIsWriteOutcomeUnknown()
            throws IOException {
        try (BuildServer server =
                new BuildServer(
                        new Lister(Set.of("read", "list", "close", "fork")),
                        directory.resolve("r.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                assertThatThrownBy(
                                () ->
                                        client.call(
                                                ReviewProtocol.CLOSE,
                                                access(Map.of("url", UPSTREAM + "/pull/lost"))))
                        .isInstanceOfSatisfying(
                                VarlinkException.class,
                                refused ->
                                        assertThat(refused.getErrorName())
                                                .isEqualTo(
                                                        "org.fuin.porelo.Review2.WriteOutcomeUnknown"));
                assertThatThrownBy(
                                () ->
                                        client.call(
                                                ReviewProtocol.FORK,
                                                access(Map.of("upstream", UPSTREAM + "-unknown"))))
                        .isInstanceOfSatisfying(
                                VarlinkException.class,
                                refused ->
                                        assertThat(refused.getErrorName())
                                                .isEqualTo(
                                                        "org.fuin.porelo.Review2.NoSuchRepository"));
                assertThatThrownBy(
                                () ->
                                        client.call(
                                                ReviewProtocol.FORK,
                                                access(Map.of("upstream", UPSTREAM + "-limited"))))
                        .isInstanceOfSatisfying(
                                VarlinkException.class,
                                refused -> {
                                    assertThat(refused.getErrorName())
                                            .isEqualTo("org.fuin.porelo.Review2.RateLimited");
                                    assertThat(DirectoryServerTest.said(refused))
                                            .isEqualTo(Map.of("retryAfter", 30L));
                                });
                assertThatThrownBy(
                                () ->
                                        client.call(
                                                ReviewProtocol.PULL_REQUESTS,
                                                access(
                                                        Map.of(
                                                                "upstream",
                                                                UPSTREAM + "-refused",
                                                                "state",
                                                                "open"))))
                        .isInstanceOfSatisfying(
                                VarlinkException.class,
                                refused ->
                                        assertThat(refused.getErrorName())
                                                .isEqualTo(
                                                        "org.fuin.porelo.Review2.CredentialRefused"));
            }
        }
    }

    private static Map<String, Object> list(final String state, final @Nullable String cursor) {
        final Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("upstream", UPSTREAM);
        parameters.put("state", state);
        if (cursor != null) {
            parameters.put("cursor", cursor);
        }
        return access(parameters);
    }

    private static Map<String, Object> access(final Map<String, Object> parameters) {
        final Map<String, Object> with = new LinkedHashMap<>(parameters);
        with.put("api", API);
        with.put("token", "marker");
        return with;
    }

    /**
     * A stand-in review reader serving list, close and fork as described, recording each call. A
     * pull request ending in {@code /lost} loses the close's answer; an upstream ending in {@code
     * -limited} is rate limited for 30 seconds, one ending in {@code -refused} refuses the token.
     */
    private static final class Lister implements BuildReader, ReviewReader {

        private final Set<String> described;

        final List<String> called = new ArrayList<>();

        Lister(final Set<String> described) {
            this.described = described;
        }

        @Override
        public AdapterDescription describe() {
            return AdapterDescription.of(
                    "lister",
                    List.of(),
                    AdapterDescription.Service.of(
                            ForgeContracts.REVIEW,
                            List.of("token"),
                            described.toArray(String[]::new)),
                    AdapterDescription.Service.of(
                            ForgeContracts.BUILD, List.of("token"), "read-status"));
        }

        @Override
        public String head(final Target target, final String branch) {
            return "";
        }

        @Override
        public Build build(final Target target, final String commit, final Build.Logs logs) {
            return Build.unknown("");
        }

        @Override
        public ReviewFacts pullRequest(final ForgeAccess access, final String url) {
            throw new AssertionError("pullRequest was called");
        }

        @Override
        public @Nullable String pullRequestOf(
                final ForgeAccess access,
                final String upstream,
                final String branch,
                final @Nullable String from) {
            throw new AssertionError("pullRequestOf was called");
        }

        @Override
        public ConversationPage comments(
                final ForgeAccess access, final String url, final @Nullable String cursor) {
            throw new AssertionError("comments was called");
        }

        private static void refuse(final String name) {
            if (name.endsWith("/lost")) {
                throw new ForgeReviewRefused(ForgeReviewRefused.Reason.WRITE_OUTCOME_UNKNOWN);
            }
            if (name.endsWith("-limited")) {
                throw ForgeReviewRefused.rateLimited(30);
            }
            if (name.endsWith("-refused")) {
                throw new ForgeReviewRefused(ForgeReviewRefused.Reason.CREDENTIAL_REFUSED);
            }
            if (name.endsWith("-unknown")) {
                throw new ForgeReviewRefused(ForgeReviewRefused.Reason.NO_SUCH_REPOSITORY);
            }
        }

        @Override
        public PullRequestPage pullRequests(
                final ForgeAccess access,
                final String upstream,
                final ReviewFacts.State state,
                final @Nullable String author,
                final @Nullable String cursor) {
            refuse(upstream);
            called.add("list " + state + " " + author + " " + cursor);
            return cursor == null
                    ? new PullRequestPage(
                            List.of(
                                    new PullRequestRow(
                                            UPSTREAM + "/pull/3",
                                            3,
                                            "A title",
                                            "porelo/t",
                                            ReviewFacts.State.MERGED,
                                            new PullRequestOpening(
                                                    "mia",
                                                    "77",
                                                    "porelo-card-mia",
                                                    "mia",
                                                    "main",
                                                    java.time.Instant.parse(
                                                            "2026-11-01T09:00:00Z")))),
                            "2")
                    : new PullRequestPage(List.of(), null);
        }

        @Override
        public void close(
                final ForgeAccess access, final String url, final @Nullable String comment) {
            refuse(url);
            called.add("close " + url + " " + comment);
        }

        @Override
        public ForkedRepository fork(final ForgeAccess access, final String upstream) {
            refuse(upstream);
            called.add("fork " + upstream);
            return new ForkedRepository("https://forge.example/me/name", true);
        }
    }
}
