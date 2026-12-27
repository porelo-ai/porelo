package org.fuin.porelo.app.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.testing.PicocliCommands;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledInNativeImage;

/**
 * This module's commands as an image reads them: built with this module's metadata and that of the
 * jars it depends on, every command takes {@code --help} and renders its usage.
 */
class NativeGateCommandsTest {

    private static final List<Object> COMMANDS =
            List.of(
                    ApproveCommand.class,
                    CommitCommand.class,
                    CommitVerifyCommand.class,
                    ForgeCommand.class,
                    ForgeListCommand.class,
                    GateApproveCommand.class,
                    GateBackupCommand.class,
                    GateCheckCommand.class,
                    GateCheckoutCommand.class,
                    GateCommand.class,
                    GateCommentCommand.class,
                    GateCommentsCommand.class,
                    GateDecideCommand.class,
                    GateEditCommand.class,
                    GateHeldCommand.class,
                    GatePendingCommand.class,
                    GateProtectCommand.class,
                    GateRejectCommand.class,
                    GateResolveCommand.class,
                    GateRestoreCommand.class,
                    GateReviewCommand.class,
                    GateServeCommand.class,
                    ReviewCommand.class,
                    ReviewOpenCommand.class);

    private static final Path METADATA =
            Path.of(
                    "target/classes/META-INF/native-image/org.fuin.porelo/porelo-app-gate/reachability-metadata.json");

    @Test
    void theImageParsesEveryCommand() {
        for (final Object command : COMMANDS) {
            assertThat(PicocliCommands.help(command))
                    .as(PicocliCommands.name(command))
                    .contains("Usage:");
        }
    }

    @Test
    @DisabledInNativeImage
    void everyCommandIsParsedAndRegisteredHereAlone() throws IOException {
        final Path classes = Path.of("target/classes");
        final List<String> commands = COMMANDS.stream().map(PicocliCommands::name).toList();

        assertThat(PicocliCommands.declaredIn(classes))
                .containsExactlyInAnyOrderElementsOf(commands);
        assertThat(PicocliCommands.registeredIn(METADATA))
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
