package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What the dispatch of the directory, administration and review list, close and fork functions
 * checks on a call and on an answer, before and after the adapter is called.
 */
class ForgeDispatchChecksTest {

    private static final String API = "https://forge.example/";

    private static final String TOKEN = "marker";

    private static final String UPSTREAM = "https://forge.example/owner/name";

    private static final String KEY = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIMarker+/0123456789";

    private static final String INVALID = "org.varlink.service.InvalidParameter";

    @TempDir Path directory;

    /** One call of each function the checks cover, with every parameter valid. */
    private static Map<String, Map<String, Object>> everyCall() {
        final Map<String, Map<String, Object>> calls = new LinkedHashMap<>();
        calls.put(DirectoryProtocol.PROFILE, lent(Map.of("login", "octo")));
        calls.put(DirectoryProtocol.KEYS, lent(Map.of("login", "octo", "kind", "authentication")));
        calls.put(DirectoryProtocol.MEMBERSHIP, lent(Map.of("organization", "org")));
        calls.put(DirectoryProtocol.REACH, lent(Map.of("organization", "org", "repository", "r")));
        calls.put(DirectoryProtocol.REPOSITORIES, lent(Map.of("organization", "org")));
        calls.put(DirectoryProtocol.INSTALLATION, lent(Map.of()));
        calls.put(DirectoryProtocol.REVISION, lent(Map.of("repository", UPSTREAM)));
        calls.put(AdminProtocol.DEPLOY_KEYS, lent(Map.of("repository", UPSTREAM)));
        calls.put(AdminProtocol.ADD_DEPLOY_KEY, add(UPSTREAM, true));
        calls.put(AdminProtocol.REMOVE_DEPLOY_KEY, lent(Map.of("repository", UPSTREAM, "id", "7")));
        calls.put(AdminProtocol.CREATE_REPOSITORY, create("fresh", true));
        calls.put(
                ReviewProtocol.PULL_REQUESTS, lent(Map.of("upstream", UPSTREAM, "state", "open")));
        calls.put(ReviewProtocol.CLOSE, lent(Map.of("url", UPSTREAM + "/pull/3")));
        calls.put(ReviewProtocol.FORK, lent(Map.of("upstream", UPSTREAM)));
        return calls;
    }

    @Test
    void aMissingOrEmptyApiIsInvalidBeforeTheAdapterIsCalled() throws IOException {
        final Everything adapter = new Everything();
        serve(
                adapter,
                client -> {
                    for (final Map.Entry<String, Map<String, Object>> call :
                            everyCall().entrySet()) {
                        for (final @Nullable String api : Arrays.asList(null, "", " ")) {
                            final Map<String, Object> parameters =
                                    new LinkedHashMap<>(call.getValue());
                            if (api == null) {
                                parameters.remove("api");
                            } else {
                                parameters.put("api", api);
                            }
                            assertInvalid(client, call.getKey(), parameters, "api");
                        }
                    }
                });
        assertThat(adapter.called).as("no call reached the adapter").isEmpty();
    }

    @Test
    void aKeyThatIsNotExactlyAnEd25519KeyIsAnsweredFailed() throws IOException {
        serve(
                new Everything(),
                client -> {
                    assertThat(
                                    client.call(
                                            DirectoryProtocol.KEYS,
                                            lent(
                                                    Map.of(
                                                            "login",
                                                            "octo",
                                                            "kind",
                                                            "authentication"))))
                            .isEqualTo(Map.of("keys", List.of(KEY)));
                    for (final String login :
                            List.of("comment", "options", "rsa", "two-lines", "no-body")) {
                        assertFailed(
                                client,
                                DirectoryProtocol.KEYS,
                                lent(Map.of("login", login, "kind", "authentication")));
                    }
                });
    }

    @Test
    void aReachThatIsNotOneEntryPerNeedInTheContractsOrderIsAnsweredFailed() throws IOException {
        serve(
                new Everything(),
                client -> {
                    assertThat(
                                    client.call(
                                            DirectoryProtocol.REACH,
                                            lent(Map.of("organization", "org", "repository", "r"))))
                            .extractingByKey("reach")
                            .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
                            .hasSize(4);
                    for (final String organization : List.of("partial", "unordered", "twice")) {
                        assertFailed(
                                client,
                                DirectoryProtocol.REACH,
                                lent(Map.of("organization", organization, "repository", "r")));
                    }
                });
    }

    @Test
    void aRevisionThatIsNoFullCommitIdIsAnsweredFailed() throws IOException {
        serve(
                new Everything(),
                client -> {
                    assertThat(
                                    client.call(
                                            DirectoryProtocol.REVISION,
                                            lent(Map.of("repository", UPSTREAM))))
                            .isEqualTo(Map.of("commit", "c".repeat(40)));
                    assertThat(
                                    client.call(
                                            DirectoryProtocol.REVISION,
                                            lent(Map.of("repository", UPSTREAM + "-sha256"))))
                            .isEqualTo(Map.of("commit", "d".repeat(64)));
                    for (final String repository : List.of("-short", "-upper", "-long")) {
                        assertFailed(
                                client,
                                DirectoryProtocol.REVISION,
                                lent(Map.of("repository", UPSTREAM + repository)));
                    }
                });
    }

    @Test
    void aForkWhoseAddressIsNotHttpsIsAnsweredFailed() throws IOException {
        serve(
                new Everything(),
                client -> {
                    for (final String upstream : List.of("-http", "-ssh")) {
                        assertFailed(
                                client,
                                ReviewProtocol.FORK,
                                lent(Map.of("upstream", UPSTREAM + upstream)));
                    }
                });
    }

    @Test
    void aPullRequestNumberThatIsNotPositiveIsAnsweredFailed() throws IOException {
        serve(
                new Everything(),
                client -> {
                    for (final String upstream : List.of("-zero", "-negative")) {
                        assertFailed(
                                client,
                                ReviewProtocol.PULL_REQUESTS,
                                lent(Map.of("upstream", UPSTREAM + upstream, "state", "open")));
                    }
                });
    }

    @Test
    void aReadOfDeployKeysCannotAnswerWriteOutcomeUnknown() throws IOException {
        serve(
                new Everything(),
                client ->
                        assertFailed(
                                client,
                                AdminProtocol.DEPLOY_KEYS,
                                lent(Map.of("repository", UPSTREAM + "-lost"))));
    }

    @Test
    void aBlankCursorOrAuthorIsInvalidBeforeTheAdapterIsCalled() throws IOException {
        final Everything adapter = new Everything();
        serve(
                adapter,
                client -> {
                    for (final String blank : List.of("", " ")) {
                        assertInvalid(
                                client,
                                DirectoryProtocol.REPOSITORIES,
                                lent(Map.of("organization", "org", "cursor", blank)),
                                "cursor");
                        assertInvalid(
                                client,
                                ReviewProtocol.PULL_REQUESTS,
                                lent(
                                        Map.of(
                                                "upstream",
                                                UPSTREAM,
                                                "state",
                                                "open",
                                                "cursor",
                                                blank)),
                                "cursor");
                        assertInvalid(
                                client,
                                ReviewProtocol.PULL_REQUESTS,
                                lent(
                                        Map.of(
                                                "upstream",
                                                UPSTREAM,
                                                "state",
                                                "open",
                                                "author",
                                                blank)),
                                "author");
                    }
                });
        assertThat(adapter.called).isEmpty();
    }

    @Test
    void falseValuesReachTheWriterAndTheWireAsFalse() throws IOException {
        final Everything adapter = new Everything();
        serve(
                adapter,
                client -> {
                    assertThat(client.call(AdminProtocol.ADD_DEPLOY_KEY, add(UPSTREAM, false)))
                            .isEqualTo(Map.of("id", "7", "added", Boolean.FALSE));
                    assertThat(client.call(AdminProtocol.CREATE_REPOSITORY, create("there", false)))
                            .isEqualTo(
                                    Map.of(
                                            "url",
                                            "https://forge.example/org/there",
                                            "created",
                                            Boolean.FALSE));
                    assertThat(
                                    client.call(
                                            ReviewProtocol.FORK,
                                            lent(Map.of("upstream", UPSTREAM + "-there"))))
                            .isEqualTo(
                                    Map.of(
                                            "repository",
                                            "https://forge.example/me/name",
                                            "forked",
                                            Boolean.FALSE));
                });
        assertThat(adapter.called)
                .containsExactly(
                        "addDeployKey readOnly=false",
                        "createRepository there private=false",
                        "fork " + UPSTREAM + "-there");
    }

    @Test
    void addDeployKeyWithoutReadOnlyIsInvalid() throws IOException {
        final Everything adapter = new Everything();
        serve(
                adapter,
                client -> {
                    final Map<String, Object> without = add(UPSTREAM, true);
                    without.remove("readOnly");
                    assertInvalid(client, AdminProtocol.ADD_DEPLOY_KEY, without, "readOnly");
                });
        assertThat(adapter.called).isEmpty();
    }

    @Test
    void aGivenAuthorReachesTheReader() throws IOException {
        final Everything adapter = new Everything();
        serve(
                adapter,
                client ->
                        client.call(
                                ReviewProtocol.PULL_REQUESTS,
                                lent(
                                        Map.of(
                                                "upstream",
                                                UPSTREAM,
                                                "state",
                                                "closed",
                                                "author",
                                                "octo"))));
        assertThat(adapter.called).containsExactly("pullRequests CLOSED author=octo");
    }

    @Test
    void aBlankOrMissingTokenIsInvalidBeforeTheAdapterIsCalled() throws IOException {
        final Everything adapter = new Everything();
        serve(
                adapter,
                client -> {
                    final List<String> blankRefused =
                            List.of(
                                    DirectoryProtocol.KEYS,
                                    AdminProtocol.DEPLOY_KEYS,
                                    AdminProtocol.ADD_DEPLOY_KEY,
                                    AdminProtocol.REMOVE_DEPLOY_KEY,
                                    AdminProtocol.CREATE_REPOSITORY);
                    for (final String method : blankRefused) {
                        final Map<String, Object> blank =
                                new LinkedHashMap<>(everyCall().get(method));
                        blank.put("token", " ");
                        assertInvalid(client, method, blank, "token");
                    }
                    final List<String> missingRefused =
                            List.of(
                                    DirectoryProtocol.MEMBERSHIP,
                                    AdminProtocol.DEPLOY_KEYS,
                                    AdminProtocol.ADD_DEPLOY_KEY,
                                    AdminProtocol.REMOVE_DEPLOY_KEY,
                                    AdminProtocol.CREATE_REPOSITORY);
                    for (final String method : missingRefused) {
                        final Map<String, Object> missing =
                                new LinkedHashMap<>(everyCall().get(method));
                        missing.remove("token");
                        assertInvalid(client, method, missing, "token");
                    }
                });
        assertThat(adapter.called).isEmpty();
    }

    @Test
    void theTokenIsInNoAccessTextAndInNoFailedReply() throws IOException {
        assertThat(new ForgeAccess(API, TOKEN).toString()).doesNotContain(TOKEN);
        assertThat(new OptionalAccess(API, TOKEN).toString()).doesNotContain(TOKEN);
        serve(
                new Everything(),
                client -> {
                    for (final Map.Entry<String, Map<String, Object>> call :
                            List.of(
                                    Map.entry(
                                            DirectoryProtocol.MEMBERSHIP,
                                            lent(Map.of("organization", "leak"))),
                                    Map.entry(
                                            DirectoryProtocol.PROFILE,
                                            lent(Map.of("login", "leak"))),
                                    Map.entry(
                                            AdminProtocol.REMOVE_DEPLOY_KEY,
                                            lent(Map.of("repository", "leak", "id", "7"))),
                                    Map.entry(
                                            ReviewProtocol.CLOSE,
                                            lent(Map.of("url", UPSTREAM + "/pull/leak"))))) {
                        assertThatThrownBy(() -> client.call(call.getKey(), call.getValue()))
                                .as(call.getKey())
                                .isInstanceOfSatisfying(
                                        VarlinkException.class,
                                        refused -> {
                                            assertThat(refused.getErrorName()).endsWith(".Failed");
                                            assertThat(String.valueOf(refused.getParameters()))
                                                    .contains("broke while asking")
                                                    .doesNotContain(TOKEN);
                                        });
                    }
                });
    }

    @Test
    void theAdministrationContractKnowsNoAccountRefusal() {
        assertThat(BuildServer.idl(AdminProtocol.INTERFACE)).doesNotContain("NoSuchAccount");
        assertThat(Arrays.stream(ForgeAdminRefused.Reason.values()).map(Enum::name))
                .doesNotContain("NO_SUCH_ACCOUNT");
    }

    private interface Calls {
        void with(VarlinkClient client) throws IOException;
    }

    private void serve(final Everything adapter, final Calls calls) throws IOException {
        try (BuildServer server = new BuildServer(adapter, directory.resolve("c.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                calls.with(client);
            }
        }
    }

    private static void assertInvalid(
            final VarlinkClient client,
            final String method,
            final Map<String, Object> parameters,
            final String parameter) {
        assertThatThrownBy(() -> client.call(method, parameters))
                .as("%s with %s", method, parameters.keySet())
                .isInstanceOfSatisfying(
                        VarlinkException.class,
                        refused -> {
                            assertThat(refused.getErrorName()).isEqualTo(INVALID);
                            assertThat(refused.getParameters())
                                    .containsEntry("parameter", parameter);
                        });
    }

    private static void assertFailed(
            final VarlinkClient client, final String method, final Map<String, Object> parameters) {
        assertThatThrownBy(() -> client.call(method, parameters))
                .as("%s with %s", method, parameters)
                .isInstanceOfSatisfying(
                        VarlinkException.class,
                        refused ->
                                assertThat(refused.getErrorName())
                                        .isEqualTo(
                                                method.substring(0, method.lastIndexOf('.'))
                                                        + ".Failed"));
    }

    private static Map<String, Object> lent(final Map<String, Object> parameters) {
        final Map<String, Object> with = new LinkedHashMap<>(parameters);
        with.put("api", API);
        with.put("token", TOKEN);
        return with;
    }

    private static Map<String, Object> add(final String repository, final boolean readOnly) {
        return lent(
                Map.of(
                        "repository",
                        repository,
                        "title",
                        "porelo",
                        "key",
                        KEY,
                        "readOnly",
                        Boolean.valueOf(readOnly)));
    }

    private static Map<String, Object> create(final String name, final boolean isPrivate) {
        return lent(
                Map.of("organization", "org", "name", name, "private", Boolean.valueOf(isPrivate)));
    }

    /**
     * A stand-in serving every function of the three services, recording each call it gets. Its
     * answers depend on the names in the call: {@code leak} fails with the lent token in its
     * message; the logins, organizations, repositories and upstreams the tests name pick a
     * breaching answer.
     */
    private static final class Everything
            implements BuildReader, ReviewReader, DirectoryReader, AdminWriter {

        final List<String> called = new ArrayList<>();

        @Override
        public AdapterDescription describe() {
            return AdapterDescription.of(
                    "everything",
                    List.of(),
                    AdapterDescription.Service.of(
                            ForgeContracts.REVIEW,
                            List.of("token"),
                            "read",
                            "list",
                            "close",
                            "fork"),
                    AdapterDescription.Service.of(
                            ForgeContracts.BUILD, List.of("token"), "read-status"),
                    AdapterDescription.Service.of(
                            ForgeContracts.DIRECTORY,
                            List.of("token"),
                            "profile",
                            "keys",
                            "membership",
                            "reach",
                            "repositories",
                            "installation",
                            "revision"),
                    AdapterDescription.Service.of(
                            ForgeContracts.ADMIN,
                            List.of("token"),
                            "deploy-keys",
                            "repository-create"));
        }

        private static void leak(final String name, final @Nullable String token) {
            if (name.endsWith("leak")) {
                throw new IllegalStateException("broke while asking with " + token);
            }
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

        @Override
        public PullRequestPage pullRequests(
                final ForgeAccess access,
                final String upstream,
                final ReviewFacts.State state,
                final @Nullable String author,
                final @Nullable String cursor) {
            called.add("pullRequests " + state + " author=" + author);
            final long number =
                    upstream.endsWith("-zero") ? 0 : upstream.endsWith("-negative") ? -3 : 3;
            return new PullRequestPage(
                    List.of(
                            new PullRequestRow(
                                    UPSTREAM + "/pull/3",
                                    number,
                                    "A title",
                                    "porelo/t",
                                    state,
                                    PullRequestOpening.UNKNOWN)),
                    null);
        }

        @Override
        public void close(
                final ForgeAccess access, final String url, final @Nullable String comment) {
            called.add("close " + url);
            leak(url, access.token());
        }

        @Override
        public ForkedRepository fork(final ForgeAccess access, final String upstream) {
            called.add("fork " + upstream);
            if (upstream.endsWith("-http")) {
                return new ForkedRepository("http://forge.example/me/name", true);
            }
            if (upstream.endsWith("-ssh")) {
                return new ForkedRepository("git@forge.example:me/name.git", true);
            }
            return new ForkedRepository(
                    "https://forge.example/me/name", !upstream.endsWith("-there"));
        }

        @Override
        public PersonProfile profile(final OptionalAccess access, final String login) {
            called.add("profile " + login);
            leak(login, access.token());
            return new PersonProfile(login, null, null);
        }

        @Override
        public List<String> keys(
                final OptionalAccess access, final String login, final KeyKind kind) {
            called.add("keys " + login);
            return switch (login) {
                case "comment" -> List.of(KEY + " someone@host");
                case "options" -> List.of("no-pty " + KEY);
                case "rsa" -> List.of("ssh-rsa AAAAB3NzaC1yc2E");
                case "two-lines" -> List.of(KEY + "\n" + KEY);
                case "no-body" -> List.of("ssh-ed25519 ");
                default -> List.of(KEY);
            };
        }

        @Override
        public Role membership(
                final ForgeAccess access, final String organization, final @Nullable String login) {
            called.add("membership " + organization);
            leak(organization, access.token());
            return Role.MEMBER;
        }

        @Override
        public List<TokenReach> reach(
                final ForgeAccess access, final String organization, final String repository) {
            called.add("reach " + organization);
            final List<TokenReach> all = new ArrayList<>();
            for (final TokenReach.Need need : TokenReach.Need.values()) {
                all.add(new TokenReach(need, need.wire(), TokenReach.State.READY));
            }
            return switch (organization) {
                case "partial" -> all.subList(0, 3);
                case "unordered" -> List.of(all.get(1), all.get(0), all.get(2), all.get(3));
                case "twice" -> List.of(all.get(0), all.get(0), all.get(2), all.get(3));
                default -> all;
            };
        }

        @Override
        public RepositoryPage repositories(
                final ForgeAccess access,
                final String organization,
                final @Nullable String cursor) {
            called.add("repositories " + organization + " cursor=" + cursor);
            return new RepositoryPage(List.of(), null);
        }

        @Override
        public boolean installation(final ForgeAccess access) {
            called.add("installation");
            return true;
        }

        @Override
        public @Nullable String revision(final ForgeAccess access, final String repository) {
            called.add("revision " + repository);
            if (repository.endsWith("-sha256")) {
                return "d".repeat(64);
            }
            if (repository.endsWith("-short")) {
                return "abc1234";
            }
            if (repository.endsWith("-upper")) {
                return "C".repeat(40);
            }
            if (repository.endsWith("-long")) {
                return "c".repeat(41);
            }
            return "c".repeat(40);
        }

        @Override
        public List<DeployKey> deployKeys(final ForgeAccess access, final String repository) {
            called.add("deployKeys " + repository);
            if (repository.endsWith("-lost")) {
                throw new ForgeAdminRefused(ForgeAdminRefused.Reason.WRITE_OUTCOME_UNKNOWN);
            }
            return List.of();
        }

        @Override
        public DeployKeyAdded addDeployKey(
                final ForgeAccess access,
                final String repository,
                final String title,
                final String key,
                final boolean readOnly) {
            called.add("addDeployKey readOnly=" + readOnly);
            return new DeployKeyAdded("7", false);
        }

        @Override
        public void removeDeployKey(
                final ForgeAccess access, final String repository, final String id) {
            called.add("removeDeployKey " + repository);
            leak(repository, access.token());
        }

        @Override
        public RepositoryCreated createRepository(
                final ForgeAccess access,
                final String organization,
                final String name,
                final boolean isPrivate) {
            called.add("createRepository " + name + " private=" + isPrivate);
            return new RepositoryCreated(
                    "https://forge.example/" + organization + "/" + name, !name.equals("there"));
        }
    }
}
