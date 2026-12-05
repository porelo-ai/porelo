package org.fuin.porelo.app.vault;

import picocli.CommandLine.Command;

/** The {@code porelo vault} command group. */
@Command(
        name = "vault",
        mixinStandardHelpOptions = true,
        description = "Manages stored credentials.",
        subcommands = {
            VaultInitCommand.class,
            VaultPutCommand.class,
            VaultImportCommand.class,
            VaultListCommand.class,
            VaultRemoveCommand.class,
            VaultServeCommand.class,
            VaultRelayCommand.class,
            VaultRepositoriesCommand.class,
            VaultAgentCommand.class,
            VaultCredentialCommand.class,
            VaultUnlockCommand.class,
            VaultRekeyCommand.class,
            VaultLockCommand.class,
            VaultStatusCommand.class,
            VaultPassphraseCommand.class,
            VaultLoginCommand.class,
            VaultRenewCommand.class,
            VaultAuthorizeCommand.class,
            VaultDevicesCommand.class,
            VaultRevokeCommand.class
        })
public class VaultCommand {}
