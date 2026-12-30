package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.cli.Suggests;
import org.fuin.porelo.app.model.NoAgent;
import org.fuin.porelo.app.model.RunLimit;
import org.fuin.porelo.app.model.Shown;
import org.fuin.porelo.app.model.TaskSession;
import org.fuin.porelo.app.model.TaskTarget;
import org.fuin.porelo.app.taskstate.AgentBinary;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.app.taskstate.TaskRepositories;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.core.process.PersonWait;
import org.fuin.porelo.core.process.StepLog;
import org.fuin.porelo.core.project.ContainerName;
import org.fuin.porelo.runtime.ContainerSummary;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Opens a shell inside a running task, in a session that survives leaving it.
 *
 * <p><strong>This is what an interface runs over ssh.</strong> A daemon call is one request in and
 * many events out - there is no way for a client to keep sending into an open call - so a session
 * cannot be a method. ssh is the byte pipe such a call is not, and a client that already forwards
 * the daemon socket already has an ssh connection to multiplex a second channel on. Running
 * Porelo's own verb rather than the runtime's command is what keeps the client from learning which
 * container runtime is underneath, and lets Porelo refuse before anything is exec'd.
 *
 * <p><strong>Leaving does not end it.</strong> The session is a multiplexer inside the container,
 * not a process on the channel, so closing the window leaves it running and the next attachment
 * finds it as it was, with the last {@value org.fuin.porelo.runtime.Containerfile#SCROLLBACK} lines
 * it printed. That figure is pinned in the image rather than inherited, because what re-entering
 * may claim has to be a number somebody chose. It ends with the container: {@code task stop} takes
 * it, and starting the task again brings back an empty one.
 *
 * <p><strong>No refusal by security class.</strong> The class governs egress - what resolves and
 * what leaves - and a person typing in a container is neither. An offline project is precisely the
 * one where somebody has to work by hand, because the agent reaches nothing.
 */
@Command(
        name = "attach",
        mixinStandardHelpOptions = true,
        description =
                "Opens a running task's session. Ctrl+b then d leaves it without ending it; so does closing"
                        + " the window.")
public class TaskAttachCommand implements Callable<Integer>, PoreloFactory.ContextAware, Suggests {

    @Override
    public java.util.List<String> candidates() {
        // Only the running ones: attaching to a stopped task is refused with its own message
        // pointing at resume, so offering it here would contradict that.
        return TaskCandidates.running(context);
    }

    @Override
    public String candidateLabel() {
        return "running tasks";
    }

    /** Name of the session inside the container. One per container, found again on return. */
    static final String SESSION = org.fuin.porelo.runtime.Containerfile.SESSION;

    @Parameters(
            index = "0",
            arity = "0..1",
            paramLabel = "TASK",
            description =
                    "Container name, as shown by 'porelo task list'. Default: the task started from the checkout you stand in.")
    private @org.jspecify.annotations.Nullable String container;

    @Spec private CommandSpec spec;

    /** Whether a person is at a terminal; a test says so, since it has none. */
    java.util.function.BooleanSupplier terminal = Offer::atTerminal;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    /**
     * Asks whether to start a stopped task, when there is somebody there to ask.
     *
     * <p><strong>The terminal check is not optional.</strong> This command is also how a script
     * gets into a task, and a script that finds one stopped must fail rather than wait for an
     * answer nobody will type. Without a terminal the old refusal stands, unchanged.
     *
     * <p>Yes is the default because the question only exists at all after somebody asked to attach:
     * the answer is already implied, and the prompt is there to say what it will cost.
     *
     * @param out Where the question is asked.
     * @param tty The console, or {@code null} when there is none.
     * @return {@code true} if the task should be started.
     */
    boolean offerToStart(PrintWriter out, java.io.@org.jspecify.annotations.Nullable Console tty) {
        // isTerminal() rather than a null check: since Java 22 a Console is handed out even when
        // input is a pipe, and asking a pipe a question is how a script hangs.
        if (tty == null || !tty.isTerminal()) {
            return false;
        }
        return consented(askedToStart(out, tty::readLine));
    }

    /**
     * Shows the question above and reads its answer, as one wait of the step log for this task.
     *
     * @param out Where the question is asked.
     * @param reading Reads a line; {@code null} at end of input.
     * @return The answer, or {@code null}.
     */
    @org.jspecify.annotations.Nullable
    String askedToStart(
            final PrintWriter out,
            final java.util.function.Supplier<@org.jspecify.annotations.Nullable String> reading) {
        return PersonWait.asked(
                StepLog.Name.WAIT_QUESTION,
                () -> container,
                () -> {
                    out.print(container + " is not running. Start it and attach? [Y/n] ");
                    out.flush();
                    return reading.get();
                });
    }

    /**
     * Reads the answer to the question above.
     *
     * <p>Separate from the console because {@link java.io.Console} is final and cannot be
     * constructed, so this is the only part of the prompt a test can reach - and it is the part
     * with a decision in it.
     *
     * @param answer What was typed, or {@code null} at end of input.
     * @return {@code true} if the task should be started.
     */
    static boolean consented(@org.jspecify.annotations.Nullable String answer) {
        // End of input is not consent. Ctrl-D answers nothing, and nothing is not yes.
        if (answer == null) {
            return false;
        }
        final String trimmed = answer.strip().toLowerCase(java.util.Locale.ROOT);
        return trimmed.isEmpty() || trimmed.equals("y") || trimmed.equals("yes");
    }

    /** How often a name held by no start is looked at again before that is said. */
    private static final int KEPT_LOOKS = 40;

    /** The target a name of a task means, once no start of that very task is under way. */
    private record Target(TaskTarget.Found found, boolean awaited) {}

    private TaskTarget.Found resolved(final @org.jspecify.annotations.Nullable String name) {
        return TaskTarget.resolve(
                context,
                name,
                java.nio.file.Path.of("."),
                TaskTarget.console(spec.commandLine().getOut()));
    }

    /**
     * Finds the task that is meant. Its start is looked for first: until it ends the container may
     * not exist, or not be whole.
     *
     * @param await The wait for a start.
     * @param err Where a wait is said.
     * @return The task; without a container and with the exit when a start failed, its reason said,
     *     or when the name fits starts of several projects.
     */
    private Target target(final StartAwait await, final PrintWriter err) {
        final String given = container == null || container.isBlank() ? null : container.strip();
        if (given == null) {
            return new Target(resolved(null), false);
        }
        StartAwait.Awaited start = await.ofContainer(given).orElse(null);
        if (start == null) {
            // Read before the task is looked up: a start that ends in between left its task.
            final java.util.List<StartAwait.Awaited> named = await.ofTask(given);
            final TaskTarget.Found found = resolved(given);
            if (named.isEmpty()
                    || found.container() != null
                    || found.reason() == TaskIdentities.Reason.AMBIGUOUS) {
                return new Target(found, false);
            }
            if (named.size() > 1) {
                return new Target(
                        new TaskTarget.Found(
                                null,
                                "several tasks called "
                                        + given
                                        + " are being started, in the projects "
                                        + String.join(
                                                ", ",
                                                named.stream()
                                                        .map(StartAwait.Awaited::project)
                                                        .toList())
                                        + "; name one by its container once 'porelo task list'"
                                        + " shows it",
                                TaskTarget.SEVERAL),
                        false);
            }
            start = named.getFirst();
        }
        final StartAwait.Ended ended = await.await(start, err);
        if (ended.code() != 0) {
            return new Target(new TaskTarget.Found(null, "", ended.code()), true);
        }
        return new Target(resolved(ended.container() == null ? given : ended.container()), true);
    }

    @Override
    public Integer call() {
        final StartAwait await = StartAwait.of(context);
        final Target target = target(await, spec.commandLine().getErr());
        final TaskTarget.Found found = target.found();
        if (target.awaited() && found.container() == null && found.refusal().isEmpty()) {
            // The wait said why.
            return found.code();
        }
        if (target.awaited() && found.reason() == TaskIdentities.Reason.MISSING) {
            return notUp(String.valueOf(container).strip(), spec.commandLine().getErr());
        }
        if (found.reason() == TaskIdentities.Reason.MISSING && container != null) {
            final PrintWriter err = spec.commandLine().getErr();
            if (!ContainerName.isTask(container.strip())) {
                err.println("porelo: '" + container.strip() + "' is not a task of this machine");
            } else {
                err.println(
                        "porelo: no task called "
                                + container.strip()
                                + " - "
                                + Shown.tasks(context));
            }
            Suggests.offer(err, this);
            err.flush();
            return 69;
        }
        if (found.container() == null) {
            spec.commandLine().getErr().println("porelo: " + found.refusal());
            if ((Object) this instanceof Suggests suggests) {
                Suggests.offer(spec.commandLine().getErr(), suggests);
            }
            spec.commandLine().getErr().flush();
            return found.code();
        }
        container = found.container();

        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();

        if (!ContainerName.isTask(container)) {
            err.println("porelo: '" + container + "' is not a task of this machine");
            Suggests.offer(err, this);
            err.flush();
            return 69;
        }
        final java.util.Optional<StartAwait.Awaited> begun = await.ofContainer(container);
        if (begun.isPresent()) {
            final StartAwait.Ended ended = await.await(begun.get(), err);
            if (ended.code() != 0) {
                return ended.code();
            }
        }
        final boolean running = runs(context, container);
        if (!running && (target.awaited() || begun.isPresent())) {
            // Its start was this one's to wait for: no second one is offered.
            return notUp(container, err);
        }
        if (!running) {
            // Named as the two different things it can be. "Not running" sends somebody to starting
            // it again; "no such task" sends them to 'task list'.
            final boolean known =
                    context.containers().poreloTasks().stream()
                            .anyMatch(task -> task.name().equals(container));
            if (!known) {
                err.println("porelo: no task called " + container + " - " + Shown.tasks(context));
                // A name that is not there is exactly when the ones that are, are worth showing.
                Suggests.offer(err, this);
                err.flush();
                return 69;
            }
            // Somebody who typed 'attach' has said what they want, and being told to run 'resume'
            // and then 'attach' is being told to say it twice. The same argument the tmux command
            // one level down already makes for itself: attach-or-create is one operation, so coming
            // back is not a second code path exercised less often.
            if (!offerToStart(out, System.console())) {
                err.println(
                        "porelo: "
                                + container
                                + " is not running - 'porelo task start'"
                                + " in its project brings it back with the workspace it has");
                err.flush();
                return 69;
            }
            // Not free, and not silent: this starts the gate, the credential broker and the
            // clearance watcher, and re-applies the egress ruleset. The resume renders what it did,
            // including whether the image has been rebuilt since.
            final int resumed = TaskResumeCommand.resume(context, container, out, err, null);
            if (resumed != 0) {
                return resumed;
            }
        }

        // The session runs on this terminal as a child process this waits for: what is on the far
        // end of the ssh channel has to be the terminal itself. A task this brought back had its
        // network block shown by the resume, moments ago.
        return goInto(context, container, null, terminal.getAsBoolean(), !running, out, err);
    }

    /**
     * Goes into a running task, as {@code attach} does and {@code start} does at a terminal.
     *
     * @param context The machine.
     * @param container The running task.
     * @param terminal Whether a person is at a terminal.
     * @param out Where to report.
     * @param err Where a terminal restore failure is reported.
     * @return The session's exit code.
     */
    static int goInto(
            final PoreloContext context,
            final String container,
            final boolean terminal,
            final PrintWriter out,
            final PrintWriter err) {
        return goInto(context, container, null, terminal, out, err);
    }

    /**
     * Goes into a running task, its prompt naming the task where a session has to be made anew.
     *
     * @param context The machine.
     * @param container The running task.
     * @param label What the prompt of a session made anew names, or {@code null} for the shell's
     *     own.
     * @param terminal Whether a person is at a terminal.
     * @param out Where to report.
     * @param err Where a terminal restore failure is reported.
     * @return The session's exit code.
     */
    static int goInto(
            final PoreloContext context,
            final String container,
            final @org.jspecify.annotations.Nullable String label,
            final boolean terminal,
            final PrintWriter out,
            final PrintWriter err) {
        return goInto(context, container, label, terminal, false, out, err);
    }

    /**
     * Goes into a running task, as {@link #goInto(PoreloContext, String, String, boolean,
     * PrintWriter, PrintWriter)} does.
     *
     * @param context The machine.
     * @param container The running task.
     * @param label What the prompt of a session made anew names, or {@code null}.
     * @param terminal Whether a person is at a terminal.
     * @param shown Whether its network block was shown to hold just now, by the resume that brought
     *     it back; otherwise an agent's session made anew is preceded by the probe.
     * @param out Where to report.
     * @param err Where a terminal restore failure is reported.
     * @return The session's exit code.
     */
    static int goInto(
            final PoreloContext context,
            final String container,
            final @org.jspecify.annotations.Nullable String label,
            final boolean terminal,
            final boolean shown,
            final PrintWriter out,
            final PrintWriter err) {
        final StartAwait await = StartAwait.of(context);
        try {
            // Before its agent works again: how its last run ended could not be told any more.
            RunSettling.of(context).keepIfEnded(container);
        } catch (java.io.IOException ex) {
            err.println("porelo: " + TaskStopper.unwritten(container, ex));
            err.flush();
        } catch (TaskReservations.ContainerNameTaken ex) {
            // A start has it, which keeps it itself.
        }
        try {
            // Somebody is in it: an earlier run's late clean-up would end this session.
            RunLimit.goneInto(context.paths().tasks().containerState(container));
        } catch (java.io.IOException ex) {
            err.println(
                    "porelo: "
                            + container
                            + " is still to be cleaned up after its run, and that could not be"
                            + " taken back: "
                            + ex.getMessage());
            err.flush();
            return 70;
        }
        // An agent task whose session is gone starts its agent again, continuing where it can;
        // otherwise the session that is there, or a shell.
        final String agent;
        try {
            agent =
                    NoAgent.recorded(context, container)
                            ? null
                            : new TaskSession(context).attachedAgent(container, out);
        } catch (TaskSession.OnlyShell shell) {
            return onlyShell(context, container, shell, terminal, out, err);
        } catch (AgentBinary.Refusal refusal) {
            err.println("porelo: " + refusal.refused().said());
            err.flush();
            return 70;
        } catch (TaskSession.EffortRefusal refusal) {
            err.println("porelo: " + refusal.said());
            err.flush();
            return 64;
        }
        if (agent != null && !shown) {
            // An agent's session made anew: as at a start, only once the block is shown to hold.
            final int refused = blockShown(context, await, container, err);
            if (refused != 0) {
                return refused;
            }
        }
        if (agent != null) {
            AttendedSessionStart.agentBegins(context, container, err);
        }
        if (!sessionStands(context, container, "/bin/bash", agent, label)) {
            return ended(container, err);
        }
        // A task whose start chose to stop on exit gets a session whose shell says when it returns,
        // as its first one did; a bare one never says so and would leave the task running.
        final int left =
                agent != null || label != null || stopsOnExit(context, container)
                        ? TerminalAttach.run(
                                context,
                                TaskRunner.of(context)
                                        .attachCommand(container, "/bin/bash", agent, label),
                                terminal,
                                out,
                                err)
                        : TerminalAttach.run(
                                context,
                                context.sessions().open(container, null, java.util.List.of()),
                                terminal,
                                out,
                                err);
        return leftSession(context, container, left, out, err);
    }

    private static boolean runs(final PoreloContext context, final String container) {
        return context.containers().poreloTasks().stream()
                .filter(task -> task.name().equals(container))
                .anyMatch(ContainerSummary::running);
    }

    /** Says that a start that was waited for left no running task. */
    private static int notUp(final String name, final PrintWriter err) {
        err.println(
                "porelo: the start of "
                        + name
                        + " has ended and it is not running; 'porelo task list' shows what there"
                        + " is");
        err.flush();
        return StartAwait.NOT_UP;
    }

    /**
     * Waits for a start of the task that is under way.
     *
     * @return 0 when there is none, or once it ended and the task runs; otherwise the exit to end
     *     with, the reason said.
     */
    private static int awaited(
            final PoreloContext context,
            final StartAwait await,
            final String container,
            final PrintWriter err) {
        final java.util.Optional<StartAwait.Awaited> start = await.ofContainer(container);
        if (start.isEmpty()) {
            return 0;
        }
        final StartAwait.Ended ended = await.await(start.get(), err);
        if (ended.code() != 0) {
            return ended.code();
        }
        return runs(context, container) ? 0 : notUp(container, err);
    }

    /**
     * Shows that the task's network block holds before an agent's session is made anew in it. A
     * start that took the task's name just before is waited for, and the block then looked at
     * again.
     *
     * @return 0 when it holds, otherwise the exit to end with, the reason said.
     */
    private static int blockShown(
            final PoreloContext context,
            final StartAwait await,
            final String container,
            final PrintWriter err) {
        int looks = 0;
        while (true) {
            final TaskResumer.SessionRefusal refused;
            try {
                refused = new TaskResumer(context).sessionRefused(container);
            } catch (final TaskReservations.ContainerNameTaken ex) {
                final boolean held = await.ofContainer(container).isPresent();
                // One that let go since is no longer seen, and what keeps the task's helpers holds
                // its name for a moment: looked at again, never for ever.
                if (!held
                        && (++looks > KEPT_LOOKS
                                || !ex.project.equals(ex.ownerProject)
                                || !ex.task.equals(ex.ownerTask))) {
                    throw ex;
                }
                if (!held && !await.paused()) {
                    return TaskRunCommand.INTERRUPTED;
                }
                final int waited = awaited(context, await, container, err);
                if (waited != 0) {
                    return waited;
                }
                continue;
            }
            if (refused == null) {
                return 0;
            }
            refused.lines().forEach(line -> err.println("porelo: " + line));
            err.println("porelo: " + refused.task().of(container));
            err.flush();
            return StartRefusal.NETWORK_BLOCK_OPEN.exitCode();
        }
    }

    /**
     * Starts the session of a task that ends by itself, with no terminal, under the lock its last
     * check and its stop take: the attach that follows joins it, and only that waits for the
     * person. Every other task's session is left to the attach itself.
     *
     * @param context The machine.
     * @param container The task.
     * @param shell The shell the session leaves behind.
     * @param agent What starts its agent, or {@code null} for the shell alone.
     * @param label What its prompt names, or {@code null}.
     * @return {@code false} when the task ended meanwhile, so there is nothing to go into.
     */
    static boolean sessionStands(
            final PoreloContext context,
            final String container,
            final String shell,
            final @org.jspecify.annotations.Nullable String agent,
            final @org.jspecify.annotations.Nullable String label) {
        if (SettledWatch.choiceOf(context, container) == null) {
            return true;
        }
        try {
            return new TaskSession(context)
                    .holding(
                            container,
                            () ->
                                    context.sessions().state(container)
                                                    != org.fuin.porelo.runtime.container
                                                            .SessionState.GONE
                                            || context.sessions()
                                                            .start(container, shell, agent, label)
                                                    == 0);
        } catch (java.io.UncheckedIOException ex) {
            // Its state went with it.
            return false;
        }
    }

    /**
     * Gives a person a shell of their own beside the task's session, which stays free for its
     * agent: the next attach starts it there. Leaving the shell ends nothing of the task.
     *
     * @param context The machine.
     * @param container The running task.
     * @param why Why no agent is started, which is said.
     * @param terminal Whether a person is at a terminal.
     * @param out Where to report.
     * @param err Where the reason is said.
     * @return The shell's exit code.
     */
    static int onlyShell(
            final PoreloContext context,
            final String container,
            final TaskSession.OnlyShell why,
            final boolean terminal,
            final PrintWriter out,
            final PrintWriter err) {
        err.println("porelo: " + why.said());
        err.flush();
        return TerminalAttach.run(
                context,
                TaskRunner.of(context).attachCommand(container, "/bin/bash"),
                terminal,
                out,
                err);
    }

    /** Says that a task ended by itself just before somebody went into it. */
    static int ended(final String container, final PrintWriter err) {
        err.println(
                "porelo: "
                        + container
                        + " has no session to go into: it may just have ended by itself, as its"
                        + " start asked; look with 'porelo task list'");
        err.flush();
        return 69;
    }

    /**
     * Stops and keeps a task whose start chose to stop on exit, or that only reads repositories,
     * once its session ends. A detach or interrupt leaves it running.
     *
     * <p>Only when the session's own shell said it ended and no window of it lives: a container
     * that cannot be asked has not said so, and a second window keeps the session, so both are kept
     * running, as a detach is. Kept for its Result: removed here, a discussion's idea went with it;
     * left running, it held its project's trees with nobody watching.
     *
     * @param context The machine.
     * @param container The task gone into.
     * @param code The session's exit code.
     * @param out Where the stop is said.
     * @param err Where what survived it is said.
     * @return The session's code, or 70 when a session that ended well left the task running.
     */
    static int leftSession(
            final PoreloContext context,
            final String container,
            final int code,
            final PrintWriter out,
            final PrintWriter err) {
        final boolean chosen = stopsOnExit(context, container);
        if (chosen && code >= 128) {
            final org.fuin.porelo.wire.TaskProfile profile =
                    org.fuin.porelo.wire.TaskProfile.readFrom(
                            context.paths().tasks().containerState(container));
            // An agent is named only for an agent session, never for a shell.
            interrupted(
                    out,
                    profile == null || profile.mode() != org.fuin.porelo.wire.TaskMode.AGENT
                            ? null
                            : profile.agent(),
                    code,
                    container);
            out.flush();
            return code;
        }
        if ((!chosen && !new TaskRepositories(context.paths(), container).exists())
                || (chosen && (code >= 128 || Thread.currentThread().isInterrupted()))
                || !TaskRunner.of(context).sessionEnded(container)) {
            return code;
        }
        if (SettledWatch.choiceOf(context, container) != null) {
            // What it holds may still wait for a person or for the forge: the daemon ends it.
            out.println(
                    "session   ended - porelod ends "
                            + container
                            + " once nothing of it is held or waiting");
            out.flush();
            return code;
        }
        final TaskControl.Stopped stopped = new TaskControl(context).stop(container);
        for (final String alive : stopped.surviving()) {
            err.println("porelo: still running: " + alive);
        }
        err.flush();
        if (!stopped.clean()) {
            err.println(
                    "porelo: "
                            + container
                            + " was not stopped ("
                            + stopped.outcome()
                            + "); stop it with 'porelo task stop "
                            + container
                            + "'");
            err.flush();
            return code == 0 ? 70 : code;
        }
        out.println(
                chosen
                        ? "session   ended"
                        : "kept      " + container + " - it only read, and is stopped");
        if (chosen) {
            out.println("stopped   " + container + " - its workspace is kept");
        }
        out.println("          remove it with 'porelo task remove " + container + "'");
        out.flush();
        return code;
    }

    /**
     * Says that a signal ended the session and the task is still running, which is not a detach:
     * nobody signalled the agent in a detach.
     *
     * @param out Where it is said.
     * @param agent The agent's name, or {@code null} for a session with none.
     * @param code The exit code, 128 or more.
     * @param container The task.
     */
    static void interrupted(
            final PrintWriter out,
            final @org.jspecify.annotations.Nullable String agent,
            final int code,
            final String container) {
        out.println(
                "interrupted  "
                        + (agent == null ? "the session" : agent)
                        + " was interrupted (exit "
                        + code
                        + "); "
                        + container
                        + " is still running");
        out.println("          come back with 'porelo task attach " + container + "'");
        out.println("          stop it with 'porelo task stop " + container + "'");
    }

    /** Whether this task's start chose to stop it on a normal session end. */
    static boolean stopsOnExit(final PoreloContext context, final String container) {
        final org.fuin.porelo.wire.TaskProfile profile =
                org.fuin.porelo.wire.TaskProfile.readFrom(
                        context.paths().tasks().containerState(container));
        return profile != null && profile.stopOnExit();
    }
}
