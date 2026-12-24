package org.fuin.porelo.app.export;

import java.io.IOException;
import java.io.PrintWriter;
import java.net.URI;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.telemetry.Telemetry;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/** Ends the sending of task records to a collector. */
@Command(
        name = "remove",
        mixinStandardHelpOptions = true,
        exitCodeOnInvalidInput = 64,
        description = "Sends a collector nothing any more. What it got stays there.")
public class ExportRemoveCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Parameters(
            index = "0",
            paramLabel = "ADDRESS",
            description = "The collector's address, as 'status' shows it.")
    private String address;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(final PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {
        final PrintWriter err = spec.commandLine().getErr();
        final URI collector = Telemetry.address(address);
        try {
            if (collector != null && ExportSettings.of(context.paths()).remove(collector)) {
                spec.commandLine().getOut().println(collector + " gets nothing any more");
                spec.commandLine().getOut().flush();
                return 0;
            }
        } catch (final IOException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return ExportAddCommand.FILES;
        }
        err.println(
                "porelo: no task records go to that address; 'porelo telemetry export status' shows"
                        + " where they go");
        err.flush();
        return 69;
    }
}
