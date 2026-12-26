package org.fuin.porelo.app.identity;

import picocli.CommandLine.Command;

/**
 * The {@code porelo identity} command group: the person's own key and card, made, shown, changed
 * and replaced.
 */
@Command(
        name = "identity",
        mixinStandardHelpOptions = true,
        description = "Makes, shows, changes and replaces your own key and card.",
        subcommands = {
            IdentityShowCommand.class,
            IdentityKeysCommand.class,
            IdentityProposeCommand.class,
            IdentityCreateCommand.class,
            IdentityRotateCommand.class,
            IdentityRenewCommand.class,
            IdentityRevokeCommand.class,
            IdentityBackupKeyCommand.class
        })
public class IdentityCommand {}
