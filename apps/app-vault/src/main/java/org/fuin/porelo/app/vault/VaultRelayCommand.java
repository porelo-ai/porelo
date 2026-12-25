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

    /** Where its starter releases it, once it confirmed the run this relay entered. */
    private final java.io.InputStream starter;

    /** Constructor for the command line: released on standard input. */
    public VaultRelayCommand() {
        this(System.in);
    }

    /**
     * Constructor with where the starter releases it.
     *
     * @param starter What the starter writes the release on.
     */
    VaultRelayCommand(final java.io.InputStream starter) {
        this.starter = starter;
    }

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
            names = org.fuin.porelo.shield.TaskEntry.PID,
            paramLabel = "<pid>",
            hidden = true,
            description =
                    "Container process whose network the relay was started in: it waits until its"
                            + " starter confirmed that process's run.")
    private @Nullable Long pid;

    @Option(
            names = org.fuin.porelo.shield.TaskEntry.BIND_IN,
            paramLabel = "<pid>",
            hidden = true,
            description =
                    "Container process whose root the socket of --at is bound in, reached through"
                            + " /proc/<pid>/root.")
    private @Nullable Long bindIn;

    // Required with --pid and --bind-in, and read with --bind-in: the relay's network namespace
    // is the nsenter prefix it was started in, whose run its starter confirms once it joined.
    @Option(
            names = org.fuin.porelo.shield.TaskEntry.PID_STARTED,
            paramLabel = "<instant>",
            hidden = true,
            description =
                    "Start of the task's process, in clock ticks since the machine's boot,"
                            + " required with --pid or --bind-in.")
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
        if ((bindIn != null || pid != null) && pidStarted == null) {
            spec.commandLine()
                    .getErr()
                    .println(
                            "porelo: --bind-in and --pid require --pid-started; give the task"
                                    + " process's start");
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
        if ((bindIn != null || pid != null)
                && !org.fuin.porelo.shield.JoinGate.held(starter, out)) {
            // Joined, holding nothing: no port, no socket, no pid record.
            spec.commandLine()
                    .getErr()
                    .println("porelo: " + org.fuin.porelo.shield.JoinGate.NOT_RELEASED);
            spec.commandLine().getErr().flush();
            return org.fuin.porelo.shield.JoinGate.REFUSED;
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

    /** The file key of what lies at a path, its link never followed, or {@code null}. */
    private static @Nullable Object keyOf(final Path path) {
        try {
            return java.nio.file.Files.readAttributes(
                            path,
                            java.nio.file.attribute.BasicFileAttributes.class,
                            java.nio.file.LinkOption.NOFOLLOW_LINKS)
                    .fileKey();
        } catch (final java.io.IOException ex) {
            return null;
        }
    }

    /**
     * Binds the socket in the task's root, asked whether the run goes on right before and again
     * once it is bound: {@code /proc/<pid>/root} is resolved when the path is used, so only a run
     * that still goes on after the bind is the one whose root it lies in.
     *
     * @param process The task's process, as --bind-in names it.
     * @param at The socket's path inside the task.
     * @return The bound socket.
     * @throws java.io.IOException If the run ended or could not be confirmed before or after, or
     *     the bind failed; a socket bound before a failed confirmation is closed and its path
     *     unlinked, never bound again.
     */
    java.nio.channels.ServerSocketChannel bindInTask(final long process, final String at)
            throws java.io.IOException {
        final org.fuin.porelo.shield.TaskEntry run =
                org.fuin.porelo.shield.TaskEntry.given(
                        context.processes()
                                .orElseThrow(() -> new java.io.IOException(NO_PROCESSES)),
                        process,
                        java.util.Objects.requireNonNull(
                                pidStarted, "--bind-in requires --pid-started"));
        final Path root =
                run.root()
                        .orElseThrow(
                                () ->
                                        new java.io.IOException(
                                                "the container's process is no longer the task's;"
                                                        + " its root was not opened"));
        final java.nio.channels.ServerSocketChannel bound = bind.bind(root, at);
        // The file it bound, by device and inode, read before the run is asked again.
        final Path path =
                bound.getLocalAddress() instanceof java.net.UnixDomainSocketAddress socketAt
                        ? socketAt.getPath()
                        : null;
        final Object key = path == null ? null : keyOf(path);
        if (run.ask() == org.fuin.porelo.runtime.container.RunAnswer.RUNS) {
            return bound;
        }
        bound.close();
        if (path == null || key == null || !key.equals(keyOf(path))) {
            throw new java.io.IOException(
                    "the container's process ended or could not be confirmed once the socket was"
                            + " bound at "
                            + at
                            + "; the socket was closed, and the socket was left because the path"
                            + " now names another file or could not be read; nothing is relayed");
        }
        String removed = "";
        try {
            java.nio.file.Files.deleteIfExists(path);
        } catch (final java.io.IOException ex) {
            removed = " (" + ex.getMessage() + ")";
        }
        throw new java.io.IOException(
                "the container's process ended or could not be confirmed once the socket was"
                        + " bound at "
                        + at
                        + "; the socket was closed and its path unlinked"
                        + removed
                        + ", which may have touched another task's filesystem, and nothing is"
                        + " relayed");
    }
}
