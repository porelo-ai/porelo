package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.ecosystem.api.Detection;
import org.fuin.porelo.ecosystem.api.Ecosystem;
import org.fuin.porelo.ecosystem.api.EcosystemMain;
import org.fuin.porelo.ecosystem.api.File;
import org.fuin.porelo.ecosystem.api.Finding;
import org.fuin.porelo.ecosystem.api.ProjectKind;
import org.fuin.porelo.ecosystem.api.Repository;
import org.fuin.porelo.ecosystem.api.Unplaced;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.fuin.porelo.testing.DaemonClient;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.testing.RecordedHere;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A window's way to the ecosystems a machine has and what each answers for a checkout. */
class EcosystemsMethodTest {

    /** What the plugin's settings file holds, which never crosses the socket. */
    static final String SECRET = "<password>hunter2</password>";

    @TempDir Path dir;

    private PoreloContext context;

    private Path checkout;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    /** A plugin over the real protocol, as the daemon asks one. */
    public static final class Plugin implements Ecosystem {

        /**
         * Serves the fixture.
         *
         * @param args What the protocol passes.
         */
        public static void main(final String[] args) {
            EcosystemMain.run(new Plugin(), args);
        }

        @Override
        public org.fuin.porelo.wire.adapter.AdapterDescription describe() {
            return org.fuin.porelo.wire.adapter.AdapterDescription.of(
                    "maven",
                    List.of(),
                    org.fuin.porelo.wire.adapter.AdapterDescription.Service.of(
                            org.fuin.porelo.ecosystem.api.EcosystemContracts.BUILD_TOOL,
                            List.of("basic", "header"),
                            "detect",
                            "configure"));
        }

        @Override
        public Detection detect(final Path directory, final Path home) {
            return new Detection(
                    new ProjectKind("test", "Test"),
                    List.of(
                            new Finding(
                                    Finding.Part.TOOLS,
                                    "java.version",
                                    "25",
                                    "pom.xml",
                                    14,
                                    Finding.Origin.CHECKOUT,
                                    false,
                                    directory.toString())),
                    List.of(),
                    List.of(new Unplaced("Dockerfile", 3, "a container is built here", false)));
        }

        @Override
        public List<File> configure(final List<Repository> repositories) {
            return List.of(new File(".m2/settings.xml", SECRET, true));
        }
    }

    @BeforeEach
    void machine() throws Exception {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        checkout = Files.createDirectories(dir.resolve("work/shop")).toRealPath();
        runner.answering("--show-toplevel", checkout.toString());
        runner.answering("get-url origin", "https://forge.example/acme/shop.git");
        final Path plugin =
                org.fuin.porelo.testing.Adapters.file(
                        context.paths().adapterRoots().getFirst(), "maven");
        Files.writeString(
                plugin,
                "#!/bin/sh\nexec '"
                        + Path.of(System.getProperty("java.home"), "bin/java")
                        + "' -Xmx256m -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + Plugin.class.getName()
                        + "' \"$@\"\n");
        Files.setPosixFilePermissions(plugin, PosixFilePermissions.fromString("rwx------"));
    }

    private interface Calls {
        void with(DaemonClient client) throws Exception;
    }

    private void serving(final Calls calls) throws Exception {
        try (DaemonSocket server = PoreloDaemon.serving(context, dir.resolve("porelod.sock"))) {
            Thread.ofVirtual().start(server);
            try (DaemonClient client = new DaemonClient(server.socket())) {
                calls.with(client);
            }
        }
    }

    @Test
    void listsTheInstalledPluginsWithTheirServices() throws Exception {
        serving(
                client -> {
                    final var reply = client.call("Ecosystems", Map.of());
                    assertThat((List<?>) reply.get("ecosystems"))
                            .as("the plugin by name, with its own and its contract's version")
                            .singleElement()
                            .asInstanceOf(
                                    org.assertj.core.api.InstanceOfAssertFactories.map(
                                            String.class, Object.class))
                            .containsEntry("name", "maven")
                            .containsEntry("adapter", "maven")
                            .containsEntry(
                                    "services",
                                    List.of(
                                            Map.of(
                                                    "name",
                                                    "build-tool",
                                                    "contract",
                                                    "Ecosystem",
                                                    "version",
                                                    Long.valueOf(6),
                                                    "functions",
                                                    List.of("detect", "configure"),
                                                    "credentialKinds",
                                                    List.of("basic", "header"))))
                            .doesNotContainKey("refusal");
                    assertThat(reply).as("no checkout, nothing asked").doesNotContainKey("placing");
                });
    }

    @Test
    void answersForACheckoutWhatThePluginFindsAndNeverWhatAFileHolds() throws Exception {
        serving(
                client -> {
                    final var reply =
                            client.call("Ecosystems", Map.of("checkout", checkout.toString()));
                    assertThat((List<?>) reply.get("placing"))
                            .as("the plugin, asked about the checkout itself")
                            .singleElement()
                            .asInstanceOf(
                                    org.assertj.core.api.InstanceOfAssertFactories.map(
                                            String.class, Object.class))
                            .containsEntry("ecosystem", "maven")
                            .containsEntry("outcome", "DETECTED")
                            .containsEntry(
                                    "unplaced",
                                    List.of(
                                            Map.of(
                                                    "file",
                                                    "Dockerfile",
                                                    "line",
                                                    Long.valueOf(3),
                                                    "note",
                                                    "a container is built here")))
                            .containsEntry("files", List.of());
                    assertThat(String.valueOf(reply.get("placing")))
                            .as("its finding, read in the checkout a first start reads")
                            .contains("java.version", checkout.toString());
                    assertThat(String.valueOf(reply))
                            .as("a settings file's content never crosses the socket")
                            .doesNotContain("hunter2");
                });
    }

    @Test
    void aCallAndWhatItAsksOfAPluginAreInTheTraceTheCallerSent() throws Exception {
        final String sent = "00-%s-%s-01".formatted("5".repeat(32), "6".repeat(16));
        try (RecordedHere recorded = new RecordedHere()) {
            serving(
                    client -> {
                        client.traced(
                                "Ecosystems",
                                Map.of("checkout", checkout.toString()),
                                sent,
                                "vendor=marker-value");
                        // A call is measured after its answer; the next one starts later.
                        client.call("Info", Map.of());
                    });

            final var served = recorded.finished(DaemonClient.path("Ecosystems"));
            assertThat(served.kind()).isEqualTo(TelemetryInMemory.Kind.SERVER);
            assertThat(served.traceId()).isEqualTo("5".repeat(32));
            assertThat(served.parentId()).isEqualTo("6".repeat(16));
            assertThat(served.attributes()).containsEntry("porelo.call.outcome", "ok");
            final var asked = recorded.finished("Ecosystem/Detect");
            assertThat(asked.kind()).isEqualTo(TelemetryInMemory.Kind.CLIENT);
            assertThat(asked.parentId()).as("a call of the served call").isEqualTo(served.spanId());
            assertThat(asked.attributes())
                    .containsEntry("process.executable.name", "maven")
                    .containsEntry("porelo.call.outcome", "ok");
            assertThat(recorded.measures())
                    .as("both sides are counted, the adapter's by its name")
                    .anySatisfy(
                            each -> {
                                assertThat(each.name()).isEqualTo("rpc.server.call.duration");
                                assertThat(each.attributes())
                                        .containsEntry("rpc.method", "Ecosystems");
                            })
                    .anySatisfy(
                            each -> {
                                assertThat(each.name()).isEqualTo("rpc.client.call.duration");
                                assertThat(each.attributes())
                                        .containsEntry("rpc.method", "Detect")
                                        .containsEntry("process.executable.name", "maven");
                            });
            assertThat(recorded.spans() + " " + recorded.measures())
                    .as("neither what the caller added to its trace nor a path it named")
                    .doesNotContain("marker-value", checkout.toString());
        }
    }

    @Test
    void refusesARelativeCheckoutAsAFirstStartDoes() throws Exception {
        serving(
                client ->
                        assertThatThrownBy(
                                        () ->
                                                client.call(
                                                        "Ecosystems",
                                                        Map.of("checkout", "work/shop")))
                                .as("a daemon's own directory is never the person's")
                                .isInstanceOfSatisfying(
                                        ContractException.class,
                                        refused ->
                                                assertThat(refused.error())
                                                        .isEqualTo("FirstStartRefused")));
    }

    @Test
    void refusesACheckoutThatNamesNoPathAsNoCheckout() throws Exception {
        serving(
                client ->
                        assertThatThrownBy(
                                        () ->
                                                client.call(
                                                        "Ecosystems",
                                                        Map.of("checkout", "/work\u0000shop")))
                                .as("a name no file system takes is no checkout, never a failure")
                                .isInstanceOfSatisfying(
                                        ContractException.class,
                                        refused -> {
                                            assertThat(refused.error())
                                                    .isEqualTo("FirstStartRefused");
                                            assertThat(refused.parameters())
                                                    .containsEntry("reason", "NOT_A_CHECKOUT");
                                        }));
    }

    @Test
    void aPluginDirectoryThatCannotBeListedIsNamedPrintably() throws Exception {
        final Path data = dir.resolve("da\u001b[2Jta");
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_DATA_HOME" -> data.toString();
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        // A file where the directory belongs: listing it fails for any account, root too.
        final Path plugins = context.paths().adapterRoots().getFirst();
        Files.createDirectories(plugins.getParent());
        Files.writeString(plugins, "no directory");
        serving(
                client ->
                        assertThatThrownBy(() -> client.call("Ecosystems", Map.of()))
                                .isInstanceOfSatisfying(
                                        ContractException.class,
                                        refused -> {
                                            assertThat(refused.error())
                                                    .isEqualTo("EcosystemsNotListed");
                                            assertThat(
                                                            String.valueOf(
                                                                    refused.parameters()
                                                                            .get("detail")))
                                                    .as(
                                                            "a path from the account never steers"
                                                                    + " the terminal that shows it")
                                                    .contains("adapters")
                                                    .doesNotContain("\u001b");
                                        }));
    }
}
