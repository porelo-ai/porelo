package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import org.fuin.porelo.app.account.PoreloBinary;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.runtime.container.RunAnswer;
import org.fuin.porelo.shield.TaskEntry;

/**
 * The watcher that asks about a connection the firewall dropped.
 *
 * <p>Split out of {@code TaskRunCommand} with the other wirings. It is one method, and it is here
 * rather than beside the credential broker because it belongs to a different question: the broker
 * decides what a task may *hold*, this decides what a task may *reach* once it is already running.
 */
public final class ClearanceWiring {

    private final PoreloContext context;

    private final CredentialWiring.Recorder recorder;

    private final String task;

    private final String mode;

    private final HelperStarts.Starter starter;

    /**
     * Constructor with what the run decided.
     *
     * @param context Where podman and the paths come from.
     * @param recorder Where the watcher is recorded, so a resumed task starts it again.
     * @param task Task name, shown in the prompt.
     * @param mode Value of {@code --clearance}: ask, allow, deny or off.
     * @param starter Starts each helper; a start that may be interrupted gives its own.
     */
    ClearanceWiring(
            PoreloContext context,
            CredentialWiring.Recorder recorder,
            String task,
            String mode,
            HelperStarts.Starter starter) {
        this.starter = starter;
        this.context = context;
        this.recorder = recorder;
        this.task = task;
        this.mode = mode;
    }

    /**
     * Starts the clearance watcher for this container, following the events the reader hook is
     * already writing.
     *
     * <p>Detached on purpose. This process either replaces itself with a shell or returns when the
     * agent finishes, and in both cases the watcher has to outlive it - a blocked connection during
     * an interactive session needs a prompt just as much as one during a headless run. The watcher
     * writes a pid file, and the supervisor hook reaps it at poststop.
     */
    /**
     * Returns the command that runs a watcher for one task.
     *
     * <p>One place, because enforcement can also be changed on a task that is already running - and
     * a watcher started by that path with different arguments would behave differently from one
     * started at the beginning, in a way nothing would report.
     *
     * @param context The machine.
     * @param project Project name, which is what a prompt shows.
     * @param task Task name, likewise.
     * @param run The container's run, whose network namespace the watcher enters.
     * @param container The container.
     * @param mode prompt, allow or deny. Never "off" - that is the absence of a watcher.
     * @return Command and arguments.
     */
    public static java.util.List<String> watcherCommand(
            PoreloContext context,
            String project,
            String task,
            TaskEntry run,
            String container,
            String mode) {

        final java.nio.file.Path state = context.paths().tasks().containerState(container);
        final java.util.List<String> command =
                new java.util.ArrayList<>(
                        java.util.List.of(
                                PoreloBinary.path(),
                                "shield",
                                "watch",
                                // What the prompt shows. A container name carries a pid and
                                // identifies nothing an operator recognizes; project and task are
                                // what they chose.
                                "--project",
                                project,
                                "--task",
                                task));
        // The run the watcher follows, read back with --container: its reader enters it, its end
        // is that run's, and the firewall is changed through that run alone.
        command.addAll(run.option(TaskEntry.PID));
        command.addAll(run.option(TaskEntry.PID_STARTED));
        command.addAll(
                java.util.List.of(
                        "--container",
                        container,
                        "--events",
                        state.resolve(org.fuin.porelo.wire.ReaderEvents.FILE).toString(),
                        "--socket",
                        state.resolve("clearance.sock").toString(),
                        // Outside the state directory on purpose: this one has to survive
                        // the task it records, and a resumed watcher reads it back so
                        // nothing is asked twice.
                        "--journal",
                        context.paths().tasks().clearanceJournal(container).toString(),
                        "--pid-file",
                        state.resolve("watcher.pid").toString()));
        final java.nio.file.Path host = state.resolve(TaskRunner.HOST_ADDRESS_FILE);
        try {
            if (java.nio.file.Files.isRegularFile(host)) {
                command.add("--host-address");
                command.add(
                        java.nio.file.Files.readString(
                                        host, java.nio.charset.StandardCharsets.UTF_8)
                                .strip());
            }
        } catch (java.io.IOException ex) {
            // Every IPv4 link-local address, pasta's host among them, is still never asked about.
        }
        switch (mode) {
            case "allow" -> command.add("--allow-all");
            case "deny" -> command.add("--deny-all");
            default -> {}
        }
        return java.util.List.copyOf(command);
    }

    boolean startClearance(
            TaskRunner runner,
            Project project,
            String container,
            PrintWriter out,
            PrintWriter err) {

        if ("off".equals(mode)) {
            return true;
        }

        // The watcher edits the container's live nftables set, which means entering its network
        // namespace, which means knowing its pid. Starting one without it produces a watcher that
        // reaches a verdict and cannot act on it - which reads exactly like a working watcher.
        final org.fuin.porelo.runtime.container.TaskProcesses processes =
                context.processes().orElse(null);
        if (processes == null) {
            // Refused before anything is asked or written: a runtime that tells no process of its
            // tasks gives no namespace to enter.
            err.println(
                    "porelo: no clearance watcher was started, since "
                            + org.fuin.porelo.app.base.RuntimeRole.PROCESSES.refusal(
                                    "a clearance watcher"));
            err.flush();
            return false;
        }
        final java.util.Optional<TaskEntry> process;
        try {
            process = TaskEntry.current(context.containers(), processes, container);
        } catch (final org.fuin.porelo.runtime.RuntimeUnreachable ex) {
            // Refused, not gone on without a watcher: the container may well run, and a start that
            // went on would leave it guarded by a watcher that is not there.
            err.println(
                    "porelo: no clearance watcher was started, since "
                            + TaskControl.UNASKED
                            + ": "
                            + ex.getMessage());
            err.flush();
            return false;
        }
        if (process.isEmpty()) {
            // Said, not failed: a container that started has a process, and one without any is
            // a start that fails where its container is asked for it, not here.
            err.println(
                    "porelo: the container reports no process, so no clearance watcher"
                            + " was started; blocked connections will stay blocked");
            err.flush();
            return true;
        }

        final java.nio.file.Path state = context.paths().tasks().containerState(container);
        final java.util.List<String> command =
                watcherCommand(context, project.name(), task, process.get(), container, mode);
        try {
            // Under the lock a change of a running task's mode holds, so a start and a change
            // never stop or record each other's watcher. Inside the state directory only.
            final boolean started =
                    org.fuin.porelo.app.account.FileLocks.holdingInside(
                            state.resolve(LOCK),
                            () -> {
                                if (process.get().ask() != RunAnswer.RUNS) {
                                    return Boolean.FALSE;
                                }
                                startWatcher(
                                        context,
                                        container,
                                        command,
                                        starter,
                                        // The start that fails may take the log with it.
                                        (what, log) ->
                                                HelperLogEnd.after(
                                                        what,
                                                        log,
                                                        CredentialWiring.openVaultValues(context)));
                                // The container pid in here belongs to this run; a resume
                                // replaces it with the new one.
                                recorder.record(
                                        "watcher", command, java.util.Map.of(), TaskHelpers.AFTER);
                                return Boolean.TRUE;
                            });
            if (!started) {
                err.println(
                        "porelo: the container's process is no longer the task's; no clearance"
                                + " watcher was started");
                err.flush();
                return false;
            }
            out.println("clearance " + mode + ", log at " + state.resolve("clearance.log"));
            out.flush();
            return true;
        } catch (java.io.IOException ex) {
            // A helper the task was started with that is not there fails the start, as the gate
            // and the broker do; '--clearance off' is the start that asks for none.
            err.println("porelo: could not start the clearance watcher: " + ex.getMessage());
            err.flush();
            return false;
        }
    }

    /** The lock in a task's state directory that orders a start and every change of its mode. */
    static final String LOCK = "clearance.lock";

    /**
     * Starts one watcher of a running task and waits for its socket and verified pid record. A
     * failed start ends the process by its own handle, including when it never recorded its pid,
     * and names the log, which stays with the task.
     *
     * @return The watcher, as its own pid record names and verifies it.
     * @throws java.io.IOException It could not be started, or did not come up.
     */
    static ProcessHandle startWatcher(
            PoreloContext context, String container, java.util.List<String> command)
            throws java.io.IOException {
        return startWatcher(
                context,
                container,
                command,
                ProcessBuilder::start,
                (what, log) -> what + "; see " + log);
    }

    private static ProcessHandle startWatcher(
            PoreloContext context,
            String container,
            java.util.List<String> command,
            HelperStarts.Starter starter,
            java.util.function.BiFunction<String, java.nio.file.Path, String> why)
            throws java.io.IOException {
        final java.nio.file.Path state = context.paths().tasks().containerState(container);
        // Neither marker from a previous watcher says the new one came up.
        java.nio.file.Files.deleteIfExists(state.resolve("clearance.sock"));
        java.nio.file.Files.deleteIfExists(state.resolve("watcher.pid"));
        new org.fuin.porelo.app.taskstate.HelperEndings(state).replaced("watcher");
        final Process watcher =
                starter.start(
                        HelperStarts.traced(
                                "watcher",
                                new ProcessBuilder(
                                                org.fuin.porelo.core.process.HelperScope.command(
                                                        container, "watcher", command))
                                        .redirectErrorStream(true)
                                        .redirectOutput(
                                                RunLog.into(state.resolve("clearance.log")))));
        // A connection made before it listens is dropped without the watcher seeing it. Its pid
        // record also has to be there before anything that cleans up by pid files can find it.
        final org.fuin.porelo.wire.LimitFactors limits = context.limits();
        final long recorded =
                org.fuin.porelo.wire.HelperPid.deadline(
                        limits.machines(GateWiring.HELPER_PATIENCE));
        final java.util.Optional<ProcessHandle> up =
                listening(
                                state.resolve("clearance.sock"),
                                limits.machines(WATCHER_PATIENCE),
                                limits.polling(LOOK),
                                watcher::isAlive)
                        ? org.fuin.porelo.wire.HelperPid.await(
                                state.resolve("watcher.pid"), recorded, limits)
                        : java.util.Optional.empty();
        if (up.isEmpty()) {
            final boolean ended =
                    org.fuin.porelo.wire.HelperPid.end(
                            watcher.toHandle(), limits.machines(GateWiring.HELPER_GRACE), limits);
            throw new java.io.IOException(
                    why.apply(
                            "the clearance watcher did not come up"
                                    + (ended ? "" : " and did not end"),
                            state.resolve("clearance.log")));
        }
        return up.get();
    }

    /** How long a start waits for its watcher to listen. */
    static final java.time.Duration WATCHER_PATIENCE = java.time.Duration.ofSeconds(10);

    /** How often that wait looks for the socket. */
    static final java.time.Duration LOOK = java.time.Duration.ofMillis(50);

    /**
     * Waits until a socket is there, the process that would make it has exited, or the patience
     * runs out.
     *
     * @param socket The socket.
     * @param patience How long to wait.
     * @param look How often to look.
     * @param alive Whether the process that makes it still runs.
     * @return {@code true} once it exists.
     */
    static boolean listening(
            java.nio.file.Path socket,
            java.time.Duration patience,
            java.time.Duration look,
            java.util.function.BooleanSupplier alive) {
        final long until = System.nanoTime() + patience.toNanos();
        while (!java.nio.file.Files.exists(socket)) {
            if (System.nanoTime() > until || !alive.getAsBoolean()) {
                return false;
            }
            try {
                Thread.sleep(look);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }
}
