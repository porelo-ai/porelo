package org.fuin.porelo.client;

import java.io.PrintStream;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.account.AccountPaths;
import org.fuin.porelo.app.cli.CliErrors;
import org.fuin.porelo.core.hardening.OwnerOnlyFiles;
import org.fuin.porelo.core.process.SocketPollers;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Spec;

/** Entry point of the {@code porelo-client} binary. */
@Command(
        name = "porelo-client",
        mixinStandardHelpOptions = true,
        versionProvider = ClientVersion.class,
        description = "Answers for the organization and the person, without a container runtime.")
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
     * @param paths Where the account's files lie.
     * @return The command line.
     */
    static CommandLine commandLine(final AccountPaths paths) {
        return new CommandLine(new PoreloClient())
                .setExpandAtFiles(false)
                .setParameterExceptionHandler(CliErrors.handler())
                .setExecutionExceptionHandler(CliErrors.failures(paths));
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
        return commandLine(ClientPaths.current()).execute(args);
    }
}
