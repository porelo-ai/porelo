package org.fuin.porelo.client;

import java.util.concurrent.Callable;
import org.fuin.porelo.app.identity.CredentialsTrustHostCommand;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Spec;

/** The one credentials call this program answers. */
@Command(
        name = "credentials",
        mixinStandardHelpOptions = true,
        subcommands = {CredentialsTrustHostCommand.class},
        description = "Records the hosts this account trusts.")
class ClientCredentialsCommand implements Callable<Integer> {

    @Spec private CommandSpec spec;

    @Override
    public Integer call() {
        spec.commandLine().usage(spec.commandLine().getErr());
        return 2;
    }
}
