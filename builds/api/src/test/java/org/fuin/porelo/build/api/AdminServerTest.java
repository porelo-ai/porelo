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
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The adapter's side of the administration contract, through the server with a stand-in writer. */
class AdminServerTest {

    private static final String API = "https://forge.example/";

    private static final String KEY = "ssh-ed25519 AAAA marker";

    @TempDir Path directory;

    @Test
    void anAdapterThatServesAdministrationServesExactlyTheMethodsItsDescriptionDeclares() {
        final Set<String> declared =
                Pattern.compile("(?m)^method (\\w+)\\(")
                        .matcher(BuildServer.idl(AdminProtocol.INTERFACE))
                        .results()
                        .map(match -> AdminProtocol.INTERFACE + "." + match.group(1))
                        .collect(Collectors.toSet());
        assertThat(declared)
                .as("the administration contract writes deploy keys and repositories alone")
                .containsExactlyInAnyOrder(
                        AdminProtocol.DEPLOY_KEYS,
                        AdminProtocol.ADD_DEPLOY_KEY,
                        AdminProtocol.REMOVE_DEPLOY_KEY,
                        AdminProtocol.CREATE_REPOSITORY);
        try (BuildServer server = new BuildServer(new Admin(ALL), directory.resolve("a.sock"))) {
            assertThat(
                            server.methodNames().stream()
                                    .filter(name -> name.startsWith(AdminProtocol.INTERFACE + ".")))
                    .as("registered administration methods match the published description")
                    .containsExactlyInAnyOrderElementsOf(declared);
        }
    }

    @Test
    void eachCallIsAnsweredAsTheWriterSaid() throws IOException {
        final Admin writer = new Admin(ALL);
        try (BuildServer server = new BuildServer(writer, directory.resolve("a.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                assertThat(
                                client.call(
                                        AdminProtocol.DEPLOY_KEYS,
                                        access(Map.of("repository", "o/r"))))
                        .isEqualTo(
                                Map.of(
                                        "keys",
                                        List.of(
                                                Map.of(
                                                        "id",
                                                        "7",
                                                        "title",
                                                        "porelo",
                                                        "key",
                                                        KEY,
                                                        "readOnly",
                                                        Boolean.TRUE))));
                assertThat(client.call(AdminProtocol.ADD_DEPLOY_KEY, add("o/r", KEY)))
                        .as("the same key already there is answered as it is")
                        .isEqualTo(Map.of("id", "7", "added", Boolean.FALSE));
                assertThat(client.call(AdminProtocol.ADD_DEPLOY_KEY, add("o/r", "ssh-ed25519 B")))
                        .isEqualTo(Map.of("id", "8", "added", Boolean.TRUE));
                assertThat(
                                client.call(
                                        AdminProtocol.REMOVE_DEPLOY_KEY,
                                        access(Map.of("repository", "o/r", "id", "7"))))
                        .isEqualTo(Map.of());
                assertThat(client.call(AdminProtocol.CREATE_REPOSITORY, create("fresh")))
                        .isEqualTo(
                                Map.of(
                                        "url",
                                        "https://forge.example/org/fresh",
                                        "created",
                                        Boolean.TRUE));
                final Map<String, Object> without = new LinkedHashMap<>(create("fresh"));
                without.remove("private");
                assertThatThrownBy(() -> client.call(AdminProtocol.CREATE_REPOSITORY, without))
                        .as("private is required, so a repository is never made public by default")
                        .isInstanceOfSatisfying(
                                VarlinkException.class,
                                refused ->
                                        assertThat(refused.getParameters())
                                                .containsEntry("parameter", "private"));
            }
        }
        assertThat(writer.called)
                .containsExactly(
                        "deployKeys o/r",
                        "addDeployKey o/r " + KEY + " true",
                        "addDeployKey o/r ssh-ed25519 B true",
                        "removeDeployKey o/r 7",
                        "createRepository org fresh true");
    }

    @Test
    void aFunctionTheDescribeLeavesOutIsAnsweredNotSupportedAndTheWriterIsNeverCalled()
            throws IOException {
        final Admin writer = new Admin(Set.of("repository-create"));
        try (BuildServer server = new BuildServer(writer, directory.resolve("a.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                for (final Map.Entry<String, Map<String, Object>> call :
                        Map.of(
                                        AdminProtocol.DEPLOY_KEYS,
                                        access(Map.of("repository", "o/r")),
                                        AdminProtocol.ADD_DEPLOY_KEY,
                                        add("o/r", KEY),
                                        AdminProtocol.REMOVE_DEPLOY_KEY,
                                        access(Map.of("repository", "o/r", "id", "7")))
                                .entrySet()) {
                    assertThatThrownBy(() -> client.call(call.getKey(), call.getValue()))
                            .as(call.getKey())
                            .isInstanceOfSatisfying(
                                    VarlinkException.class,
                                    refused -> {
                                        assertThat(refused.getErrorName())
                                                .isEqualTo(AdminProtocol.NOT_SUPPORTED);
                                        assertThat(refused.getParameters())
                                                .containsEntry("function", "deploy-keys");
                                    });
                }
                assertThat(client.call(AdminProtocol.CREATE_REPOSITORY, create("fresh")))
                        .as("a function it serves is called")
                        .containsEntry("created", Boolean.TRUE);
            }
        }
        assertThat(writer.called).containsExactly("createRepository org fresh true");
    }

    @Test
    void eachRefusalReachesTheWireUnderItsErrorNameAndALostWriteIsWriteOutcomeUnknown()
            throws IOException {
        try (BuildServer server = new BuildServer(new Admin(ALL), directory.resolve("a.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                for (final ForgeAdminRefused.Reason reason : ForgeAdminRefused.Reason.values()) {
                    assertThatThrownBy(
                                    () ->
                                            client.call(
                                                    AdminProtocol.ADD_DEPLOY_KEY,
                                                    add("refuse-" + reason.name(), KEY)))
                            .as(reason.name())
                            .isInstanceOfSatisfying(
                                    VarlinkException.class,
                                    refused -> {
                                        assertThat(refused.getErrorName())
                                                .isEqualTo(
                                                        "org.fuin.porelo.Admin1." + reason.wire());
                                        assertThat(DirectoryServerTest.said(refused))
                                                .as("no key and no token in the error")
                                                .isEqualTo(
                                                        reason
                                                                        == ForgeAdminRefused.Reason
                                                                                .RATE_LIMITED
                                                                ? Map.of("retryAfter", 30L)
                                                                : Map.of());
                                    });
                }
                for (final Map.Entry<String, Map<String, Object>> write :
                        Map.of(
                                        AdminProtocol.REMOVE_DEPLOY_KEY,
                                        access(Map.of("repository", "lost", "id", "7")),
                                        AdminProtocol.CREATE_REPOSITORY,
                                        create("lost"))
                                .entrySet()) {
                    assertThatThrownBy(() -> client.call(write.getKey(), write.getValue()))
                            .as(write.getKey())
                            .isInstanceOfSatisfying(
                                    VarlinkException.class,
                                    refused ->
                                            assertThat(refused.getErrorName())
                                                    .isEqualTo(
                                                            "org.fuin.porelo.Admin1.WriteOutcomeUnknown"));
                }
            }
        }
    }

    @Test
    void anAdapterDescribingAdministrationItDoesNotImplementIsRefusedAtStart() {
        final BuildReader describesOnly =
                new BuildReader() {
                    @Override
                    public AdapterDescription describe() {
                        return new Admin(ALL).describe();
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
        assertThatThrownBy(() -> new BuildServer(describesOnly, directory.resolve("a.sock")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("describes an admin service it does not implement");
    }

    private static Map<String, Object> add(final String repository, final String key) {
        return access(
                Map.of(
                        "repository",
                        repository,
                        "title",
                        "porelo",
                        "key",
                        key,
                        "readOnly",
                        Boolean.TRUE));
    }

    private static Map<String, Object> create(final String name) {
        return access(Map.of("organization", "org", "name", name, "private", Boolean.TRUE));
    }

    private static Map<String, Object> access(final Map<String, Object> parameters) {
        final Map<String, Object> with = new LinkedHashMap<>(parameters);
        with.put("api", API);
        with.put("token", "marker");
        return with;
    }

    private static final Set<String> ALL = Set.of("deploy-keys", "repository-create");

    /**
     * A stand-in writer: one deploy key {@code 7}, recording each write. A repository named {@code
     * refuse-<REASON>} is refused for that reason, a rate limit for 30 seconds, and one named
     * {@code lost} loses the write's answer.
     */
    private static final class Admin implements BuildReader, AdminWriter {

        private final Set<String> described;

        final List<String> called = new ArrayList<>();

        Admin(final Set<String> described) {
            this.described = described;
        }

        @Override
        public AdapterDescription describe() {
            return AdapterDescription.of(
                    "admin",
                    List.of(),
                    AdapterDescription.Service.of(
                            ForgeContracts.ADMIN,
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

        private static void refuse(final String name) {
            if (name.equals("lost")) {
                throw new ForgeAdminRefused(ForgeAdminRefused.Reason.WRITE_OUTCOME_UNKNOWN);
            }
            if (name.startsWith("refuse-")) {
                final ForgeAdminRefused.Reason reason =
                        ForgeAdminRefused.Reason.valueOf(name.substring(7));
                throw reason == ForgeAdminRefused.Reason.RATE_LIMITED
                        ? ForgeAdminRefused.rateLimited(30)
                        : new ForgeAdminRefused(reason);
            }
        }

        @Override
        public List<DeployKey> deployKeys(final ForgeAccess access, final String repository) {
            called.add("deployKeys " + repository);
            return List.of(new DeployKey("7", "porelo", KEY, true));
        }

        @Override
        public DeployKeyAdded addDeployKey(
                final ForgeAccess access,
                final String repository,
                final String title,
                final String key,
                final boolean readOnly) {
            refuse(repository);
            called.add("addDeployKey " + repository + " " + key + " " + readOnly);
            return KEY.equals(key) ? new DeployKeyAdded("7", false) : new DeployKeyAdded("8", true);
        }

        @Override
        public void removeDeployKey(
                final ForgeAccess access, final String repository, final String id) {
            refuse(repository);
            called.add("removeDeployKey " + repository + " " + id);
        }

        @Override
        public RepositoryCreated createRepository(
                final ForgeAccess access,
                final String organization,
                final String name,
                final boolean isPrivate) {
            refuse(name);
            called.add("createRepository " + organization + " " + name + " " + isPrivate);
            return new RepositoryCreated(
                    "https://forge.example/" + organization + "/" + name, true);
        }
    }
}
