package org.fuin.porelo.app.vault;

import java.nio.file.Path;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.supervisor.SocketRelay;
import org.fuin.porelo.supervisor.TaskSocket;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Listens inside a task and forwards to the broker's socket on the host.
 *
 * <p>Started with the namespace-entering wrapper the ruleset and the resolver already use: on a
 * port in the task's network namespace for an agent that can only be given a URL, and on a socket
 * file in the task's own filesystem for an agent given a socket. It carries bytes and nothing else:
 * no credential passes through it that the broker has not already checked, and it resolves no
 * names.
 */
@Command(
        name = "relay",
        mixinStandardHelpOptions = true,
        description = "Forwards a port or a socket in a task to the broker socket.")
public class VaultRelayCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    /** Why no socket is bound in a task over a runtime that tells no process of its tasks. */
    private static final String NO_PROCESSES =
            org.fuin.porelo.app.base.RuntimeRole.PROCESSES.refusal("a socket bound in a task");

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(final PoreloContext context) {
        this.context = context;
    }

    @FunctionalInterface
    interface SocketBinder {
        java.nio.channels.ServerSocketChannel bind(Path root, String at) throws java.io.IOException;
    }

    /** Opens the socket in the task's root; a test records the attempted bind. */
    SocketBinder bind = TaskSocket::bind;

    @Option(
            names = "--listen",
            paramLabel = "<port>",
            description = "Loopback port to bind inside the task's network namespace.")
    private @Nullable Integer listen;

    @Option(
            names = org.fuin.porelo.shield.TaskEntry.BIND_IN,
            paramLabel = "<pid>",
            description =
                    "Container process whose root the socket of --at is bound in, reached through"
                            + " /proc/<pid>/root.")
    private @Nullable Long bindIn;

    // Read only with --bind-in. Without it nothing is entered here: the relay's network namespace
    // is the nsenter prefix it was started in, whose process its starter checks right before.
    @Option(
            names = org.fuin.porelo.shield.TaskEntry.PID_STARTED,
            paramLabel = "<instant>",
            description = "Start instant of --bind-in's process, required with --bind-in.")
    private @Nullable String pidStarted;

    @Option(
            names = "--at",
            paramLabel = "<path>",
            description = "Absolute path of the socket inside the task, with --bind-in.")
    private @Nullable String at;

    @Option(
            names = "--socket",
            paramLabel = "<file>",
            required = true,
            description = "Broker socket on the host to forward to.")
    private Path socket;

    @Option(
            names = "--pid-file",
            paramLabel = "<file>",
            description = "Where to write this process's id, so it can be reaped with the task.")
    private @Nullable Path pidFile;

    @Spec private CommandSpec spec;

    @Override
    public Integer call() throws Exception {

        final java.io.PrintWriter out = spec.commandLine().getOut();
        if (listen == null && bindIn == null || (bindIn == null) != (at == null)) {
            spec.commandLine()
                    .getErr()
                    .println("porelo: give --listen, or --bind-in with --at, or both");
            return 64;
        }
        if (bindIn != null && pidStarted == null) {
            spec.commandLine()
                    .getErr()
                    .println(
                            "porelo: --bind-in requires --pid-started; give the task process's"
                                    + " start instant");
            spec.commandLine().getErr().flush();
            return 64;
        }
        if (bindIn != null && context.processes().isEmpty()) {
            // Before anything is bound or recorded: the task's root is reached through its
            // process, which such a runtime never tells.
            spec.commandLine().getErr().println("porelo: " + NO_PROCESSES);
            spec.commandLine().getErr().flush();
            return 69;
        }
        // Held to the task's profile where the task is: the relay connects on an agent's behalf.
        final org.fuin.porelo.wire.AppArmorProfile apparmor =
                org.fuin.porelo.wire.AppArmorProfile.real();
        final java.util.List<SocketRelay> relays = new java.util.ArrayList<>();
        try {
            if (listen != null) {
                relays.add(
                        new SocketRelay(
                                new java.net.InetSocketAddress("127.0.0.1", listen),
                                socket,
                                apparmor.taskProfile(),
                                apparmor::changeProfile));
                out.println("relaying  127.0.0.1:" + listen + " -> " + socket);
            }
            if (bindIn != null && at != null) {
                relays.add(
                        new SocketRelay(
                                bindInTask(bindIn, at),
                                socket,
                                apparmor.taskProfile(),
                                apparmor::changeProfile));
                out.println("relaying  " + at + " in the task -> " + socket);
            }
            if (pidFile != null) {
                org.fuin.porelo.wire.HelperPid.record(pidFile);
            }
            out.flush();
            final java.util.List<Thread> serving = new java.util.ArrayList<>();
            for (final SocketRelay relay : relays) {
                serving.add(Thread.ofPlatform().name("porelo-relay").start(relay));
            }
            for (final Thread each : serving) {
                each.join();
            }
        } finally {
            relays.forEach(SocketRelay::close);
        }
        return 0;
    }

    java.nio.channels.ServerSocketChannel bindInTask(final long pid, final String at)
            throws java.io.IOException {
        final Path root =
                org.fuin.porelo.shield.TaskEntry.given(
                                context.processes()
                                        .orElseThrow(() -> new java.io.IOException(NO_PROCESSES)),
                                pid,
                                java.util.Objects.requireNonNull(
                                        pidStarted, "--bind-in requires --pid-started"))
                        .root()
                        .orElseThrow(
                                () ->
                                        new java.io.IOException(
                                                "the container's process is no longer the task's;"
                                                        + " its root was not opened"));
        return bind.bind(root, at);
    }
}
