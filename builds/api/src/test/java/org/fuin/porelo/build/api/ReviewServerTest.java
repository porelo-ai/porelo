package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterProtocol;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReviewServerTest {

    @TempDir Path directory;

    @Test
    void anAdapterThatReadsReviewsServesExactlyTheMethodsTheReviewDescriptionDeclares() {
        final Set<String> declared =
                Pattern.compile("(?m)^method (\\w+)\\(")
                        .matcher(BuildServer.idl(ReviewProtocol.INTERFACE))
                        .results()
                        .map(match -> ReviewProtocol.INTERFACE + "." + match.group(1))
                        .collect(Collectors.toSet());
        assertThat(declared)
                .as("the review contract declares its methods and none that reaches a verdict")
                .containsExactlyInAnyOrder(
                        ReviewProtocol.PULL_REQUEST,
                        ReviewProtocol.PULL_REQUEST_OF,
                        ReviewProtocol.OPEN_PULL_REQUEST,
                        ReviewProtocol.COMMENTS,
                        ReviewProtocol.POST,
                        ReviewProtocol.RESOLVE,
                        ReviewProtocol.APPROVE,
                        ReviewProtocol.MERGE,
                        ReviewProtocol.ACCOUNT,
                        ReviewProtocol.SIGN_IN,
                        ReviewProtocol.PULL_REQUESTS,
                        ReviewProtocol.CLOSE,
                        ReviewProtocol.FORK);
        try (BuildServer server =
                new BuildServer(new FakeReviewReader(), directory.resolve("r.sock"))) {
            assertThat(
                            server.methodNames().stream()
                                    .filter(
                                            name ->
                                                    name.startsWith(
                                                            ReviewProtocol.INTERFACE + ".")))
                    .as("registered review methods match the published description")
                    .containsExactlyInAnyOrderElementsOf(declared);
        }
    }

    @Test
    void anAdapterThatReadsNoReviewServesTheBuildContractAlone() {
        try (BuildServer server = new BuildServer(new FakeReader(), directory.resolve("r.sock"))) {
            assertThat(server.methodNames())
                    .as("no review method on a build reader alone")
                    .noneMatch(name -> name.startsWith(ReviewProtocol.INTERFACE + "."));
        }
    }

    @Test
    void buildAndReviewAnswerOnOneSocketAndOneConnection() throws IOException {
        try (BuildServer server =
                new BuildServer(new FakeReviewReader(), directory.resolve("r.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {

                assertThat(
                                AdapterDescription.parse(
                                        client.call(AdapterProtocol.DESCRIBE, Map.of()), "fake"))
                        .as("the adapter's describe, answered by the first interface it serves")
                        .isEqualTo(new FakeReviewReader().describe());
                assertThat(
                                client.call(
                                        BuildProtocol.HEAD,
                                        Map.of(
                                                "upstream", "git@forge.example:owner/name.git",
                                                "api", "",
                                                "token", "test-token",
                                                "branch", "main")))
                        .as("the build service still answers beside it")
                        .isEqualTo(Map.of("commit", "a".repeat(40)));
                assertThat(client.call("org.varlink.service.GetInfo", Map.of()).get("interfaces"))
                        .as("both contracts are listed")
                        .asInstanceOf(
                                org.assertj.core.api.InstanceOfAssertFactories.list(String.class))
                        .contains(BuildProtocol.INTERFACE, ReviewProtocol.INTERFACE);
                assertThat(
                                client.call(
                                                "org.varlink.service.GetInterfaceDescription",
                                                Map.of("interface", ReviewProtocol.INTERFACE))
                                        .get("description"))
                        .as("the review description is served as the jar carries it")
                        .isEqualTo(BuildServer.idl(ReviewProtocol.INTERFACE));
            }
        }
    }

    @Test
    void aFunctionTheDescribeLeavesOutIsAnsweredNotSupportedAndTheReaderIsNeverCalled()
            throws IOException {
        try (BuildServer server = new BuildServer(new Uncalled(), directory.resolve("r.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                final Map<String, Object> open =
                        Map.of(
                                "api", "",
                                "token", "test-token",
                                "upstream", "git@forge.example:owner/name.git",
                                "branch", "porelo/t");
                assertThatThrownBy(() -> client.call(ReviewProtocol.OPEN_PULL_REQUEST, open))
                        .isInstanceOfSatisfying(
                                VarlinkException.class,
                                refused -> {
                                    assertThat(refused.getErrorName())
                                            .isEqualTo("org.fuin.porelo.Review2.NotSupported");
                                    assertThat(refused.getParameters())
                                            .containsEntry("function", "open");
                                });
                final Map<String, Object> head =
                        Map.of(
                                "api", "",
                                "token", "test-token",
                                "url", "https://forge.example/owner/name/pull/1",
                                "head", "a".repeat(40));
                assertThatThrownBy(() -> client.call(ReviewProtocol.APPROVE, head))
                        .isInstanceOfSatisfying(
                                VarlinkException.class,
                                refused ->
                                        assertThat(refused.getParameters())
                                                .containsEntry("function", "approve"));
                assertThatThrownBy(() -> client.call(ReviewProtocol.MERGE, head))
                        .isInstanceOfSatisfying(
                                VarlinkException.class,
                                refused ->
                                        assertThat(refused.getParameters())
                                                .containsEntry("function", "merge"));
                assertThatThrownBy(
                                () ->
                                        client.call(
                                                ReviewProtocol.RESOLVE,
                                                Map.of(
                                                        "api", "",
                                                        "token", "test-token",
                                                        "url", head.get("url"),
                                                        "thread", "7")))
                        .isInstanceOfSatisfying(
                                VarlinkException.class,
                                refused ->
                                        assertThat(refused.getParameters())
                                                .containsEntry("function", "thread-resolve"));
                assertThat(
                                client.call(
                                        ReviewProtocol.PULL_REQUEST,
                                        Map.of(
                                                "api",
                                                "",
                                                "token",
                                                "test-token",
                                                "url",
                                                head.get("url"))))
                        .as("a function it serves is called")
                        .containsEntry("state", "open");
            }
        }
    }

    @Test
    void aPostNeedsTheOneFunctionItsOpensNamesAndTheReaderIsNotCalledWithoutIt()
            throws IOException {
        // Serves thread-open and not comment.
        try (BuildServer server =
                new BuildServer(
                        new FakeReviewReader(
                                Set.of("comment", "open", "thread-resolve", "approve", "merge")),
                        directory.resolve("r.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                final Map<String, Object> reply = post(false);
                assertThatThrownBy(() -> client.call(ReviewProtocol.POST, reply))
                        .as("an answer in a thread needs comment")
                        .isInstanceOfSatisfying(
                                VarlinkException.class,
                                refused -> {
                                    assertThat(refused.getErrorName())
                                            .isEqualTo("org.fuin.porelo.Review2.NotSupported");
                                    assertThat(refused.getParameters())
                                            .containsEntry("function", "comment");
                                });
                assertThat(client.call(ReviewProtocol.POST, post(true)))
                        .as("a new thread needs thread-open, which it serves")
                        .containsKey("thread");
                final Map<String, Object> without = new java.util.LinkedHashMap<>(post(true));
                without.remove("opens");
                assertThatThrownBy(() -> client.call(ReviewProtocol.POST, without))
                        .as("opens is required")
                        .isInstanceOfSatisfying(
                                VarlinkException.class,
                                refused ->
                                        assertThat(refused.getErrorName())
                                                .isEqualTo("org.varlink.service.InvalidParameter"));
            }
        }
        try (BuildServer server = new BuildServer(new Uncalled(), directory.resolve("u.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                for (final boolean opens : new boolean[] {true, false}) {
                    assertThatThrownBy(() -> client.call(ReviewProtocol.POST, post(opens)))
                            .isInstanceOfSatisfying(
                                    VarlinkException.class,
                                    refused ->
                                            assertThat(refused.getParameters())
                                                    .containsEntry(
                                                            "function",
                                                            opens ? "thread-open" : "comment"));
                }
            }
        }
    }

    private static Map<String, Object> post(final boolean opens) {
        final Map<String, Object> parameters = new java.util.LinkedHashMap<>();
        parameters.put("api", "");
        parameters.put("token", "marker");
        parameters.put("url", "https://forge.example/owner/name/pull/1");
        parameters.put("document", "a document");
        parameters.put("opens", Boolean.valueOf(opens));
        return parameters;
    }

    @Test
    void anAdapterDescribingAReviewServiceItDoesNotImplementIsRefusedAtStart() {
        assertThatThrownBy(
                        () ->
                                new BuildServer(
                                        new DescribesReviewOnly(), directory.resolve("r.sock")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("describes a review service it does not implement");
    }

    /** A build reader whose describe names a review service nothing implements. */
    private static final class DescribesReviewOnly implements BuildReader {

        @Override
        public AdapterDescription describe() {
            return new Uncalled().describe();
        }

        @Override
        public String head(final Target target, final String branch) {
            return "";
        }

        @Override
        public Build build(final Target target, final String commit, final Build.Logs logs) {
            return Build.unknown("");
        }
    }

    /** A reader that describes review with the read function alone; none of it may be called. */
    private static final class Uncalled implements BuildReader, ReviewReader {

        @Override
        public AdapterDescription describe() {
            return AdapterDescription.of(
                    "uncalled",
                    List.of(),
                    AdapterDescription.Service.of(ForgeContracts.REVIEW, List.of("token"), "read"),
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
            return new FakeReviewReader().pullRequest(access, url);
        }

        @Override
        public @Nullable String pullRequestOf(
                final ForgeAccess access,
                final String upstream,
                final String branch,
                final @Nullable String from) {
            return null;
        }

        @Override
        public ConversationPage comments(
                final ForgeAccess access, final String url, final @Nullable String cursor) {
            return ConversationPage.of("{}", null);
        }

        @Override
        public PullRequest open(
                final ForgeAccess access,
                final String upstream,
                final String branch,
                final @Nullable String title,
                final @Nullable String from,
                final @Nullable String body) {
            throw new AssertionError("open was called");
        }

        @Override
        public String post(
                final ForgeAccess access,
                final String url,
                final String document,
                final boolean opens) {
            throw new AssertionError("post was called");
        }

        @Override
        public void approve(final ForgeAccess access, final String url, final String head) {
            throw new AssertionError("approve was called");
        }

        @Override
        public String merge(final ForgeAccess access, final String url, final String head) {
            throw new AssertionError("merge was called");
        }

        @Override
        public void resolve(final ForgeAccess access, final String url, final String thread) {
            throw new AssertionError("resolve was called");
        }
    }
}
