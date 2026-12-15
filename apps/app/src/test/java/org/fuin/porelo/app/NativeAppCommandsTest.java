package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.testing.PicocliCommands;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledInNativeImage;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * The binary's own commands as an image reads them: built with this module's metadata and that of
 * the jars it depends on, every command takes {@code --help} and renders its usage, the root's
 * among them, which builds every other module's commands beneath it.
 */
class NativeAppCommandsTest {

    private static final List<Object> COMMANDS =
            List.of(
                    CompleteCommand.class,
                    CompletionCommand.class,
                    DaemonCommand.class,
                    DaemonConnectCommand.class,
                    DoctorCommand.class,
                    EventsCommand.class,
                    FeatureCommand.class,
                    FeatureGiveBackCommand.class,
                    FeatureHoldCommand.class,
                    FeatureHoldersCommand.class,
                    FeatureKeepCommand.class,
                    FeatureTakeCommand.class,
                    HostWhoamiCommand.class,
                    InstallationCommand.class,
                    KeepCommand.class,
                    LimitsCommand.class,
                    PoreloCli.class,
                    ServiceCommand.class,
                    ServiceConnectCommand.class,
                    SetupCommand.class,
                    TightenCommand.class);

    private static final Path METADATA =
            Path.of(
                    "target/classes/META-INF/native-image/org.fuin.porelo/porelo-app/reachability-metadata.json");

    @Test
    void theImageParsesEveryCommand() {
        for (final Object command : COMMANDS) {
            assertThat(PicocliCommands.help(command))
                    .as(PicocliCommands.name(command))
                    .contains("Usage:");
        }
    }

    @Test
    void theImageRendersEveryCommandTheBinaryWires(@TempDir Path dir) {
        // The binary adds commands of other modules beneath the root and installs its handlers;
        // every command in that tree renders its usage here, as --help does in the binary. The
        // context's directories are the test's own, and no command runs.
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final CommandLine root =
                PoreloCli.commandLine(
                        new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0));
        final Deque<CommandLine> open = new ArrayDeque<>(List.of(root));
        int rendered = 0;
        while (!open.isEmpty()) {
            final CommandLine line = open.pop();
            assertThat(line.getUsageMessage())
                    .as(line.getCommandSpec().qualifiedName())
                    .contains("Usage:");
            rendered++;
            open.addAll(line.getSubcommands().values());
        }
        assertThat(rendered).as("commands in the binary's tree").isGreaterThan(200);
        assertThat(
                        root.parseArgs("host", "whoami", "--help")
                                .subcommand()
                                .subcommand()
                                .commandSpec()
                                .name())
                .isEqualTo("whoami");
    }

    @Test
    void theImageCarriesTheCompletionScripts() throws IOException {
        for (final String script : List.of("/completion/porelo", "/completion/_porelo")) {
            try (InputStream in = CompletionCommand.class.getResourceAsStream(script)) {
                assertThat(in).as("%s in the image", script).isNotNull();
            }
        }
    }

    @Test
    @DisabledInNativeImage
    void everyCommandIsParsedAndRegisteredHereAlone() throws IOException {
        final Path classes = Path.of("target/classes");
        final List<String> commands = COMMANDS.stream().map(PicocliCommands::name).toList();

        assertThat(PicocliCommands.declaredIn(classes))
                .as("the module's @Command classes")
                .containsExactlyInAnyOrderElementsOf(commands);
        assertThat(PicocliCommands.registeredIn(METADATA))
                .as("the types %s registers", METADATA)
                .containsAll(commands)
                .filteredOn(type -> type.startsWith("org.fuin."))
                .isSubsetOf(PicocliCommands.classNames(classes));
    }

    @Test
    @org.junit.jupiter.api.condition.DisabledInNativeImage
    void everyFieldPicocliReadsIsRegistered() throws java.io.IOException {
        assertThat(
                        PicocliCommands.unregisteredFields(
                                METADATA,
                                COMMANDS.stream()
                                        .<Class<?>>map(
                                                command ->
                                                        command instanceof Class<?> type
                                                                ? type
                                                                : command.getClass())
                                        .toList()))
                .as("the fields an image would refuse to read or write")
                .isEmpty();
    }
}
