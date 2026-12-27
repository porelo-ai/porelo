package org.fuin.porelo.app.task;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.daemon.gate.BeginRunRequest;
import org.fuin.porelo.contracts.daemon.gate.GateClient;
import org.fuin.porelo.contracts.http.CallFailedException;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.contracts.http.Limits;
import org.fuin.porelo.core.process.SocketClients;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * Begins a task's run at its pull request, or at another task's push waiting at the gate, in the
 * daemon, for a start made outside it: the daemon keeps every task's current run, and a run begun
 * anywhere else would end with the process that began it. Without a daemon that answers, the run
 * does not begin and the start is refused.
 */
public final class DaemonRunStarts implements TaskLaunch.RunStarts {

    private final Path socket;
    private final LimitFactors limits;

    /**
     * Constructor.
     *
     * @param socket The daemon's socket.
     * @param limits The account's time factors.
     */
    public DaemonRunStarts(final Path socket, final LimitFactors limits) {
        this.socket = Objects.requireNonNull(socket, "socket");
        this.limits = Objects.requireNonNull(limits, "limits");
    }

    /**
     * Returns the daemon of a machine.
     *
     * @param context The machine.
     * @return Its run starts.
     */
    public static DaemonRunStarts of(final PoreloContext context) {
        return new DaemonRunStarts(context.paths().daemonSocket(), context.limits());
    }

    @Override
    public void begin(final String container, final RunPlace place) {
        if (!place.beginsRun()) {
            return;
        }
        try (HttpClient client =
                SocketClients.of(new HttpClient.Settings(socket, limits.call(), null))) {
            connected(client);
            new GateClient(client)
                    .beginRun(new BeginRunRequest(container), Limits.within(limits.call()));
        } catch (final ContractException ex) {
            throw new Refused(said(ex.error(), ex.parameters()), ex);
        } catch (final CallFailedException ex) {
            // Whether the run began is not known: the start is refused, never gone on with.
            throw new Refused(said("Refused", Map.of()), ex);
        }
    }

    @Override
    public @Nullable String unwatched() {
        try (HttpClient client =
                SocketClients.of(new HttpClient.Settings(socket, limits.call(), null))) {
            client.connect();
            return null;
        } catch (final CallFailedException ex) {
            return "porelod does not answer at "
                    + socket
                    + ", and it is what ends a task started with --end-when-settled; start porelod"
                    + " and start the task again";
        }
    }

    private void connected(final HttpClient client) {
        try {
            client.connect();
        } catch (final CallFailedException ex) {
            throw new Refused(
                    "porelod does not answer at "
                            + socket
                            + ", and a task's run at its place begins there; start porelod and"
                            + " start the task again",
                    ex);
        }
    }

    /**
     * The refusal as the CLI says a typed refusal, {@code {"refused": NAME, ...its fields}}; never
     * a credential, since none is in them.
     */
    private static String said(final String name, final Map<String, ?> answered) {
        final Map<String, Object> said = new LinkedHashMap<>();
        said.put("refused", name);
        answered.forEach(said::putIfAbsent);
        return Json.write(said);
    }
}
