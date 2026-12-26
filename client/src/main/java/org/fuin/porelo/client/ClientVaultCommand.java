package org.fuin.porelo.client;

import java.util.concurrent.Callable;
import org.fuin.porelo.app.cli.VaultCredentialCommand;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Spec;

/** Holds the helper this program names to git, under the words {@code porelo} gives it. */
@Command(
        name = "vault",
        hidden = true,
        mixinStandardHelpOptions = true,
        subcommands = VaultCredentialCommand.class,
        description = "Answers git's credential protocol. Run by git, not by hand.")
class ClientVaultCommand implements Callable<Integer> {

    @Spec private CommandSpec spec;

    @Override
    public Integer call() {
        spec.commandLine().usage(spec.commandLine().getErr());
        return 2;
    }
}
