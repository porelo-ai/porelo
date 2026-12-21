package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for the key stock's methods as the person's own program calls them: what each refuses, and
 * that no task's endpoint or MCP client is offered one.
 */
class TaskCertificatesMethodsTest {

    private static final List<String> METHODS =
            List.of("KeyStock", "CertifyStock", "EndStock", "StockLeft");

    @TempDir Path dir;

    private VarlinkServer server;

    private VarlinkClient client;

    @BeforeEach
    void serve() throws Exception {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                "XDG_RUNTIME_DIR".equals(name)
                                        ? dir.resolve("run").toString()
                                        : null,
                        dir.resolve("home"));
        final PoreloContext context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        final Path file = dir.resolve("project.yml");
        Files.writeString(
                file,
                """
                project: { name: demo, security_class: guarded }
                image: { from: 'ubuntu:24.04' }
                repositories:
                  app: { upstream: 'https://forge.example.org/team/app.git' }
                """);
        Files.createDirectories(context.paths().projects().projectRegistry());
        Files.writeString(
                context.paths().projects().projectRegistry().resolve("demo"), file + "\n");
        server = PoreloDaemon.serving(context, dir.resolve("porelod.sock"));
        Thread.ofVirtual().start(server);
        client = new VarlinkClient(server.socketPath());
    }

    @AfterEach
    void close() throws Exception {
        client.close();
        server.close();
    }

    @Test
    void anEmptyPurposeOneOf201CharactersAndOneWithAControlCharacterAreRefusedByEveryMethod() {
        for (final String purpose : List.of("", "a".repeat(201), "one\ntwo", "one\u0000two")) {
            for (final String method : METHODS) {
                assertThat(refused(method, parameters("demo", purpose)))
                        .as("%s with a purpose of %d characters", method, purpose.length())
                        .isEqualTo("org.varlink.service.InvalidParameter")
                        .isNotNull();
            }
        }
    }

    @Test
    void aStockThatHoldsNothingAnswersWhatIsLeftAndTheOtherMethodsRefuseWhatTheyMust()
            throws Exception {
        final Map<String, Object> left = client.call(contract("StockLeft"), plain("demo", "p"));
        assertThat(left).containsEntry("left", List.of());
        assertThat(client.call(contract("EndStock"), plain("demo", "p"))).isEmpty();

        final Map<String, Object> keys = parameters("demo", "p");
        assertThat(refused("KeyStock", keys))
                .as("no vault is there to hold a private half")
                .isEqualTo(PoreloDaemon.INTERFACE + ".VaultLocked");
        assertThat(refused("CertifyStock", certificates("demo", "p", "x")))
                .isEqualTo(PoreloDaemon.INTERFACE + ".VaultLocked");
        assertThat(refused("KeyStock", parameters("nope", "p")))
                .isEqualTo(PoreloDaemon.INTERFACE + ".NoSuchProject");
        final Map<String, Object> past = parameters("demo", "p");
        past.put("until", "not a time");
        assertThat(refused("KeyStock", past)).isEqualTo("org.varlink.service.InvalidParameter");
        past.put("until", Instant.now().plusSeconds(60).toString());
        past.put("count", 1.5);
        assertThat(refused("KeyStock", past)).isEqualTo("org.varlink.service.InvalidParameter");
        assertThat(refused("CertifyStock", certificates("demo", "p", 7)))
                .as("a certificate is a line of text")
                .isEqualTo("org.varlink.service.InvalidParameter");
    }

    @Test
    void aTasksEndpointAndTheMcpListOfferNoneOfTheFourMethods() {
        assertThat(McpMethods.NEVER).containsAll(METHODS);
        assertThat(McpMethods.answer().get("never").toString()).contains(METHODS);
        for (final String method : METHODS) {
            assertThat(McpMarkers.offered(method)).as(method).isFalse();
        }
        assertThat(TaskRightsPolicy.refusals(METHODS))
                .as("a task's section naming one is refused")
                .hasSize(METHODS.size())
                .allSatisfy(refusal -> assertThat(refusal).contains("is never offered to MCP"));
    }

    private static String contract(final String method) {
        return PoreloDaemon.INTERFACE + "." + method;
    }

    private static Map<String, Object> plain(final String project, final String purpose) {
        return new java.util.HashMap<>(Map.of("project", project, "purpose", purpose));
    }

    private static Map<String, Object> parameters(final String project, final String purpose) {
        final Map<String, Object> parameters = plain(project, purpose);
        parameters.put("count", 1);
        parameters.put("until", Instant.now().plusSeconds(3600).toString());
        return parameters;
    }

    private static Map<String, Object> certificates(
            final String project, final String purpose, final Object certificate) {
        final Map<String, Object> parameters = plain(project, purpose);
        parameters.put("certificates", List.of(certificate));
        return parameters;
    }

    private String refused(final String method, final Map<String, Object> parameters) {
        final Map<String, Object> given = new java.util.HashMap<>(parameters);
        if (method.equals("CertifyStock") && !given.containsKey("certificates")) {
            given.put("certificates", List.of());
        }
        final Throwable thrown =
                org.assertj.core.api.Assertions.catchThrowable(
                        () -> client.call(contract(method), given));
        assertThat(thrown).isInstanceOf(VarlinkException.class);
        return ((VarlinkException) thrown).getErrorName();
    }
}
