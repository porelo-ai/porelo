package org.fuin.porelo.ecosystem.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.fuin.porelo.contracts.adapter.ecosystem.ConfigureAnswer;
import org.fuin.porelo.contracts.adapter.ecosystem.DetectAnswer;
import org.fuin.porelo.contracts.http.ContractException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EcosystemServerTest {

    @TempDir Path directory;

    @Test
    void servesExactlyTheCallsTheContractDeclares() {
        // Harm: a call the contract declares is answered as unknown by every plugin.
        final Set<String> declared =
                EcosystemContracts.BUILD_TOOL.functions().stream()
                        .flatMap(function -> function.calls().stream())
                        .map(call -> "/Ecosystem/" + call)
                        .collect(Collectors.toSet());
        assertThat(declared)
                .as("the paths callers name are the contract's")
                .containsExactlyInAnyOrder(
                        EcosystemProtocol.DETECT,
                        EcosystemProtocol.RESOLVE,
                        EcosystemProtocol.CONFIGURE,
                        EcosystemProtocol.OFFERED_CREDENTIALS,
                        EcosystemProtocol.OFFERED_SECRET);
        assertThat(
                        EcosystemServer.settings(
                                        new FakeEcosystem(),
                                        directory.resolve("p.sock"),
                                        java.util.function.UnaryOperator.identity())
                                .routes()
                                .stream()
                                .filter(
                                        routes ->
                                                routes.contract()
                                                        .equals(EcosystemContracts.BUILD_TOOL))
                                .flatMap(routes -> routes.routes().stream())
                                .map(route -> route.operation().path()))
                .containsExactlyInAnyOrderElementsOf(declared);
    }

    @Test
    void answersNotSupportedForAFunctionItsDescribeLeavesOutWithoutCallingThePlugin() {
        // Harm: a plugin is made to give a secret through a function it never said it serves.
        final List<String> called = new java.util.concurrent.CopyOnWriteArrayList<>();
        final Ecosystem silent =
                new EarlierEcosystem() {
                    @Override
                    public String offeredSecret(
                            final Path project, final Path home, final String id) {
                        called.add(id);
                        return "not-a-real-one";
                    }
                };
        try (EcosystemServer server = new EcosystemServer(silent, directory.resolve("p.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (SocketClient client = new SocketClient(server.socketPath())) {
                assertThatThrownBy(
                                () ->
                                        client.call(
                                                EcosystemProtocol.OFFERED_SECRET,
                                                Map.of("directory", "/d", "home", "/p", "id", "a")))
                        .isInstanceOfSatisfying(
                                ContractException.class,
                                said -> {
                                    assertThat(said.error()).isEqualTo("NotSupported");
                                    assertThat(said.parameters().get("function"))
                                            .isEqualTo("offered-secret");
                                });
            }
        }
        assertThat(called).as("the plugin is not asked").isEmpty();
    }

    @Test
    void describesItselfAndAnswersDetectAndConfigureOnTheWire() {
        try (EcosystemServer server =
                new EcosystemServer(new FakeEcosystem(), directory.resolve("p.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (SocketClient client = new SocketClient(server.socketPath())) {

                final Map<String, Object> described = client.call("/Adapter/Describe", Map.of());
                assertThat(org.fuin.porelo.wire.adapter.AdapterDescription.parse(described, "fake"))
                        .isEqualTo(new FakeEcosystem().describe());
                assertThat(described).containsEntry("adapter", "fake");

                final Map<String, Object> detected =
                        client.call(
                                EcosystemProtocol.DETECT,
                                Map.of("directory", "/work/project", "home", "/people/one"));
                final Detection detection =
                        EcosystemMapper.detection(WireDocuments.read(DetectAnswer.read(detected)));
                assertThat(detected.get("findings"))
                        .as("the enums go on the wire by their names in the contract")
                        .asString()
                        .contains("TOOLS", "RULES", "CHECKOUT", "YOURS");
                assertThat(detection.findings())
                        .extracting(Finding::note)
                        .containsExactly("/work/project", "/people/one");

                assertThat(
                                files(
                                        client.call(
                                                EcosystemProtocol.CONFIGURE,
                                                Map.of(
                                                        "repositories",
                                                        List.of(
                                                                Map.of(
                                                                        "name",
                                                                        "corp",
                                                                        "url",
                                                                        "http://127.0.0.1:1/corp/"))))))
                        .containsExactly(new File(".fake/corp", "http://127.0.0.1:1/corp/", false));
            }
        }
    }

    @Test
    void sendsARefusalAsTheContractsErrorOfThatName() {
        try (EcosystemServer server =
                new EcosystemServer(new FakeEcosystem(), directory.resolve("p.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (SocketClient client = new SocketClient(server.socketPath())) {

                assertThatThrownBy(
                                () ->
                                        client.call(
                                                EcosystemProtocol.DETECT,
                                                Map.of("directory", "/w/other", "home", "/p")))
                        .isInstanceOfSatisfying(
                                ContractException.class,
                                said -> assertThat(said.error()).isEqualTo("NotRecognized"));
                assertThatThrownBy(
                                () ->
                                        client.call(
                                                EcosystemProtocol.DETECT,
                                                Map.of("directory", "/w/locked", "home", "/p")))
                        .isInstanceOfSatisfying(
                                ContractException.class,
                                said -> {
                                    assertThat(said.error()).isEqualTo("Unreadable");
                                    assertThat(said.parameters().get("detail"))
                                            .isEqualTo("pom.xml: permission");
                                });
            }
        }
    }

    @Test
    void refusesACallWithoutItsParametersNamingTheOneMissing() {
        try (EcosystemServer server =
                new EcosystemServer(new FakeEcosystem(), directory.resolve("p.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (SocketClient client = new SocketClient(server.socketPath())) {

                assertInvalid(client, EcosystemProtocol.DETECT, Map.of("home", "/p"), "directory");
                assertInvalid(client, EcosystemProtocol.DETECT, Map.of("directory", "/d"), "home");
                assertInvalid(
                        client,
                        EcosystemProtocol.DETECT,
                        Map.of("directory", "/d\u0000", "home", "/p"),
                        "directory");
                assertInvalid(client, EcosystemProtocol.CONFIGURE, Map.of(), "repositories");
                assertInvalid(
                        client,
                        EcosystemProtocol.CONFIGURE,
                        Map.of("repositories", List.of(Map.of("name", "no-url"))),
                        "repositories[0].url");
            }
        }
    }

    private static void assertInvalid(
            final SocketClient client,
            final String method,
            final Map<String, Object> parameters,
            final String parameter) {
        assertThatThrownBy(() -> client.call(method, parameters))
                .isInstanceOfSatisfying(
                        ContractException.class,
                        said -> {
                            assertThat(said.error()).isEqualTo("InvalidParameter");
                            assertThat(said.parameters().get("parameter")).isEqualTo(parameter);
                        });
    }

    @Test
    void handsTheProjectsExtensionToTheAdapterUnchanged() {

        // A tool's peculiarity, such as one repository standing in for all, has no field of its
        // own in the contract: it reaches the adapter in the block the project keeps for it.
        try (EcosystemServer server =
                new EcosystemServer(new FakeEcosystem(), directory.resolve("p.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (SocketClient client = new SocketClient(server.socketPath())) {

                final List<File> files =
                        files(
                                client.call(
                                        EcosystemProtocol.CONFIGURE,
                                        Map.of(
                                                "repositories",
                                                List.of(Map.of("name", "corp", "url", CORP)),
                                                "extension",
                                                Map.of("mirrorOf", Map.of("corp", "*")))));

                assertThat(files)
                        .as("the block arrived as it was sent")
                        .contains(
                                new File(
                                        ".fake/extension",
                                        "{\"mirrorOf\":{\"corp\":\"*\"}}",
                                        false));
            }
        }
    }

    @Test
    void anAdapterBuiltBeforeTheExtensionAnswersACallThatCarriesOne() {
        try (EcosystemServer server =
                new EcosystemServer(new EarlierEcosystem(), directory.resolve("p.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (SocketClient client = new SocketClient(server.socketPath())) {

                final List<File> files =
                        files(
                                client.call(
                                        EcosystemProtocol.CONFIGURE,
                                        Map.of(
                                                "repositories",
                                                List.of(Map.of("name", "corp", "url", CORP)),
                                                "extension",
                                                Map.of("mirrorOf", Map.of("corp", "*")))));

                assertThat(files)
                        .as("it answers as it always did")
                        .containsExactly(new File(".earlier/corp", CORP, false));
            }
        }
    }

    @Test
    void refusesAnExtensionThatIsNoObject() {
        try (EcosystemServer server =
                new EcosystemServer(new FakeEcosystem(), directory.resolve("p.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (SocketClient client = new SocketClient(server.socketPath())) {

                assertThatThrownBy(
                                () ->
                                        client.call(
                                                EcosystemProtocol.CONFIGURE,
                                                Map.of(
                                                        "repositories",
                                                        List.of(
                                                                Map.of(
                                                                        "name", "corp", "url",
                                                                        CORP)),
                                                        "extension",
                                                        "mirrorOf=*")))
                        .as("a block of the wrong type is never read as none")
                        .isInstanceOfSatisfying(
                                ContractException.class,
                                said ->
                                        assertThat(said.parameters().get("parameter"))
                                                .isEqualTo("extension"));
                assertThatThrownBy(
                                () ->
                                        client.call(
                                                EcosystemProtocol.CONFIGURE,
                                                Map.of(
                                                        "repositories",
                                                        List.of(),
                                                        "extension",
                                                        Map.of(" ", "v"))))
                        .as("nor one the contract does not carry")
                        .isInstanceOfSatisfying(
                                ContractException.class,
                                said ->
                                        assertThat(said.parameters().get("parameter"))
                                                .isEqualTo("extension"));
            }
        }
    }

    private static List<File> files(final Map<String, Object> answer) {
        return WireDocuments.read(ConfigureAnswer.read(answer)).files().stream()
                .map(EcosystemMapper::own)
                .toList();
    }

    private static final String CORP = "http://127.0.0.1:1/corp/";

    /** An adapter as one was built before the extension: it implements only the first method. */
    private static class EarlierEcosystem implements Ecosystem {

        @Override
        public String ecosystem() {
            return "earlier";
        }

        @Override
        public org.fuin.porelo.wire.adapter.AdapterDescription describe() {
            return org.fuin.porelo.wire.adapter.AdapterDescription.of(
                    ecosystem(),
                    java.util.List.of(),
                    org.fuin.porelo.wire.adapter.AdapterDescription.Service.of(
                            EcosystemContracts.BUILD_TOOL,
                            java.util.List.of("basic", "header"),
                            "detect",
                            "configure"));
        }

        @Override
        public Detection detect(final Path project, final Path home) {
            return new Detection(new ProjectKind("java", "Java"), List.of(), List.of(), List.of());
        }

        @Override
        public List<File> configure(final List<Repository> repositories) {
            return repositories.stream()
                    .map(each -> new File(".earlier/" + each.name(), each.url(), false))
                    .toList();
        }
    }
}
