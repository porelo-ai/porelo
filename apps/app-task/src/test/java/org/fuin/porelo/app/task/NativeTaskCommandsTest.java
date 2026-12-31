package org.fuin.porelo.app.task;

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
class NativeTaskCommandsTest {

    private static final List<Object> COMMANDS =
            List.of(
                    BuildCommand.class,
                    BuildStatusCommand.class,
                    HostStartsCommands.Hold.class,
                    HostStartsCommands.Release.class,
                    LiftCommand.class,
                    LiftCommand.Emergency.class,
                    LiftCommand.Restart.class,
                    PanicCommand.class,
                    TaskAttachCommand.class,
                    TaskCertificateCommand.class,
                    TaskCertifyCommand.class,
                    TaskCheckCertificateCommand.class,
                    TaskClearanceCommand.class,
                    TaskCommand.class,
                    TaskFilesCommand.class,
                    TaskGiveCommand.class,
                    TaskLabelCommand.class,
                    TaskListCommand.class,
                    TaskLogsCommand.class,
                    TaskPortCommand.class,
                    TaskViewCommand.class,
                    TaskPortRelayCommand.class,
                    TaskPrepareCommand.class,
                    TaskReadFolderCommand.class,
                    TaskRecordsCommand.class,
                    TaskRefreshCommand.class,
                    TaskRemoveCommand.class,
                    TaskReportsCommand.class,
                    TaskResumeCommand.class,
                    TaskRunCommand.class,
                    TaskServeContainersCommand.class,
                    TaskShownCommand.class,
                    TaskStatusCommand.class,
                    TaskStopCommand.class,
                    TaskTakeBackCommand.class,
                    TaskTakeOutCommand.class,
                    TaskWatchBuildsCommand.class);

    private static final Path METADATA =
            Path.of(
                    "target/classes/META-INF/native-image/org.fuin.porelo/porelo-app-task/reachability-metadata.json");

    @Test
    void theImageParsesEveryCommand() {
        for (final Object command : COMMANDS) {
            assertThat(PicocliCommands.help(command))
                    .as(PicocliCommands.name(command))
                    .contains("Usage:");
        }
    }

    @Test
    void theImageCreatesTheRevisionGroup() {
        // picocli creates an argument group's object when one of its options matches.
        assertThat(PicocliCommands.parse(BuildStatusCommand.class, "--branch", "main"))
                .containsExactly("--branch", "main");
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
