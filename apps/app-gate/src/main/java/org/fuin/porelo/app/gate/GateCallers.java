package org.fuin.porelo.app.gate;

import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.nio.channels.SocketChannel;
import java.time.Duration;
import java.util.Set;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.GitHttpServer;
import org.fuin.porelo.supervisor.LookupTurns;
import org.fuin.porelo.supervisor.PeerOwners;
import org.fuin.porelo.supervisor.PortRelay;
import org.fuin.porelo.supervisor.ProcNetTcp;
import org.fuin.porelo.supervisor.SameAccount;
import org.fuin.porelo.supervisor.SupervisorException;
import org.fuin.porelo.wire.LimitFactors;

/**
 * Tells at both ports of a gate, the task's and the one of the server behind it, whether the
 * account that runs the gate opened a connection. Both ask in the same turns, one after another.
 */
final class GateCallers implements PortRelay.Admission, GitHttpServer.Callers {

    /** How long a connection waits for its turn: one refused is a push or a signature lost. */
    private static final Duration PATIENCE = Duration.ofSeconds(10);

    private final SameAccount account;

    private final LookupTurns turns;

    private GateCallers(final SameAccount account, final LookupTurns turns) {
        this.account = account;
        this.turns = turns;
    }

    /**
     * Returns the check over this machine's socket tables.
     *
     * @param limits The factors its patience follows.
     * @param err Where a refused connection is said.
     * @return The check.
     * @throws GateException When this program's own account cannot be told.
     */
    static GateCallers of(final LimitFactors limits, final PrintWriter err) {
        return of(new ProcNetTcp(), limits, err);
    }

    /** As above, with the owners looked up elsewhere, for a test. */
    static GateCallers of(
            final PeerOwners owners, final LimitFactors limits, final PrintWriter err) {
        try {
            return new GateCallers(
                    SameAccount.ofThisProcess(owners, SameAccount.saying(line -> say(err, line))),
                    new LookupTurns(
                            limits.machines(PATIENCE),
                            () ->
                                    say(
                                            err,
                                            "porelo: refused a connection: too many wait for their"
                                                    + " account's check")));
        } catch (SupervisorException ex) {
            throw new GateException("Cannot tell whose connections the gate serves", ex);
        }
    }

    private static void say(final PrintWriter err, final String line) {
        err.println(line);
        err.flush();
    }

    @Override
    public boolean admits(final SocketChannel client) {
        return turns.of(account).admits(client);
    }

    @Override
    public boolean admits(final InetSocketAddress from, final InetSocketAddress here) {
        return turns.admits(() -> account.admitted(Set.of(from), here).contains(from));
    }
}
