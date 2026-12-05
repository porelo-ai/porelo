package org.fuin.porelo.app;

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
class NativeVaultCommandsTest {

    private static final List<Object> COMMANDS =
            List.of(
                    CardCommand.class,
                    CardMakeHostCommand.class,
                    CardVerifyCommand.class,
                    CardVerifyHostCommand.class,
                    CredentialsCheckCommand.class,
                    CredentialsCommand.class,
                    CredentialsDeclareCommand.class,
                    CredentialsForgetCommand.class,
                    CredentialsKeysCommand.class,
                    CredentialsListCommand.class,
                    CredentialsSignInCommand.class,
                    CredentialsTrustHostCommand.class,
                    CredentialsTryPushCommand.class,
                    HostCommand.class,
                    HostFollowCommand.class,
                    HostForgeTokenCommand.class,
                    HostGatherPullCommand.class,
                    HostGatherPushCommand.class,
                    HostStopSecretsCommand.class,
                    HostUnlockCommand.class,
                    IdentityBackupKeyCommand.class,
                    IdentityCommand.class,
                    IdentityCreateCommand.class,
                    IdentityKeysCommand.class,
                    IdentityProposeCommand.class,
                    IdentityRenewCommand.class,
                    IdentityRevokeCommand.class,
                    IdentityRotateCommand.class,
                    IdentityShowCommand.class,
                    VaultAgentCommand.class,
                    VaultAuthorizeCommand.class,
                    VaultCommand.class,
                    VaultCredentialCommand.class,
                    VaultDevicesCommand.class,
                    VaultImportCommand.class,
                    VaultInitCommand.class,
                    VaultListCommand.class,
                    VaultLockCommand.class,
                    VaultLoginCommand.class,
                    VaultPassphraseCommand.class,
                    VaultPutCommand.class,
                    VaultRekeyCommand.class,
                    VaultRelayCommand.class,
                    VaultRemoveCommand.class,
                    VaultRenewCommand.class,
                    VaultRepositoriesCommand.class,
                    VaultRevokeCommand.class,
                    VaultServeCommand.class,
                    VaultStatusCommand.class,
                    VaultUnlockCommand.class);

    private static final Path METADATA =
            Path.of(
                    "target/classes/META-INF/native-image/org.fuin.porelo/porelo-app-vault/reachability-metadata.json");

    @Test
    void theImageParsesEveryCommand() {
        for (final Object command : COMMANDS) {
            assertThat(PicocliCommands.help(command))
                    .as(PicocliCommands.name(command))
                    .contains("Usage:");
        }
    }

    @Test
    void theImageCreatesTheScopeGroup() {
        // picocli creates an argument group's object when one of its options matches.
        assertThat(PicocliCommands.parse(IdentityBackupKeyCommand.class, "--host", "example.org"))
                .containsExactly("--host", "example.org");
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
