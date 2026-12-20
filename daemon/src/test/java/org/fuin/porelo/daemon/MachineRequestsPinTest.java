package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.PersonsClientPort;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What the machine's methods answer for each shape of call a client can send, over the socket: a
 * change to how a method reads its parameters keeps every one of these answers.
 *
 * <p>The harm guarded: a Tighten that a client meant as a dry run changing modes, or one meant as a
 * run changing none, and a method that refuses a well-formed call it answered before.
 */
class MachineRequestsPinTest {

    @TempDir Path dir;

    private PoreloContext context() {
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
        return new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        args -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    private interface Calls {
        void with(VarlinkClient client) throws Exception;
    }

    private void serving(final Calls calls) throws Exception {
        try (VarlinkServer server = PoreloDaemon.serving(context(), dir.resolve("porelod.sock"))) {
            Thread.ofVirtual().start(server);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                calls.with(client);
            }
        }
    }

    private static Map<String, Object> call(
            final VarlinkClient client, final String method, final Map<String, Object> parameters) {
        return client.call(PoreloDaemon.INTERFACE + "." + method, parameters);
    }

    /** A file under the data root whose mode others can read, which Tighten takes away. */
    private Path loose() throws Exception {
        final Path registry = dir.resolve("data/porelo/projects/one");
        Files.createDirectories(registry.getParent());
        Files.writeString(registry, "x");
        Files.setPosixFilePermissions(registry, PosixFilePermissions.fromString("rw-rw-r--"));
        return registry;
    }

    private static Map<String, Object> change(final Path file) {
        return Map.of("path", file.toString(), "from", "rw-rw-r--", "to", "rw-------");
    }

    @Test
    void tightenWithDryRunGivenAsTextOrLeftOutIsRefusedNamingItAndChangesNothing()
            throws Exception {
        final Path file = loose();
        serving(
                client -> {
                    for (final Map<String, Object> call :
                            List.<Map<String, Object>>of(Map.of("dryRun", "true"), Map.of())) {
                        assertThatThrownBy(() -> call(client, "Tighten", call))
                                .as("Tighten %s", call)
                                .isInstanceOfSatisfying(
                                        VarlinkException.class,
                                        ex -> {
                                            assertThat(ex.getErrorName())
                                                    .isEqualTo(
                                                            "org.varlink.service.InvalidParameter");
                                            assertThat(ex.getParameters())
                                                    .isEqualTo(Map.of("parameter", "dryRun"));
                                        });
                    }
                    assertThat(Files.getPosixFilePermissions(file))
                            .as("neither a preview nor a run: the mode is as it was")
                            .contains(PosixFilePermission.OTHERS_READ);
                });
    }

    @Test
    void tightenWithDryRunFalseIsARealRun() throws Exception {
        final Path file = loose();
        serving(
                client -> {
                    final Map<String, Object> reply =
                            call(client, "Tighten", Map.of("dryRun", false));

                    assertThat(reply.get("changes"))
                            .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
                            .contains(change(file));
                    assertThat(reply).containsEntry("left", List.of());
                    assertThat(Files.getPosixFilePermissions(file))
                            .as("a run changes the mode")
                            .containsExactlyInAnyOrder(
                                    PosixFilePermission.OWNER_READ,
                                    PosixFilePermission.OWNER_WRITE);
                });
    }

    @Test
    void tightenWithAnUnknownFieldBesideDryRunTrueChangesNothing() throws Exception {
        final Path file = loose();
        serving(
                client -> {
                    final Map<String, Object> reply =
                            call(client, "Tighten", Map.of("dryRun", true, "unknown", "x"));

                    assertThat(reply.get("changes"))
                            .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
                            .contains(change(file));
                    assertThat(Files.getPosixFilePermissions(file))
                            .as("still a dry run")
                            .contains(PosixFilePermission.OTHERS_READ);
                });
    }

    @Test
    void theMethodsWithoutParametersAnswerAnUnknownFieldAsWithoutIt() throws Exception {
        serving(
                client -> {
                    for (final String method :
                            List.of("Node", "Limits", "AccountSettings", "McpMethods")) {
                        assertThat(call(client, method, Map.of("unknown", "x")))
                                .as("%s with a field it does not take", method)
                                .isEqualTo(call(client, method, Map.of()));
                    }
                    final Map<String, Object> process = call(client, "Process", Map.of());
                    assertThat(call(client, "Process", Map.of("unknown", 7)))
                            .as("Process with a field it does not take")
                            .isEqualTo(process);
                    assertThat(((Number) process.get("pid")).longValue())
                            .isEqualTo(ProcessHandle.current().pid());
                });
    }

    @Test
    void doctorAnswersAnUnknownFieldAsWithoutIt() throws Exception {
        serving(
                client -> {
                    final Map<String, Object> plain = call(client, "Doctor", Map.of());
                    final Map<String, Object> extra =
                            call(client, "Doctor", Map.of("unknown", true));

                    // The probes' details may hold measured values; their names and the verdict
                    // are what a call decides.
                    assertThat(extra).containsOnlyKeys("probes", "ready");
                    assertThat(extra.get("ready")).isEqualTo(plain.get("ready"));
                    assertThat(names(extra)).isNotEmpty().isEqualTo(names(plain));
                });
    }

    private static List<Object> names(final Map<String, Object> doctor) {
        return ((List<?>) doctor.get("probes"))
                .stream().<Object>map(probe -> ((Map<?, ?>) probe).get("name")).toList();
    }

    @Test
    void installationWithoutHostYamlIsMinimalNamingEveryFeatureInOrder() throws Exception {
        serving(
                client -> {
                    final Map<String, Object> reply = call(client, "Installation", Map.of());
                    assertThat(reply).containsOnlyKeys("kind", "features");
                    assertThat(reply).containsEntry("kind", "minimal");
                    assertThat(
                                    ((List<?>) reply.get("features"))
                                            .stream()
                                                    .<Object>map(
                                                            feature ->
                                                                    ((Map<?, ?>) feature)
                                                                            .get("name"))
                                                    .toList())
                            .containsExactly("matrix", "forge", "kvm", "vm-pool", "filter");
                });
    }

    @Test
    void installationWhoseHostYamlIsNotRootsIsRefusedNeverMinimal() throws Exception {
        // The test's directory is the account's own, so the file is not root's alone.
        final Path file = context().paths().hostDirectory().resolve("host.yml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "installation: local\n");
        serving(
                client ->
                        assertThatThrownBy(() -> call(client, "Installation", Map.of()))
                                .isInstanceOfSatisfying(
                                        VarlinkException.class,
                                        ex -> {
                                            assertThat(ex.getErrorName())
                                                    .isEqualTo(
                                                            PoreloDaemon.INTERFACE
                                                                    + ".InstallationUnread");
                                            assertThat(ex.getParameters().get("reason"))
                                                    .asString()
                                                    .contains(file.toString());
                                        }));
    }

    private Path matrixRecord(final String person) throws Exception {
        final Path file = context().paths().hostDirectory().resolve("local.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{\"person\":\"" + person + "\",\"matrix_port\":8448}\n");
        return file;
    }

    /** Node over the socket, its record's directories and file given as root's. */
    private void servingNodeWithRootsRecord(final String login, final Calls calls)
            throws Exception {
        final PoreloContext context = context();
        final Path file = context.paths().hostDirectory().resolve("local.json");
        try (VarlinkServer server =
                new VarlinkServer(dir.resolve("node.sock"), PoreloDaemon.INTERFACE)) {
            MachineMethods.registerNode(
                    server,
                    context,
                    () ->
                            PersonsClientPort.read(
                                    file,
                                    path ->
                                            Map.of(
                                                    "uid",
                                                    0,
                                                    "mode",
                                                    Files.readAttributes(
                                                                            path,
                                                                            BasicFileAttributes
                                                                                    .class)
                                                                    .isDirectory()
                                                            ? 0040755
                                                            : 0100644),
                                    login));
            Thread.ofVirtual().start(server);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                calls.with(client);
            }
        }
    }

    // The harm guarded: the window opens the person's Matrix client at a port nobody set, or at
    // one that is gone.
    @Test
    void nodeAnswersTheMatrixPortOfTheAccountsPersonAsItStandsAtEachCall() throws Exception {
        servingNodeWithRootsRecord(
                "alex",
                client -> {
                    final Map<String, Object> without = call(client, "Node", Map.of());
                    assertThat(without).as("no record yet").containsOnlyKeys("id");

                    final Path file = matrixRecord("alex");
                    final Map<String, Object> with = call(client, "Node", Map.of());
                    assertThat(with)
                            .as("a record written while the daemon runs")
                            .containsOnlyKeys("id", "matrixPort")
                            .containsEntry("id", without.get("id"));
                    assertThat(((Number) with.get("matrixPort")).intValue()).isEqualTo(8448);

                    Files.delete(file);
                    assertThat(call(client, "Node", Map.of()))
                            .as("a record removed while the daemon runs")
                            .isEqualTo(without);
                });
    }

    @Test
    void nodeAnswersOnlyItsIdWhereTheMatrixPortIsAnotherPersons() throws Exception {
        matrixRecord("sam");
        servingNodeWithRootsRecord(
                "alex",
                client ->
                        assertThat(call(client, "Node", Map.of()))
                                .as("another person's port is not told")
                                .containsOnlyKeys("id"));
    }

    @Test
    void nodeAnswersItsIdAndWhyAMatrixPortThatIsNotRootsIsRefused() throws Exception {
        // The test's directory is the account's own, so the file is not root's alone.
        final Path file = matrixRecord(System.getProperty("user.name"));
        serving(
                client -> {
                    final Map<String, Object> reply = call(client, "Node", Map.of());
                    assertThat(reply).containsOnlyKeys("id", "matrixPortRefused");
                    assertThat(reply.get("id")).asString().isNotBlank();
                    assertThat(reply.get("matrixPortRefused"))
                            .asString()
                            .startsWith(
                                    file + " is not a plain file root alone can change: Refusing ");
                });
    }
}
