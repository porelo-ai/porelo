package org.fuin.porelo.app.egress;

import java.io.PrintWriter;
import java.util.concurrent.Callable;
import org.fuin.porelo.shield.BlockedConnection;
import org.fuin.porelo.shield.NetlinkException;
import org.fuin.porelo.shield.NflogReader;
import org.fuin.porelo.shield.NftRuleset;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Reads dropped packets from an NFLOG group and prints them as line JSON.
 *
 * <p>Started by the reader hook, which enters the container's network namespace first. Started by a
 * watcher with {@code --pid}, it says it joined and waits on its standard input until the watcher
 * confirmed the run it entered. It is not a command an operator would normally type, but it is
 * genuinely useful when diagnosing a container that cannot reach something, so it is not hidden.
 *
 * <p>This is also where the netlink downcalls are exercised in the shipped binary, which is how the
 * hand-written FFM registrations in {@code porelo-shield} get verified rather than assumed.
 */
@Command(
        name = "read",
        mixinStandardHelpOptions = true,
        description = "Reads blocked connections from the container's firewall log.")
public class ShieldReadCommand implements Callable<Integer> {

    @Option(
            names = "--group",
            paramLabel = "<n>",
            description = "NFLOG group to bind. Default: ${DEFAULT-VALUE}")
    private int group = NftRuleset.NFLOG_GROUP;

    @Option(
            names = "--count",
            paramLabel = "<n>",
            description = "Stop after this many events. Zero means run until killed.")
    private int count;

    @Option(
            names = "--all",
            description =
                    "Reports every dropped packet, including multicast and IPv6 link-local noise and the retries of"
                            + " one connection attempt.")
    private boolean all;

    @Option(
            names = "--report-to",
            paramLabel = "<socket>",
            description = "Sends each event to a clearance service instead of stdout.")
    private java.nio.file.@Nullable Path reportTo;

    @Option(
            names = org.fuin.porelo.shield.TaskEntry.PID,
            paramLabel = "<pid>",
            hidden = true,
            description =
                    "Container process whose network it was started in: it waits until its starter"
                            + " confirmed that process's run.")
    private @Nullable Long pid;

    @Option(
            names = org.fuin.porelo.shield.TaskEntry.PID_STARTED,
            paramLabel = "<instant>",
            hidden = true,
            description =
                    "Start of that process, in clock ticks since the machine's boot, required with --pid.")
    private @Nullable String pidStarted;

    @Spec private CommandSpec spec;

    /** Where its starter releases it, once it confirmed the run this reader entered. */
    private final java.io.InputStream starter;

    /** Constructor for the command line: released on standard input. */
    public ShieldReadCommand() {
        this(System.in);
    }

    /**
     * Constructor with where the starter releases it.
     *
     * @param starter What the starter writes the release on.
     */
    ShieldReadCommand(final java.io.InputStream starter) {
        this.starter = starter;
    }

    @Override
    public Integer call() throws java.io.IOException {

        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();

        if (pid != null && pidStarted == null) {
            err.println("porelo: --pid requires --pid-started; give the process's start");
            err.flush();
            return 64;
        }
        if (pid != null && !org.fuin.porelo.shield.JoinGate.held(starter, out)) {
            // Joined, holding nothing: no NFLOG group bound, nothing reported.
            err.println("porelo: " + org.fuin.porelo.shield.JoinGate.NOT_RELEASED);
            err.flush();
            return org.fuin.porelo.shield.JoinGate.REFUSED;
        }

        try (NflogReader reader = new NflogReader(group);
                org.fuin.porelo.contracts.http.HttpClient client = connect()) {

            final int[] seen = {0};
            final org.fuin.porelo.shield.RetryFold fold = new org.fuin.porelo.shield.RetryFold();
            reader.readUntilStopped(
                    event -> {
                        if (!all && !event.worthRecording()) {
                            // Router solicitations and multicast listener reports are dropped by
                            // the default-deny chain too. Passing them on would bury the events
                            // that matter.
                            return;
                        }
                        if (!all && !fold.isNew(event)) {
                            // A retry of an attempt already said: one attempt is one line.
                            return;
                        }
                        if (client == null) {
                            out.println(event.toJson());
                            out.flush();
                        } else {
                            report(client, event, err);
                        }
                        if (count > 0 && ++seen[0] >= count) {
                            reader.stop();
                        }
                    });
            return 0;

        } catch (NetlinkException ex) {
            // Almost always: started outside the container's network namespace, where there is no
            // CAP_NET_ADMIN. Say that rather than printing an errno.
            err.println("porelo: " + ex.getMessage());
            err.println("porelo: the reader must run inside the container's network namespace");
            err.flush();
            return 69;
        }
    }

    private org.fuin.porelo.contracts.http.@Nullable HttpClient connect()
            throws org.fuin.porelo.contracts.http.CallFailedException {
        return reportTo == null
                ? null
                : org.fuin.porelo.contracts.http.HttpClient.of(
                                new org.fuin.porelo.contracts.http.HttpClient.Settings(
                                        reportTo, org.fuin.porelo.wire.LimitFactors.CALL, null))
                        .connect();
    }

    private void report(
            org.fuin.porelo.contracts.http.HttpClient client,
            BlockedConnection event,
            PrintWriter err) {
        try {
            // Answered when the operator decides or the watcher's question runs out, which it
            // sets itself (60 s by default): a deadline of the client's own cut that wait off and
            // closed the connection every later report needs.
            new org.fuin.porelo.contracts.daemon.clearance.ClearanceClient(client)
                    .report(
                            org.fuin.porelo.contracts.daemon.clearance.ReportRequest.builder()
                                    .prefix(event.prefix())
                                    .protocol(event.protocolName())
                                    .destination(event.destination())
                                    .port((long) event.port())
                                    .build(),
                            org.fuin.porelo.contracts.http.Limits.none());
        } catch (final java.io.IOException | RuntimeException ex) {
            // The hub going away must not stop the reader: the firewall keeps dropping either way,
            // and a reader that exits takes the audit trail with it.
            err.println("porelo: cannot report " + event.describe() + ": " + ex.getMessage());
            err.flush();
        }
    }

    /**
     * Returns the event type this command reports, so the class is not mistaken for unused.
     *
     * @return Event class.
     */
    static Class<BlockedConnection> eventType() {
        return BlockedConnection.class;
    }
}
