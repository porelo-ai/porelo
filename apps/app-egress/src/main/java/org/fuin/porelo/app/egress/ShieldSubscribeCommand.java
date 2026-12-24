package org.fuin.porelo.app.egress;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.daemon.clearance.ClearanceClient;
import org.fuin.porelo.contracts.daemon.clearance.SubscribeRequest;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.contracts.http.Limits;
import org.fuin.porelo.core.process.SocketClients;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Watches the blocked connections a running watcher is seeing.
 *
 * <p>This is what the clearance socket is for. A pipe has exactly one reader; a subscription can
 * have several, so a terminal can follow along while the desktop prompt does the asking.
 */
@Command(
        name = "subscribe",
        mixinStandardHelpOptions = true,
        description = "Follows the blocked connections a running watcher reports.")
public class ShieldSubscribeCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    /** The machine, whose account's factors the connection to the watcher follows. */
    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(final PoreloContext context) {
        this.context = context;
    }

    @Option(
            names = "--socket",
            paramLabel = "<path>",
            required = true,
            description = "Clearance socket of a running 'porelo shield watch'.")
    private Path socket;

    @Option(
            names = "--count",
            paramLabel = "<n>",
            description = "Stop after this many events. Zero means follow until killed.")
    private int count;

    @Spec private CommandSpec spec;

    @Override
    public Integer call() throws IOException {

        final PrintWriter out = spec.commandLine().getOut();
        final int[] seen = {0};

        try (HttpClient client =
                SocketClients.unrecorded(
                        new HttpClient.Settings(socket, context.limits().call(), null))) {
            // Quiet until a connection is blocked, for hours if need be.
            new ClearanceClient(client)
                    .subscribe(
                            new SubscribeRequest(),
                            Limits.none(),
                            event -> {
                                out.println(Json.write(event.value().toDocument()));
                                out.flush();
                                return count == 0 || ++seen[0] < count;
                            });
        }
        return 0;
    }
}
