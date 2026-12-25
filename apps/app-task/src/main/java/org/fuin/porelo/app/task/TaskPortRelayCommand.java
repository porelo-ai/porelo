package org.fuin.porelo.app.task;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import org.fuin.porelo.supervisor.PortRelay;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * The half of a task's forwarded port that runs in the task's network namespace.
 *
 * <p>Started by {@code porelo task port} with the namespace-entering wrapper the ruleset uses, so
 * it shares the task's network and keeps the host's filesystem: it listens on a socket file in an
 * owner-only directory on the host, which nothing in the task can see, and carries each connection
 * to the task's port on the task's loopback. It listens on no port, so nothing in the task can open
 * a connection through it.
 *
 * <p>Started with {@code --pid}, it says it joined and waits on its standard input until its
 * starter confirmed the run it entered, before it binds or records anything.
 *
 * <p>It ends when its standard input ends: the command that started it holds the other end, so the
 * half in the task does not outlive the forward, however the command ended.
 */
@Command(
        name = "port-relay",
        hidden = true,
        mixinStandardHelpOptions = true,
        description = "Helper: carries a forwarded port from a socket file to a port in a task.")
public class TaskPortRelayCommand implements Callable<Integer> {

    @Option(
            names = "--socket",
            paramLabel = "<file>",
            required = true,
            description = "Socket file to listen on, in an owner-only directory.")
    private Path socket;

    @Option(
            names = "--port",
            paramLabel = "<port>",
            required = true,
            description = "The task's port, on its loopback.")
    private int port;

    @Option(
            names = "--pid-file",
            paramLabel = "<file>",
            description = "Where to write this process's id, so it is stopped with the task.")
    private @Nullable Path pidFile;

    @Option(
            names = org.fuin.porelo.shield.TaskEntry.PID,
            paramLabel = "<pid>",
            description =
                    "Container process whose network it was started in: it waits until its starter"
                            + " confirmed that process's run.")
    private @Nullable Long pid;

    @Option(
            names = org.fuin.porelo.shield.TaskEntry.PID_STARTED,
            paramLabel = "<instant>",
            description =
                    "Start of that process, in clock ticks since the machine's boot, required with --pid.")
    private @Nullable String pidStarted;

    @Spec private CommandSpec spec;

    /** What ends the relay when it ends; the command that started it holds the other side. */
    InputStream until = System.in;

    @Override
    public Integer call() throws Exception {
        try {
            PortForward.checkTaskPort(port);
        } catch (PortForward.Refused ex) {
            spec.commandLine().getErr().println("porelo: " + ex.getMessage());
            spec.commandLine().getErr().flush();
            return 64;
        }
        if (pid != null && pidStarted == null) {
            spec.commandLine()
                    .getErr()
                    .println("porelo: --pid requires --pid-started; give the process's start");
            spec.commandLine().getErr().flush();
            return 64;
        }
        if (pid != null
                && !org.fuin.porelo.shield.JoinGate.held(until, spec.commandLine().getOut())) {
            // Joined, holding nothing: no socket, no pid record.
            spec.commandLine()
                    .getErr()
                    .println("porelo: " + org.fuin.porelo.shield.JoinGate.NOT_RELEASED);
            spec.commandLine().getErr().flush();
            return org.fuin.porelo.shield.JoinGate.REFUSED;
        }
        // Bound before anything is removed on the way out: a refusal because something already
        // lay at the path leaves that file alone.
        final java.nio.channels.ServerSocketChannel listener;
        try {
            listener = PortRelay.ownerOnly(socket);
        } catch (org.fuin.porelo.supervisor.SupervisorException ex) {
            spec.commandLine().getErr().println("porelo: " + ex.getMessage());
            spec.commandLine().getErr().flush();
            return 73;
        }
        try (PortRelay relay = new PortRelay(listener, PortRelay.loopback(port))) {
            if (pidFile != null) {
                org.fuin.porelo.wire.HelperPid.record(pidFile);
            }
            spec.commandLine().getOut().println("relaying  " + socket + " -> port " + port);
            spec.commandLine().getOut().flush();
            Thread.ofPlatform().name("porelo-port-relay").daemon(true).start(relay);
            final byte[] ignored = new byte[256];
            while (until.read(ignored) >= 0) {
                // Nothing is ever sent; only the end matters.
            }
        } finally {
            Files.deleteIfExists(socket);
            if (pidFile != null) {
                Files.deleteIfExists(pidFile);
            }
        }
        return 0;
    }
}
