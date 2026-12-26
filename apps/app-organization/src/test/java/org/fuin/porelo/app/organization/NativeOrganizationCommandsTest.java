package org.fuin.porelo.app.organization;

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
class NativeOrganizationCommandsTest {

    private static final List<Object> COMMANDS =
            List.of(
                    EcosystemsCommand.class,
                    HostGiveUpCommand.class,
                    OrgAddReadKeyCommand.class,
                    OrgAdminCommand.class,
                    OrgAdminCommand.Add.class,
                    OrgAdminCommand.Remove.class,
                    OrgCardCommand.class,
                    OrgCommand.class,
                    OrgCreateCommand.class,
                    OrgFetchCommand.class,
                    OrgHostCardCommand.class,
                    OrgHostCommand.class,
                    OrgHostCommand.Add.class,
                    OrgHostCommand.Admin.class,
                    OrgHostCommand.Admin.Add.class,
                    OrgHostCommand.Admin.Remove.class,
                    OrgHostCommand.Carry.class,
                    OrgHostCommand.Change.class,
                    OrgHostCommand.Remove.class,
                    OrgHostCommand.Uncarry.class,
                    OrgHostRefreshCommand.class,
                    OrgJoinCommand.class,
                    OrgLeaveCommand.class,
                    OrgOwnerCommand.class,
                    OrgOwnerCommand.Add.class,
                    OrgOwnerCommand.Remove.class,
                    OrgPersonCommand.class,
                    OrgPersonCommand.Accept.class,
                    OrgPersonCommand.Decline.class,
                    OrgPersonCommand.Proposals.class,
                    OrgPersonCommand.Replace.class,
                    OrgPersonCommand.Revoke.class,
                    OrgProjectCommand.class,
                    OrgProjectCommand.Add.class,
                    OrgProjectCommand.Admin.class,
                    OrgProjectCommand.Remove.class,
                    OrgRefreshCommand.class,
                    OrgRemoveReadKeyCommand.class,
                    OrgSignersCommand.class,
                    ProjectAddressCommand.class,
                    ProjectCreateRepositoryCommand.class,
                    new ProjectInitCommand((record, secret) -> {}),
                    ProjectListCommand.class,
                    ProjectMemberCommand.class,
                    ProjectMemberCommand.Add.class,
                    ProjectMemberCommand.Lock.class,
                    ProjectMemberCommand.Remove.class,
                    ProjectMemberCommand.Role.class,
                    ProjectMemberCommand.Unlock.class,
                    ProjectOpenCommand.class,
                    ProjectRepositoryCommand.class,
                    ProjectRepositoryCommand.Add.class,
                    ProjectRepositoryCommand.Change.class,
                    ProjectRepositoryCommand.Remove.class,
                    ProjectReviewCommand.class,
                    ProjectShowCommand.class,
                    ProjectSignCommand.class,
                    ProjectSignRepositoryFileCommand.class,
                    ProjectVerifyCommand.class);

    private static final Path METADATA =
            Path.of(
                    "target/classes/META-INF/native-image/org.fuin.porelo/porelo-app-organization/reachability-metadata.json");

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
