package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.account.PoreloBinary;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.base.Teardown;
import org.fuin.porelo.app.cli.Suggests;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.TaskTarget;
import org.fuin.porelo.supervisor.PortRelay;
import org.fuin.porelo.wire.HelperPid;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Makes a port a server in a running task listens on reachable on this machine's loopback, for as
 * long as the command runs.
 *
 * <p><strong>Two halves, one way.</strong> The host's half listens on {@code 127.0.0.1} and {@code
 * ::1} and carries each connection to a socket file in an owner-only directory of the task's
 * runtime state; the task's half ({@link TaskPortRelayCommand}), started in the task's network
 * namespace, listens on that socket file and carries the connection on to the task's port. Nothing
 * listens in the task, so nothing in the task can open a connection through the forward.
 *
 * <p><strong>The opening account's alone.</strong> Every account of the machine reaches a port on
 * loopback, so the host's half carries only connections that its own account opened, as the
 * kernel's socket tables name their owner ({@link org.fuin.porelo.supervisor.SameAccount}). Any
 * other, or one whose owner cannot be told, is closed before anything reaches the task, and
 * journaled with the peer's uid and nothing it sent. The task's half needs no such check: its
 * socket file lies in an owner-only directory, which only this account enters.
 *
 * <p><strong>Said before the address.</strong> A page opened from the forward is the agent's work,
 * run by the person's browser with the person's network: past the task's egress policy. The command
 * says so first, and the forward is opened only by this command, never by anything a task reaches.
 *
 * <p>Each forward opened and closed is a line in {@link PoreloPaths#portJournal()}. Both halves
 * record their process in the task's state directory, so stopping the task stops the forward too.
 *
 * <p><strong>One forward of a port at a time.</strong> A forward holds a lock in the task's state
 * directory for as long as it runs, taken before it looks at or removes anything; a second forward
 * of the same port is refused. Under that lock it journals the close of an earlier forward whose
 * host's half was killed before it could, and clears what that one left.
 */
@Command(
        name = "port",
        mixinStandardHelpOptions = true,
        description =
                "Makes a task's port reachable on this machine's loopback only, until interrupted.")
public class TaskPortCommand implements Callable<Integer>, PoreloFactory.ContextAware, Suggests {

    @Parameters(
            index = "0",
            paramLabel = "TASK",
            description = "A running task's name, as 'porelo task list' showed it.")
    private String container;

    @Parameters(
            index = "1",
            paramLabel = "PORT",
            description = "The port a server in the task listens on.")
    private int port;

    @Option(
            names = "--local",
            paramLabel = "<port>",
            description =
                    "Port on 127.0.0.1 and ::1, 1024 or above; 0 takes any free one. Default: PORT,"
                            + " or 0 when PORT is below 1024.")
    private @Nullable Integer local;

    @Option(names = "--stop", description = "Ends the forward of PORT another command holds.")
    private boolean stop;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    @Override
    public List<String> candidates() {
        return TaskCandidates.running(context);
    }

    @Override
    public String candidateLabel() {
        return "running tasks";
    }

    /**
     * Returns the record of the host's half of a forward.
     *
     * @param state The task's state directory.
     * @param port The task's port.
     * @return The pid file.
     */
    static Path hostRecord(final Path state, final int port) {
        return state.resolve("port-" + port + ".pid");
    }

    /**
     * Returns the record of the task's half of a forward.
     *
     * @param state The task's state directory.
     * @param port The task's port.
     * @return The pid file.
     */
    static Path taskRecord(final Path state, final int port) {
        return state.resolve("port-" + port + "-relay.pid");
    }

    /**
     * Returns the lock a forward of one port holds for as long as it runs.
     *
     * @param state The task's state directory.
     * @param port The task's port.
     * @return The lock file.
     */
    static Path lockFile(final Path state, final int port) {
        return state.resolve("port-" + port + ".lock");
    }

    /**
     * Returns the port on this machine a forward asks for.
     *
     * @param local What {@code --local} gave, if anything.
     * @param port The task's port.
     * @return {@code local} when given, else the task's port, or {@code 0} (any free one) when the
     *     task's port is below {@link PortForward#LOWEST}.
     */
    static int localPort(final @Nullable Integer local, final int port) {
        if (local != null) {
            return local;
        }
        return port < PortForward.LOWEST ? 0 : port;
    }

    /** How long a forward waits for the relay in the task to join it and to record itself. */
    static final java.time.Duration RELAY_PATIENCE = java.time.Duration.ofSeconds(20);

    /** The most bytes a Unix socket's path holds. */
    static final int SOCKET_PATH_MAX = 107;

    @Override
    public Integer call() {
        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();
        try {
            PortForward.checkTaskPort(port);
            if (local != null) {
                PortForward.checkLocalPort(local);
            }
        } catch (PortForward.Refused ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 64;
        }
        container = TaskTarget.spelled(context, container);
        // The whole name, before any path is built from it: a name that only begins as a task's
        // does, such as one holding '..', would name a directory outside the runtime directory.
        if (!container.matches(org.fuin.porelo.core.project.ContainerName.NAME_PATTERN)
                || !org.fuin.porelo.core.project.ContainerName.isTask(container)) {
            err.println("porelo: '" + container + "' is not a task of this machine");
            Suggests.offer(err, this);
            err.flush();
            return 64;
        }
        final Path state = context.paths().tasks().containerState(container);
        if (stop) {
            return stop(state, out);
        }
        final org.fuin.porelo.runtime.container.TaskProcesses processes =
                context.processes().orElse(null);
        if (processes == null) {
            // Before its lock, its records or its socket are touched: the task's half of a forward
            // listens in its network namespace, which such a runtime never gives.
            err.println(
                    "porelo: no forward of port "
                            + port
                            + " was opened, since "
                            + org.fuin.porelo.app.base.RuntimeRole.PROCESSES.refusal(
                                    "a forward into a task"));
            err.flush();
            return 69;
        }
        final Integer sandboxed = refusedUnderGvisor(err);
        if (sandboxed != null) {
            return sandboxed;
        }
        final Path socket = state.resolve("port-" + port).resolve("relay.sock");
        final int length =
                socket.toAbsolutePath()
                        .toString()
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8)
                        .length;
        if (length > SOCKET_PATH_MAX) {
            err.println(
                    "porelo: the forward's socket "
                            + socket
                            + " is "
                            + length
                            + " bytes long, and a Unix socket's path holds "
                            + SOCKET_PATH_MAX
                            + "; a shorter XDG_RUNTIME_DIR, or a task with a shorter name, makes"
                            + " room");
            err.flush();
            return 69;
        }
        if (!Files.isDirectory(state, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return notRunning(err);
        }
        // Held for the whole forward, and taken before anything is looked at or removed: two
        // forwards of one port would otherwise both find it free and remove each other's socket
        // and records.
        try (java.nio.channels.FileChannel lock =
                java.nio.channels.FileChannel.open(
                        lockFile(state, port),
                        java.util.Set.of(
                                java.nio.file.StandardOpenOption.CREATE,
                                java.nio.file.StandardOpenOption.WRITE,
                                java.nio.file.LinkOption.NOFOLLOW_LINKS),
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rw-------")))) {
            if (!locked(lock)) {
                return alreadyForwarded(state, err);
            }
            return held(state, socket, processes, out, err);
        } catch (IOException ex) {
            err.println(
                    "porelo: could not take the lock "
                            + lockFile(state, port)
                            + ": "
                            + ex.getMessage());
            err.flush();
            return 73;
        }
    }

    /**
     * Refuses a gVisor task before anything of the forward is made: the forward would listen in the
     * network namespace the machine gave the task, where none of its servers can be reached.
     */
    private @Nullable Integer refusedUnderGvisor(final PrintWriter err) {
        final String runtime;
        try {
            runtime =
                    context.containers().poreloTasks().stream()
                            .filter(task -> task.name().equals(container))
                            .findFirst()
                            .map(org.fuin.porelo.runtime.ContainerSummary::runtime)
                            .orElse(null);
        } catch (final org.fuin.porelo.core.process.CommandException ex) {
            err.println(
                    "porelo: no forward was opened, since the container runtime could not be asked: "
                            + ex.getMessage());
            err.flush();
            return 69;
        }
        if (!org.fuin.porelo.core.project.TaskRuntime.GVISOR.word().equals(runtime)) {
            return null;
        }
        err.println(
                "porelo: no forward of port "
                        + port
                        + " was opened: "
                        + container
                        + " runs under gVisor, which keeps the task's loopback to itself, so nothing"
                        + " on this machine reaches a server in it");
        err.flush();
        return 69;
    }

    /** Takes the lock, or says that another forward holds it. */
    private static boolean locked(final java.nio.channels.FileChannel lock) throws IOException {
        try {
            return lock.tryLock() != null;
        } catch (java.nio.channels.OverlappingFileLockException ex) {
            // This process holds it already.
            return false;
        }
    }

    private int notRunning(final PrintWriter err) {
        err.println(
                "porelo: "
                        + container
                        + " is not running - 'porelo task start' brings it back first");
        err.flush();
        return 69;
    }

    private int alreadyForwarded(final Path state, final PrintWriter err) {
        final java.util.Optional<ProcessHandle> holder =
                HelperPid.verified(hostRecord(state, port));
        err.println(
                "porelo: port "
                        + port
                        + " of "
                        + container
                        + " is already forwarded"
                        + holder.map(found -> ", by process " + found.pid()).orElse("")
                        + "; 'porelo task port "
                        + container
                        + " "
                        + port
                        + " --stop' ends it");
        err.flush();
        return 69;
    }

    /**
     * Opens the forward under its lock: clears what a forward that ended without its close left,
     * then binds the listeners and holds the forward.
     *
     * @return Exit code.
     */
    private int held(
            final Path state,
            final Path socket,
            final org.fuin.porelo.runtime.container.TaskProcesses processes,
            final PrintWriter out,
            final PrintWriter err) {
        if (HelperPid.verified(hostRecord(state, port)).isPresent()) {
            return alreadyForwarded(state, err);
        }
        final java.util.Optional<ProcessHandle> inside =
                HelperPid.verified(taskRecord(state, port));
        if (inside.isPresent()) {
            // Its socket may still be in use: it is left alone, and ended by the person's word.
            err.println(
                    "porelo: a relay of an earlier forward of port "
                            + port
                            + " still runs in "
                            + container
                            + ", process "
                            + inside.get().pid()
                            + "; 'porelo task port "
                            + container
                            + " "
                            + port
                            + " --stop' ends it");
            err.flush();
            return 69;
        }
        final Path journal = context.paths().portJournal();
        final Path directory = socket.getParent();
        try {
            // A forward whose host's half was killed wrote no close: it is written now, and what
            // it left is cleared, since no half of it runs any more.
            PortForward.closeLost(journal, container, port);
            Files.deleteIfExists(hostRecord(state, port));
            Files.deleteIfExists(taskRecord(state, port));
            Files.deleteIfExists(socket);
            Files.deleteIfExists(directory);
        } catch (IOException ex) {
            err.println(
                    "porelo: could not clear what an earlier forward of port "
                            + port
                            + " left ("
                            + ex.getMessage()
                            + "), so it is not opened");
            err.flush();
            return 73;
        }
        java.util.Optional<org.fuin.porelo.shield.TaskEntry> process;
        try {
            // A task Porelo holds no container id for has no run.
            process =
                    org.fuin.porelo.shield.TaskEntry.current(
                            context.containers(), processes, container);
        } catch (org.fuin.porelo.runtime.RuntimeUnreachable ex) {
            // Not "not running": the container may well run, and nothing about it is known.
            err.println(
                    "porelo: no forward of port "
                            + port
                            + " was opened, since "
                            + TaskControl.UNASKED
                            + ": "
                            + ex.getMessage());
            err.flush();
            return 69;
        }
        if (process.isEmpty()) {
            return notRunning(err);
        }
        final PortForward.Listeners listeners;
        try {
            listeners = PortForward.listen(localPort(local, port));
        } catch (PortForward.Refused ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 69;
        }
        return forward(listeners, state, process.get(), out, err);
    }

    /**
     * Opens the forward on listeners already bound, and holds it until it ends.
     *
     * @return Exit code.
     */
    private int forward(
            final PortForward.Listeners listeners,
            final Path state,
            final org.fuin.porelo.shield.TaskEntry process,
            final PrintWriter out,
            final PrintWriter err) {
        final Path directory = state.resolve("port-" + port);
        final Path socket = directory.resolve("relay.sock");
        final List<InetSocketAddress> ends = listeners.addresses();
        final Path journal = context.paths().portJournal();
        final Held held = new Held();
        // Run once, on the way out of this method or from the shutdown hook when a signal (Ctrl+C,
        // --stop, a stop of the task) ends the process: the journal's close is written either way.
        try (Teardown closing =
                Teardown.arm(
                        () -> close(listeners, held, state, directory, socket, ends, journal))) {
            // Every account of the machine reaches a port on loopback: only connections this
            // process's own account opened are carried, and each other one is journaled.
            final PortForward.Refusals refusals =
                    new PortForward.Refusals(
                            journal,
                            container,
                            port,
                            ends,
                            java.time.Instant::now,
                            ex -> {
                                err.println(
                                        "porelo: could not journal a refused connection in "
                                                + journal
                                                + ": "
                                                + ex.getMessage());
                                err.flush();
                            });
            held.refusals = refusals;
            final org.fuin.porelo.supervisor.SameAccount admission;
            try {
                admission = org.fuin.porelo.supervisor.SameAccount.ofThisProcess(refusals);
            } catch (org.fuin.porelo.supervisor.SupervisorException ex) {
                err.println(
                        "porelo: "
                                + ex.getMessage()
                                + ", so who connects cannot be checked and the forward is not"
                                + " opened");
                err.flush();
                return 70;
            }
            try {
                Files.createDirectory(
                        directory,
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rwx------")));
            } catch (IOException ex) {
                err.println("porelo: could not make " + directory + ": " + ex.getMessage());
                err.flush();
                return 73;
            }
            final List<String> relay = new java.util.ArrayList<>();
            relay.addAll(
                    List.of(
                            PoreloBinary.path(),
                            "task",
                            "port-relay",
                            "--socket",
                            socket.toString(),
                            "--port",
                            String.valueOf(port),
                            "--pid-file",
                            taskRecord(state, port).toString()));
            // It waits once it joined, until the run it entered is confirmed.
            relay.addAll(process.option(org.fuin.porelo.shield.TaskEntry.PID));
            relay.addAll(process.option(org.fuin.porelo.shield.TaskEntry.PID_STARTED));
            final Path log = state.resolve("port-" + port + ".log");
            final Process started;
            try {
                // Its standard input carries its release, then stays open and unused: when this
                // process ends, however it ends, the half in the task reads its end and goes too.
                started = startRelay(process, relay, log);
                held.inside = started;
            } catch (IOException ex) {
                err.println("porelo: could not start the relay in the task: " + ex.getMessage());
                err.flush();
                return 70;
            }
            if (HelperPid.await(
                            taskRecord(state, port),
                            HelperPid.deadline(context.limits().machines(RELAY_PATIENCE)),
                            context.limits())
                    .isEmpty()) {
                err.println("porelo: the relay in the task did not come up; see " + log);
                err.flush();
                return 70;
            }
            try {
                HelperPid.record(hostRecord(state, port));
                // Journaled before the address is shown: a forward the journal does not name is
                // one nobody can account for later, so it is not opened.
                PortForward.journal(
                        journal, PortForward.line("opened", container, port, ends, "task port"));
                held.opened = true;
            } catch (IOException ex) {
                err.println(
                        "porelo: could not journal the forward in "
                                + journal
                                + ", so it is not opened: "
                                + ex.getMessage());
                err.flush();
                return 73;
            }
            for (final java.nio.channels.ServerSocketChannel channel : listeners.channels()) {
                final PortRelay each =
                        new PortRelay(
                                channel,
                                List.of(java.net.UnixDomainSocketAddress.of(socket)),
                                admission);
                held.relays.add(each);
                Thread.ofPlatform().name("porelo-port").daemon(true).start(each);
            }
            PortForward.announce(out, container, port, ends, journal);
            final int ended;
            try {
                ended = started.waitFor();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                held.via = "interrupt";
                return 130;
            }
            held.via = "relay-ended";
            err.println(
                    "porelo: the relay in the task ended (exit "
                            + ended
                            + "), and with it the forward; see "
                            + log);
            err.flush();
            return 70;
        }
    }

    /**
     * Wraps the task half's command in its run's network, asked right before; a test supplies the
     * task half.
     */
    java.util.function.BiFunction<
                    org.fuin.porelo.shield.TaskEntry,
                    List<String>,
                    java.util.Optional<List<String>>>
            namespace = org.fuin.porelo.shield.TaskEntry::inNetwork;

    /**
     * Starts the half in the task and releases it once the run it entered is confirmed: one that is
     * not released is ended before it binds anything.
     */
    Process startRelay(
            final org.fuin.porelo.shield.TaskEntry process,
            final List<String> relay,
            final Path log)
            throws IOException {
        final List<String> command =
                namespace
                        .apply(process, relay)
                        .orElseThrow(
                                () ->
                                        new IOException(
                                                "the container's process is no longer the task's;"
                                                        + " its port was not opened"));
        final java.util.function.BooleanSupplier joined =
                org.fuin.porelo.shield.JoinGate.inLog(log);
        final Process started =
                new ProcessBuilder(command)
                        .redirectErrorStream(true)
                        .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()))
                        .start();
        final java.util.Optional<org.fuin.porelo.shield.JoinGate.Refused> refused =
                org.fuin.porelo.shield.JoinGate.release(
                        process,
                        started,
                        joined,
                        context.limits().machines(RELAY_PATIENCE),
                        context.limits());
        if (refused.isPresent()) {
            throw new IOException(
                    "the relay in the task was not released, since "
                            + refused.get()
                            + "; its port was not opened");
        }
        return started;
    }

    /** What one forward holds while it runs, for its close. */
    private static final class Held {

        /** The relays on the host's listeners. */
        private final List<PortRelay> relays = new java.util.concurrent.CopyOnWriteArrayList<>();

        /** The half in the task, once started. */
        private volatile @Nullable Process inside;

        /** Whether the open was journaled, so the close is too. */
        private volatile boolean opened;

        /** What ended it; a signal unless the command saw the end itself. */
        private volatile String via = "signal";

        /** The refusals journaled, whose count not journaled the close carries. */
        private volatile PortForward.@Nullable Refusals refusals;
    }

    /** Ends a forward: the listeners first, so nothing new arrives, then the task's half. */
    private void close(
            final PortForward.Listeners listeners,
            final Held held,
            final Path state,
            final Path directory,
            final Path socket,
            final List<InetSocketAddress> ends,
            final Path journal) {
        held.relays.forEach(PortRelay::close);
        listeners.close();
        final Process inside = held.inside;
        if (inside != null) {
            HelperPid.end(
                    inside.toHandle(),
                    context.limits().machines(GateWiring.HELPER_GRACE),
                    context.limits());
        }
        try {
            Files.deleteIfExists(socket);
            Files.deleteIfExists(directory);
            Files.deleteIfExists(taskRecord(state, port));
            if (held.opened) {
                Files.deleteIfExists(hostRecord(state, port));
                final PortForward.Refusals refusals = held.refusals;
                PortForward.journal(
                        journal,
                        PortForward.closedLine(
                                container,
                                port,
                                ends,
                                refusals == null ? 0 : refusals.drain(),
                                held.via));
            }
        } catch (IOException ex) {
            // On the way out; what is left is named by nothing that runs, and the next forward of
            // the port clears its directory.
        }
    }

    /**
     * Ends the forward another command holds.
     *
     * @return Exit code.
     */
    private int stop(final Path state, final PrintWriter out) {
        final List<ProcessHandle> found = new ArrayList<>();
        HelperPid.verified(hostRecord(state, port)).ifPresent(found::add);
        HelperPid.verified(taskRecord(state, port)).ifPresent(found::add);
        if (found.isEmpty()) {
            out.println("No forward of port " + port + " of " + container + "; nothing to stop.");
            out.flush();
            return 0;
        }
        // The host's half journals its own close as it goes.
        final boolean ended =
                HelperPid.endAll(
                        found,
                        context.limits().machines(GateWiring.HELPER_GRACE),
                        context.limits());
        out.println("stopped   the forward of port " + port + " of " + container);
        out.flush();
        return ended ? 0 : 70;
    }
}
