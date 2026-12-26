package org.fuin.porelo.client;

import java.io.PrintStream;
import java.util.Objects;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.CredentialStoring;
import org.fuin.porelo.app.cli.CliErrors;
import org.fuin.porelo.app.cli.SettingsCommand;
import org.fuin.porelo.app.identity.IdentityCommand;
import org.fuin.porelo.app.organization.OrgCommand;
import org.fuin.porelo.app.organization.ProjectInitCommand;
import org.fuin.porelo.core.hardening.OwnerOnlyFiles;
import org.fuin.porelo.core.process.SocketPollers;
import org.fuin.porelo.core.process.StepJournal;
import org.fuin.porelo.core.process.StepLog;
import org.fuin.porelo.organization.access.OrganizationKeeping;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Spec;

/** Entry point of the {@code porelo-client} binary. */
@Command(
        name = "porelo-client",
        mixinStandardHelpOptions = true,
        versionProvider = ClientVersion.class,
        description = "Answers for the organization and the person, without a container runtime.",
        subcommands = {
            OrgCommand.class,
            IdentityCommand.class,
            ClientProjectCommand.class,
            ClientCredentialsCommand.class,
            ClientSetupCommand.class,
            ClientTaskCommand.class,
            SettingsCommand.class,
            ClientVaultCommand.class
        })
public class PoreloClient implements Callable<Integer> {

    @Spec private CommandSpec spec;

    @Override
    public Integer call() {
        // As porelo: a script that forgets the subcommand fails instead of looking successful.
        spec.commandLine().usage(spec.commandLine().getErr());
        return 2;
    }

    /**
     * Returns the command line, wired the way the binary wires it.
     *
     * @param context The account the commands answer for.
     * @return The command line.
     */
    static CommandLine commandLine(final AccountContext context) {
        final CommandLine line = new CommandLine(new PoreloClient(), new ClientFactory(context));
        final ProjectInitCommand init =
                new ProjectInitCommand(
                        (record, secret) ->
                                new CredentialStoring(context).store(record, secret, false));
        init.setContext(context);
        Objects.requireNonNull(line.getSubcommands().get("project"), "the project calls are there")
                .addSubcommand(new CommandLine(init, new ClientFactory(context)));
        return line.setExpandAtFiles(false)
                .setParameterExceptionHandler(CliErrors.handler())
                .setExecutionExceptionHandler(CliErrors.failures(context.paths()));
    }

    /**
     * Runs the command line.
     *
     * @param args Command line arguments.
     */
    public static void main(final String[] args) {
        System.exit(run(args, System.err));
    }

    private static int run(final String[] args, final PrintStream err) {
        // Before any thread waits on a socket: the runtime reads it once.
        SocketPollers.onOrdinaryThreads();
        // Before anything is written or started: porelo and this program share one state.
        try {
            OwnerOnlyFiles.fromNowOn();
        } catch (final RuntimeException ex) {
            err.println("porelo-client: " + ex.getMessage());
            return 70;
        }
        // The organization's adapter this binary was composed with: exactly one, or nothing runs.
        try {
            OrganizationKeeping.found();
        } catch (final IllegalStateException ex) {
            err.println("porelo-client: " + ex.getMessage());
            return 70;
        }
        StepLog.install(StepLog.of("porelo-client", new StepJournal()));
        return commandLine(ClientContext.current()).execute(args);
    }
}
