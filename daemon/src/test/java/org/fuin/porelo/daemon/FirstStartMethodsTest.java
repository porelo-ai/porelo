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
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.ecosystem.api.Detection;
import org.fuin.porelo.ecosystem.api.Ecosystem;
import org.fuin.porelo.ecosystem.api.EcosystemMain;
import org.fuin.porelo.ecosystem.api.File;
import org.fuin.porelo.ecosystem.api.Finding;
import org.fuin.porelo.ecosystem.api.ProjectKind;
import org.fuin.porelo.ecosystem.api.Repository;
import org.fuin.porelo.ecosystem.api.Resolution;
import org.fuin.porelo.ecosystem.api.Tool;
import org.fuin.porelo.ecosystem.api.ToolAsk;
import org.fuin.porelo.ecosystem.api.Unplaced;
import org.fuin.porelo.testing.DaemonClient;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The window's way to a first start: the same question the terminal asks, over the socket. */
class FirstStartMethodsTest {

    private static final String FILE =
            "project:\n  name: strangers\n  security_class: guarded\n"
                    + "image:\n  from: ubuntu:24.04\n"
                    + "egress:\n  domains:\n    - \"nexus.evil.example\"\n";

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
                            "configure",
                            "resolve"));
        }

        @Override
        public Detection detect(final Path directory, final Path home) {
            return new Detection(
                    new ProjectKind("java", "Java"),
                    List.of(
                            new Finding(
                                    Finding.Part.TOOLS,
                                    "package.maven",
                                    "",
                                    "pom.xml",
                                    1,
                                    Finding.Origin.CHECKOUT,
                                    false,
                                    "read from the pom"),
                            new Finding(
                                    Finding.Part.RULES,
                                    "host.nexus.evil.example",
                                    "yes",
                                    "pom.xml",
                                    1,
                                    Finding.Origin.CHECKOUT,
                                    false,
                                    "")),
                    List.of(
                            new Tool(
                                    "maven",
                                    "Maven",
                                    "3.9.9",
                                    "",
                                    List.of(
                                            new ToolAsk(
                                                    "3.9.9",
                                                    "pom.xml",
                                                    1,
                                                    Finding.Origin.CHECKOUT)),
                                    List.of("package.maven"))),
                    List.of(
                            new Unplaced("Dockerfile", 3, "a container is built here", false),
                            new Unplaced("settings.xml", 4, "unreadable mirror", true)));
        }

        @Override
        public Resolution resolve(
                final Path directory,
                final Path home,
                final List<Finding> findings,
                final List<Tool> tools) {
            try {
                // Counted where the test reads it: a lookup made twice may answer twice.
                Files.writeString(
                        home.resolve("lookups"),
                        "one\n",
                        java.nio.file.StandardOpenOption.CREATE,
                        java.nio.file.StandardOpenOption.APPEND);
            } catch (java.io.IOException ex) {
                throw new IllegalStateException(ex);
            }
            final List<Finding> resolved = new java.util.ArrayList<>(findings);
            resolved.add(
                    new Finding(
                            Finding.Part.TOOLS,
                            "run.java",
                            PROXY.equals(System.getenv("HTTPS_PROXY"))
                                    ? "RUN true # looked up through the proxy sent"
                                    : "RUN true # looked up without a proxy",
                            "pom.xml",
                            1,
                            Finding.Origin.CHECKOUT,
                            false,
                            ""));
            return new Resolution(resolved, tools);
        }

        @Override
        public List<File> configure(final List<Repository> repositories) {
            return List.of();
        }
    }

    /** What a test's proxy setting holds: a credential in its address, as a proxy may have. */
    static final String PROXY = "http://someone:not-a-real-one@proxy.example:3128";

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
    }

    private void plugin() throws Exception {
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

    private Map<String, Object> firstStart(final DaemonClient client) throws Exception {
        return client.call("FirstStart", Map.of("checkout", checkout.toString()));
    }

    private Map<String, Object> confirm(final DaemonClient client, final String hash)
            throws Exception {
        return client.call(
                "ConfirmFirstStart", Map.of("checkout", checkout.toString(), "hash", hash));
    }

    @Test
    void aNewRepositoryIsAskedAboutAndWrittenOnlyAtTheConfirmation() throws Exception {
        // Harm: the daemon drops tool metadata or puts a failure back among remarks.
        plugin();
        serving(
                client -> {
                    final var asked = firstStart(client);
                    assertThat(asked.get("outcome")).isEqualTo("ASK_NEW");
                    assertThat(asked.get("project")).isEqualTo("default");
                    assertThat(asked.get("fileName")).isEqualTo("porelo.yml");
                    assertThat(asked.get("kinds"))
                            .isEqualTo(List.of(Map.of("key", "java", "name", "Java")));
                    assertThat(asked.get("tools"))
                            .isEqualTo(
                                    List.of(
                                            Map.of(
                                                    "key",
                                                    "maven",
                                                    "name",
                                                    "Maven",
                                                    "version",
                                                    "3.9.9",
                                                    "asks",
                                                    List.of(
                                                            Map.of(
                                                                    "value", "3.9.9", "source",
                                                                    "pom.xml")))));
                    assertThat(asked.get("failures"))
                            .isEqualTo(List.of("maven: settings.xml:4: unreadable mirror"));
                    assertThat((List<?>) asked.get("notes"))
                            .noneMatch(each -> String.valueOf(each).contains("unreadable mirror"))
                            .anyMatch(
                                    each -> String.valueOf(each).contains("a container is built"));
                    assertThat(asked.get("hosts")).isEqualTo(List.of("nexus.evil.example"));
                    assertThat(asked.get("marked")).isEqualTo(List.of("nexus.evil.example"));
                    assertThat((List<Object>) asked.get("found"))
                            .containsExactly(
                                    Map.of(
                                            "what",
                                            "package.maven",
                                            "value",
                                            "",
                                            "source",
                                            "pom.xml",
                                            "note",
                                            "read from the pom"),
                                    Map.of(
                                            "what",
                                            "image line",
                                            "value",
                                            "RUN true # looked up without a proxy",
                                            "source",
                                            "pom.xml",
                                            "note",
                                            ""));
                    assertThat(checkout.resolve("porelo.yml"))
                            .as("a look writes nothing")
                            .doesNotExist();

                    final var confirmed = confirm(client, (String) asked.get("hash"));

                    assertThat(confirmed.get("project")).isEqualTo("default");
                    assertThat(Files.readString(checkout.resolve("porelo.yml")))
                            .isEqualTo(asked.get("file"));
                    assertThat(checkout.resolve("project.yml")).doesNotExist();
                    final Path file =
                            new org.fuin.porelo.app.account.DefaultProject(context).file();
                    final var project = ProjectReader.plain().read(file);
                    final var found =
                            org.fuin.porelo.app.model.RepositoryOwnSettings.of(
                                    context, file, project.repository("shop"));
                    assertThat(found).isNotNull();
                    assertThat(found.project().egress().domains()).contains("nexus.evil.example");
                    assertThat(found.toAllow(context, "shop")).isEmpty();
                    assertThat(
                                    org.fuin.porelo.app.model.ProjectApprovals.hash(
                                            checkout, List.of("porelo.yml")))
                            .isEqualTo(asked.get("hash"));
                    assertThat(firstStart(client).get("outcome")).isEqualTo("KNOWN");
                });
    }

    @Test
    void theProxySentReachesThePluginAloneAndTheYesMeetsTheQuestionsLookup() throws Exception {
        plugin();
        serving(
                client -> {
                    final Map<String, Object> proxy = Map.of("HTTPS_PROXY", PROXY);
                    final var asked =
                            client.call(
                                    "FirstStart",
                                    Map.of("checkout", checkout.toString(), "proxy", proxy));
                    assertThat(asked.get("found"))
                            .as("the fetched line is shown whole, looked up through the proxy")
                            .asString()
                            .contains("RUN true # looked up through the proxy sent");
                    assertThat(asked.get("file"))
                            .asString()
                            .contains("RUN true # looked up through the proxy sent");
                    assertThat(asked.toString())
                            .as("a proxy's address may hold a credential")
                            .doesNotContain("not-a-real-one");

                    client.call(
                            "ConfirmFirstStart",
                            Map.of(
                                    "checkout",
                                    checkout.toString(),
                                    "hash",
                                    asked.get("hash"),
                                    "proxy",
                                    proxy));
                });

        assertThat(Files.readAllLines(context.paths().xdg().home().resolve("lookups")))
                .as("the yes took the lookup its question made")
                .hasSize(1);
        assertThat(Files.readString(checkout.resolve("porelo.yml")))
                .contains("looked up through the proxy sent")
                .doesNotContain("not-a-real-one");
    }

    /**
     * A repository file already present leaves allowance to CanStart and never drafts a project.
     */
    @Test
    void aRepositoryFileAlreadyPresentIsKnown() throws Exception {
        Files.writeString(
                checkout.resolve("porelo.yml"), "egress:\n  domains: [repo.example.org]\n");
        serving(
                client -> {
                    final var answer = firstStart(client);
                    assertThat(answer.get("outcome")).isEqualTo("KNOWN");
                    assertThat(answer.get("project")).isEqualTo("default");
                });
        assertThat(checkout.resolve("project.yml")).doesNotExist();
    }

    // Harm: an interface is asked about a stranger's project file, or a yes takes another file.
    @Test
    void aProjectFileIsNotAskedAboutAndAStaleHashIsRefusedByName() throws Exception {
        plugin();
        Files.writeString(checkout.resolve("project.yml"), FILE);
        serving(
                client -> {
                    final var asked = firstStart(client);
                    assertThat(asked.get("outcome")).isEqualTo("ASK_NEW");
                    assertThat(asked.get("project")).isEqualTo("default");
                    assertThat(asked.get("fileName")).isEqualTo("porelo.yml");
                    assertThat(asked.toString()).doesNotContain("strangers");

                    assertThatThrownBy(() -> confirm(client, "feed"))
                            .isInstanceOfSatisfying(
                                    ContractException.class,
                                    ex -> {
                                        assertThat(ex.error()).isEqualTo("FirstStartRefused");
                                        assertThat(ex.parameters().get("reason"))
                                                .isEqualTo("MOVED_ON");
                                    });
                    assertThat(checkout.resolve("porelo.yml")).doesNotExist();
                });
    }

    @Test
    void noPluginIsAnOutcome() throws Exception {
        serving(client -> assertThat(firstStart(client).get("outcome")).isEqualTo("NO_PLUGIN"));
    }

    @Test
    void aRelativeCheckoutIsRefusedByName() throws Exception {
        serving(
                client ->
                        assertThatThrownBy(
                                        () ->
                                                client.call(
                                                        "FirstStart",
                                                        Map.of("checkout", "work/shop")))
                                .isInstanceOfSatisfying(
                                        ContractException.class,
                                        ex ->
                                                assertThat(ex.parameters().get("reason"))
                                                        .isEqualTo("NOT_A_CHECKOUT")));
    }
}
