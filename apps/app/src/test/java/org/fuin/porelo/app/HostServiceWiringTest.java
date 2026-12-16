package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.taskstate.StartSpec;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.app.taskstate.TaskWiring;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.runtime.ImageLayers;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Checks the policy files actually handed to the hooks, without a container runtime. */
class HostServiceWiringTest {

    @TempDir Path dir;

    private final StringWriter said = new StringWriter();

    private Path start(String declaration, String address) throws IOException {
        final Project project =
                ProjectReader.read(
                        new StringReader(
                                """
                project:
                  name: local
                  security_class: guarded
                image:
                  from: ubuntu:24.04
                """
                                        + declaration),
                        "local.yml");
        final PoreloPaths paths =
                new PoreloPaths(
                        XdgPaths.of(
                                name ->
                                        switch (name) {
                                            case "XDG_CONFIG_HOME" ->
                                                    dir.resolve("config").toString();
                                            case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                            case "XDG_STATE_HOME" ->
                                                    dir.resolve("state").toString();
                                            case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                            default -> null;
                                        },
                                dir),
                        dir.resolve("bin"));
        final FakeCommandRunner created =
                new FakeCommandRunner().answering(" create ", "0123456789abcdef");
        new TaskRunner(created, paths, new org.fuin.porelo.runtime.Podman(created))
                .start(
                        StartSpec.builder()
                                .project(project)
                                .repository(project.repository("backend"))
                                .container("porelo-local-service")
                                .layers(ImageLayers.none())
                                .environment(Map.of())
                                .allowedDomains(List.of("external.example"))
                                .wiring(new TaskWiring(address, 9418, null))
                                .out(new PrintWriter(said, true))
                                .build());
        return paths.tasks().containerState("porelo-local-service");
    }

    @Test
    void carriesTheProjectsHostServicesToBothPolicies() throws IOException {
        final Path state =
                start(
                        """
                egress:
                  host_services: [forge.example, registry.example]
                repositories:
                  backend:
                """,
                        "192.0.2.5");
        assertThat(Files.readString(state.resolve("dns.conf")))
                .as("DNS uses the gate's probed fallback address for every effective service")
                .contains(
                        "host-record=forge.example,192.0.2.5",
                        "host-record=registry.example,192.0.2.5");
        assertThat(Files.readString(state.resolve("ruleset.nft")))
                .as("the hook gets the matching rule beside its gate")
                .contains("ip daddr 192.0.2.5 tcp dport 443 accept");
        assertThat(said.toString())
                .as("the resolver line names what it answers on this host")
                .contains(
                        "(1 domains, host services forge.example and registry.example on port 443)");
    }

    @Test
    void recordsWhereTheTaskReachesTheHostForTheClearanceWatcher() throws IOException {
        final Path state =
                start(
                        """
                repositories:
                  backend:
                """,
                        "192.0.2.5");
        assertThat(state.resolve(TaskRunner.HOST_ADDRESS_FILE))
                .as("the watcher never asks about the address the gate was probed at")
                .hasContent("192.0.2.5");
    }

    @Test
    void aProjectWithoutHostServicesGetsNeitherDnsRecordsNorTheRule() throws IOException {
        final Path state =
                start(
                        """
                repositories:
                  backend:
                """,
                        "169.254.1.2");
        assertThat(Files.readString(state.resolve("dns.conf")))
                .as("no declaration means no local DNS answer")
                .doesNotContain("host-record=");
        assertThat(Files.readString(state.resolve("ruleset.nft")))
                .as("no declaration means the gate is still the only open host port")
                .doesNotContain("ip daddr 169.254.1.2 tcp dport 443 accept")
                .contains("ip daddr 169.254.1.2 tcp dport 9418 accept");
    }
}
