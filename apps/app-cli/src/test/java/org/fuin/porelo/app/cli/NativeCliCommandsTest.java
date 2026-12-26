package org.fuin.porelo.app.cli;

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
class NativeCliCommandsTest {

    private static final List<Class<?>> COMMANDS =
            List.of(SettingsCommand.class, VaultCredentialCommand.class);

    private static final Path METADATA =
            Path.of(
                    "target/classes/META-INF/native-image/org.fuin.porelo/porelo-app-cli/reachability-metadata.json");

    @Test
    void theImageParsesEveryCommand() {
        for (final Class<?> command : COMMANDS) {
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
    @DisabledInNativeImage
    void everyFieldPicocliReadsIsRegistered() throws IOException {
        assertThat(PicocliCommands.unregisteredFields(METADATA, COMMANDS))
                .as("the fields an image would refuse to read or write")
                .isEmpty();
    }
}
