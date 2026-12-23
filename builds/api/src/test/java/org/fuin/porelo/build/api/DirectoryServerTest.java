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
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The adapter's side of the directory contract, through the server with a stand-in reader. */
class DirectoryServerTest {

    private static final String API = "https://forge.example/";

    @TempDir Path directory;

    @Test
    void anAdapterThatServesTheDirectoryServesExactlyTheMethodsItsDescriptionDeclares() {
        final Set<String> declared = ServedCalls.declared(ForgeContracts.DIRECTORY);
        assertThat(declared)
                .containsExactlyInAnyOrder(
                        DirectoryProtocol.PROFILE,
                        DirectoryProtocol.KEYS,
                        DirectoryProtocol.MEMBERSHIP,
                        DirectoryProtocol.REACH,
                        DirectoryProtocol.REPOSITORIES,
                        DirectoryProtocol.INSTALLATION,
                        DirectoryProtocol.REVISION,
                        DirectoryProtocol.REACHABLE,
                        DirectoryProtocol.HOST_KEYS);
        assertThat(ServedCalls.of(new Directory(ALL), ForgeContracts.DIRECTORY))
                .as("registered directory methods match the published description")
                .containsExactlyInAnyOrderElementsOf(declared);
    }

    @Test
    void eachCallIsAnsweredAsTheReaderSaid() throws IOException {
        final Directory reader = new Directory(ALL);
        try (BuildServer server = new BuildServer(reader, directory.resolve("d.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (SocketClient client = new SocketClient(server.socketPath())) {
                assertThat(
                                client.call(
                                        DirectoryProtocol.PROFILE,
                                        Map.of("api", API, "login", "octo")))
                        .as("an absent name or address is left out")
                        .isEqualTo(Map.of("login", "octo", "name", "Octo"));
                assertThat(
                                client.call(
                                        DirectoryProtocol.KEYS,
                                        Map.of(
                                                "api",
                                                API,
                                                "login",
                                                "octo",
                                                "kind",
                                                "authentication")))
                        .isEqualTo(Map.of("keys", List.of("ssh-ed25519 AAAAauthentication")));
                assertThat(
                                client.call(
                                        DirectoryProtocol.MEMBERSHIP,
                                        access(Map.of("organization", "org"))))
                        .as("login absent asks for the token's own account")
                        .isEqualTo(Map.of("role", "owner"));
                assertThat(
                                client.call(
                                        DirectoryProtocol.MEMBERSHIP,
                                        access(Map.of("organization", "org", "login", "other"))))
                        .isEqualTo(Map.of("role", "none"));
                assertThat(
                                client.call(
                                        DirectoryProtocol.REACH,
                                        access(Map.of("organization", "org", "repository", "r"))))
                        .isEqualTo(
                                Map.of(
                                        "reach",
                                        List.of(
                                                Map.of(
                                                        "need",
                                                        "members",
                                                        "permission",
                                                        "members:read",
                                                        "state",
                                                        "ready"),
                                                Map.of(
                                                        "need",
                                                        "administration",
                                                        "permission",
                                                        "administration:write",
                                                        "state",
                                                        "unknown"),
                                                Map.of(
                                                        "need",
                                                        "contents",
                                                        "permission",
                                                        "contents:write",
                                                        "state",
                                                        "ready"),
                                                Map.of(
                                                        "need",
                                                        "workflows",
                                                        "permission",
                                                        "workflows:write",
                                                        "state",
                                                        "missing"))));
                assertThat(
                                client.call(
                                        DirectoryProtocol.REPOSITORIES,
                                        access(Map.of("organization", "org"))))
                        .as("the first page names where the next starts")
                        .isEqualTo(
                                Map.of(
                                        "repositories",
                                        List.of(
                                                Map.of("name", "plain"),
                                                Map.of(
                                                        "name",
                                                        "mirror",
                                                        "originalUrl",
                                                        "https://elsewhere.example/m.git")),
                                        "cursor",
                                        "2"));
                assertThat(
                                client.call(
                                        DirectoryProtocol.REPOSITORIES,
                                        access(Map.of("organization", "org", "cursor", "2"))))
                        .as("the last page has no cursor")
                        .isEqualTo(Map.of("repositories", List.of()));
                assertThat(client.call(DirectoryProtocol.INSTALLATION, access(Map.of())))
                        .isEqualTo(Map.of("seesRepositories", Boolean.TRUE));
                assertThat(
                                client.call(
                                        DirectoryProtocol.REVISION,
                                        access(Map.of("repository", "https://forge.example/o/r"))))
                        .isEqualTo(Map.of("commit", "c".repeat(40)));
                assertThat(
                                client.call(
                                        DirectoryProtocol.REVISION,
                                        access(
                                                Map.of(
                                                        "repository",
                                                        "https://forge.example/o/empty"))))
                        .as("an empty repository has no commit")
                        .isEqualTo(Map.of());
                assertThat(
                                client.call(
                                        DirectoryProtocol.REACHABLE,
                                        access(Map.of("search", "app"))))
                        .as("every field crosses as the contract names it")
                        .isEqualTo(
                                Map.of(
                                        "repositories",
                                        List.of(
                                                Map.of(
                                                        "fullName",
                                                        "acme/app",
                                                        "https",
                                                        "https://forge.example/acme/app",
                                                        "ssh",
                                                        "git@forge.example:acme/app.git",
                                                        "defaultBranch",
                                                        "main",
                                                        "private",
                                                        Boolean.TRUE,
                                                        "push",
                                                        Boolean.FALSE)),
                                        "cursor",
                                        "2"));
                assertThat(client.call(DirectoryProtocol.REACHABLE, access(Map.of("cursor", "2"))))
                        .as("what the forge did not say is left out, never answered as false")
                        .isEqualTo(
                                Map.of(
                                        "repositories",
                                        List.of(
                                                Map.of(
                                                        "fullName",
                                                        "acme/empty",
                                                        "https",
                                                        "https://forge.example/acme/empty",
                                                        "private",
                                                        Boolean.FALSE))));
            }
        }
        assertThat(reader.tokens).as("the lent token reached the reader").containsOnly("marker");
    }

    @Test
    void aProfileAndKeysAreAskedWithTheLentTokenOrWithoutOne() throws IOException {
        final Directory reader = new Directory(ALL);
        try (BuildServer server = new BuildServer(reader, directory.resolve("d.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (SocketClient client = new SocketClient(server.socketPath())) {
                assertThat(client.call(DirectoryProtocol.PROFILE, access(Map.of("login", "octo"))))
                        .as("with a token")
                        .isEqualTo(Map.of("login", "octo", "name", "Octo, asked with a token"));
                assertThat(
                                client.call(
                                        DirectoryProtocol.PROFILE,
                                        Map.of("api", API, "login", "octo")))
                        .as("without a token")
                        .isEqualTo(Map.of("login", "octo", "name", "Octo"));
                assertThat(
                                client.call(
                                        DirectoryProtocol.KEYS,
                                        access(Map.of("login", "octo", "kind", "authentication"))))
                        .as("keys with a token")
                        .isEqualTo(Map.of("keys", List.of("ssh-ed25519 AAAAauthentication")));
                assertThat(
                                client.call(
                                        DirectoryProtocol.KEYS,
                                        Map.of(
                                                "api", API,
                                                "login", "octo",
                                                "kind", "authentication")))
                        .as("keys without a token")
                        .isEqualTo(Map.of("keys", List.of("ssh-ed25519 AAAAauthentication")));
                assertThatThrownBy(
                                () ->
                                        client.call(
                                                DirectoryProtocol.PROFILE,
                                                Map.of("api", API, "login", "private")))
                        .as("what the instance does not show without a token")
                        .isInstanceOfSatisfying(
                                ContractException.class,
                                refused ->
                                        assertThat(refused.error()).isEqualTo("CredentialRefused"));
                assertThatThrownBy(
                                () ->
                                        client.call(
                                                DirectoryProtocol.PROFILE,
                                                Map.of("api", API, "token", " ", "login", "octo")))
                        .as("a blank token is refused, never taken for none")
                        .isInstanceOfSatisfying(
                                ContractException.class,
                                refused ->
                                        assertThat(refused.parameters())
                                                .containsEntry("parameter", "token"));
            }
        }
        assertThat(reader.lent).containsExactly("marker", "none", "marker", "none", "none");
    }

    @Test
    void hostKeysAreAnsweredAsPublishedAndOneThatIsNoKeyIsRefused() throws IOException {
        final Directory reader = new Directory(ALL);
        try (BuildServer server = new BuildServer(reader, directory.resolve("d.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (SocketClient client = new SocketClient(server.socketPath())) {
                assertThat(client.call(DirectoryProtocol.HOST_KEYS, Map.of("api", API)))
                        .isEqualTo(
                                Map.of(
                                        "keys",
                                        List.of(
                                                "ssh-ed25519 AAAAhost",
                                                "ecdsa-sha2-nistp256 AAAAother==")));
                for (final String mangled :
                        List.of(
                                "",
                                "AAAAhost",
                                "ssh-ed25519",
                                "ssh-ed25519 AAAAhost root@forge",
                                "forge.example ssh-ed25519 AAAAhost",
                                "ssh-ed25519 AAAA\nssh-ed25519 BBBB")) {
                    reader.hostKeys = List.of("ssh-ed25519 AAAAhost", mangled);
                    assertThatThrownBy(
                                    () ->
                                            client.call(
                                                    DirectoryProtocol.HOST_KEYS,
                                                    Map.of("api", API)))
                            .as("mangled: '%s'", mangled)
                            .isInstanceOfSatisfying(
                                    ContractException.class,
                                    refused -> assertThat(refused.error()).isEqualTo("Failed"));
                }
            }
        }
    }

    @Test
    void aFunctionTheDescribeLeavesOutIsAnsweredNotSupportedAndTheReaderIsNeverCalled()
            throws IOException {
        final Directory reader = new Directory(Set.of("profile"));
        try (BuildServer server = new BuildServer(reader, directory.resolve("d.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (SocketClient client = new SocketClient(server.socketPath())) {
                final Map<String, Map<String, Object>> calls = new LinkedHashMap<>();
                calls.put(
                        DirectoryProtocol.KEYS,
                        Map.of("api", API, "login", "octo", "kind", "authentication"));
                calls.put(DirectoryProtocol.MEMBERSHIP, access(Map.of("organization", "org")));
                calls.put(
                        DirectoryProtocol.REACH,
                        access(Map.of("organization", "org", "repository", "r")));
                calls.put(DirectoryProtocol.REPOSITORIES, access(Map.of("organization", "org")));
                calls.put(DirectoryProtocol.INSTALLATION, access(Map.of()));
                calls.put(DirectoryProtocol.REACHABLE, access(Map.of()));
                calls.put(
                        DirectoryProtocol.REVISION,
                        access(Map.of("repository", "https://forge.example/o/r")));
                for (final Map.Entry<String, Map<String, Object>> call : calls.entrySet()) {
                    final String function =
                            call.getKey()
                                    .substring("/Directory/".length())
                                    .toLowerCase(java.util.Locale.ROOT);
                    assertThatThrownBy(() -> client.call(call.getKey(), call.getValue()))
                            .as(call.getKey())
                            .isInstanceOfSatisfying(
                                    ContractException.class,
                                    refused -> {
                                        assertThat(refused.error()).isEqualTo("NotSupported");
                                        assertThat(refused.parameters())
                                                .containsEntry("function", function);
                                    });
                }
                assertThat(
                                client.call(
                                        DirectoryProtocol.PROFILE,
                                        Map.of("api", API, "login", "octo")))
                        .as("a function it serves is called")
                        .containsEntry("login", "octo");
            }
        }
        assertThat(reader.called)
                .as("only the function described reached the reader")
                .containsExactly("profile");
    }

    @Test
    void aForgeWithoutSigningKeysAnswersNotSupportedNamingTheKind() throws IOException {
        try (BuildServer server =
                new BuildServer(new Directory(ALL), directory.resolve("d.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (SocketClient client = new SocketClient(server.socketPath())) {
                assertThatThrownBy(
                                () ->
                                        client.call(
                                                DirectoryProtocol.KEYS,
                                                Map.of(
                                                        "api", API, "login", "octo", "kind",
                                                        "signing")))
                        .isInstanceOfSatisfying(
                                ContractException.class,
                                refused -> {
                                    assertThat(refused.error()).isEqualTo("NotSupported");
                                    assertThat(refused.parameters())
                                            .containsEntry("function", "keys:signing");
                                });
                assertThatThrownBy(
                                () ->
                                        client.call(
                                                DirectoryProtocol.KEYS,
                                                Map.of(
                                                        "api", API,
                                                        "login", "octo",
                                                        "kind", "other")))
                        .as("a kind the contract does not know is refused before the reader")
                        .isInstanceOfSatisfying(
                                ContractException.class,
                                refused -> {
                                    assertThat(refused.error()).isEqualTo("InvalidParameter");
                                    assertThat(refused.parameters())
                                            .containsEntry("parameter", "kind");
                                });
            }
        }
    }

    @Test
    void eachRefusalReachesTheWireUnderItsErrorName() throws IOException {
        try (BuildServer server =
                new BuildServer(new Directory(ALL), directory.resolve("d.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (SocketClient client = new SocketClient(server.socketPath())) {
                for (final ForgeDirectoryRefused.Reason reason :
                        ForgeDirectoryRefused.Reason.values()) {
                    assertThatThrownBy(
                                    () ->
                                            client.call(
                                                    DirectoryProtocol.MEMBERSHIP,
                                                    access(
                                                            Map.of(
                                                                    "organization",
                                                                    "refuse-" + reason.name()))))
                            .as(reason.name())
                            .isInstanceOfSatisfying(
                                    ContractException.class,
                                    refused -> {
                                        assertThat(refused.error()).isEqualTo(reason.wire());
                                        assertThat(said(refused))
                                                .isEqualTo(
                                                        reason
                                                                        == ForgeDirectoryRefused
                                                                                .Reason.RATE_LIMITED
                                                                ? Map.of("retryAfter", 30L)
                                                                : Map.of());
                                    });
                }
            }
        }
    }

    @Test
    void anAdapterDescribingADirectoryItDoesNotImplementIsRefusedAtStart() {
        final BuildReader describesOnly =
                new BuildReader() {
                    @Override
                    public AdapterDescription describe() {
                        return new Directory(ALL).describe();
                    }

                    @Override
                    public String head(final Target target, final String branch) {
                        return "";
                    }

                    @Override
                    public Build build(
                            final Target target, final String commit, final Build.Logs logs) {
                        return Build.unknown("");
                    }
                };
        assertThatThrownBy(() -> new BuildServer(describesOnly, directory.resolve("d.sock")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("describes a directory service it does not implement");
    }

    /** What a refusal carries, its numbers as longs whatever width the wire read them in. */
    static Map<String, Object> said(final ContractException refused) {
        final Map<String, Object> said = new LinkedHashMap<>();
        refused.parameters()
                .forEach(
                        (name, value) ->
                                said.put(
                                        name,
                                        value instanceof Number number
                                                ? Long.valueOf(number.longValue())
                                                : value));
        return said;
    }

    private static Map<String, Object> access(final Map<String, Object> parameters) {
        final Map<String, Object> with = new LinkedHashMap<>(parameters);
        with.put("api", API);
        with.put("token", "marker");
        return with;
    }

    private static final Set<String> ALL =
            Set.of(
                    "profile",
                    "keys",
                    "membership",
                    "reach",
                    "repositories",
                    "installation",
                    "revision",
                    "reachable",
                    "host-keys");

    /**
     * A stand-in directory: fixed answers, recording each function called and each token lent. An
     * organization named {@code refuse-<REASON>} is refused for that reason, a rate limit for 30
     * seconds.
     */
    private static final class Directory implements BuildReader, DirectoryReader {

        private final Set<String> described;

        final List<String> called = new ArrayList<>();

        final List<String> tokens = new ArrayList<>();

        /** The token each call that may go without one was lent, {@code none} for none. */
        final List<String> lent = new ArrayList<>();

        Directory(final Set<String> described) {
            this.described = described;
        }

        @Override
        public AdapterDescription describe() {
            return AdapterDescription.of(
                    "directory",
                    List.of(),
                    AdapterDescription.Service.of(
                            ForgeContracts.DIRECTORY,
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

        private void call(final String function, final @Nullable ForgeAccess access) {
            called.add(function);
            if (access != null) {
                tokens.add(access.token());
            }
        }

        @Override
        public PersonProfile profile(final OptionalAccess access, final String login) {
            call("profile", null);
            lent.add(access.token() == null ? "none" : access.token());
            if (access.token() == null && login.equals("private")) {
                throw new ForgeDirectoryRefused(ForgeDirectoryRefused.Reason.CREDENTIAL_REFUSED);
            }
            return new PersonProfile(
                    login, access.token() == null ? "Octo" : "Octo, asked with a token", null);
        }

        @Override
        public List<String> keys(
                final OptionalAccess access, final String login, final KeyKind kind) {
            call("keys", null);
            lent.add(access.token() == null ? "none" : access.token());
            if (kind == KeyKind.SIGNING) {
                throw new org.fuin.porelo.wire.adapter.FunctionNotSupported("keys:signing");
            }
            return List.of("ssh-ed25519 AAAA" + kind.wire());
        }

        List<String> hostKeys = List.of("ssh-ed25519 AAAAhost", "ecdsa-sha2-nistp256 AAAAother==");

        @Override
        public List<String> hostKeys(final String api) {
            call("host-keys", null);
            return hostKeys;
        }

        @Override
        public Role membership(
                final ForgeAccess access, final String organization, final @Nullable String login) {
            call("membership", access);
            if (organization.startsWith("refuse-")) {
                final ForgeDirectoryRefused.Reason reason =
                        ForgeDirectoryRefused.Reason.valueOf(organization.substring(7));
                throw reason == ForgeDirectoryRefused.Reason.RATE_LIMITED
                        ? ForgeDirectoryRefused.rateLimited(30)
                        : new ForgeDirectoryRefused(reason);
            }
            return login == null ? Role.OWNER : Role.NONE;
        }

        @Override
        public List<TokenReach> reach(
                final ForgeAccess access, final String organization, final String repository) {
            call("reach", access);
            return List.of(
                    new TokenReach(TokenReach.Need.MEMBERS, "members:read", TokenReach.State.READY),
                    new TokenReach(
                            TokenReach.Need.ADMINISTRATION,
                            "administration:write",
                            TokenReach.State.UNKNOWN),
                    new TokenReach(
                            TokenReach.Need.CONTENTS, "contents:write", TokenReach.State.READY),
                    new TokenReach(
                            TokenReach.Need.WORKFLOWS,
                            "workflows:write",
                            TokenReach.State.MISSING));
        }

        @Override
        public RepositoryPage repositories(
                final ForgeAccess access,
                final String organization,
                final @Nullable String cursor) {
            call("repositories", access);
            return cursor == null
                    ? new RepositoryPage(
                            List.of(
                                    new Repository("plain", null),
                                    new Repository("mirror", "https://elsewhere.example/m.git")),
                            "2")
                    : new RepositoryPage(List.of(), null);
        }

        @Override
        public boolean installation(final ForgeAccess access) {
            call("installation", access);
            return true;
        }

        @Override
        public @Nullable String revision(final ForgeAccess access, final String repository) {
            call("revision", access);
            return repository.endsWith("/empty") ? null : "c".repeat(40);
        }

        @Override
        public ReachablePage reachable(
                final ForgeAccess access,
                final @Nullable String search,
                final @Nullable String cursor) {
            call("reachable", access);
            return "app".equals(search) && cursor == null
                    ? new ReachablePage(
                            List.of(
                                    new ReachableRepository(
                                            "acme/app",
                                            "https://forge.example/acme/app",
                                            "git@forge.example:acme/app.git",
                                            "main",
                                            true,
                                            Boolean.FALSE)),
                            "2")
                    : new ReachablePage(
                            List.of(
                                    new ReachableRepository(
                                            "acme/empty",
                                            "https://forge.example/acme/empty",
                                            null,
                                            null,
                                            false,
                                            null)),
                            null);
        }
    }
}
