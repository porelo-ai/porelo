package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import java.nio.file.Path;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.RunLimit;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.TaskSession;
import org.fuin.porelo.app.taskstate.MemoryEnding;
import org.fuin.porelo.app.taskstate.TaskResult;
import org.jspecify.annotations.Nullable;

/**
 * Settles an agent's run once it ran or its waiter is gone: ends it at its time limit, closes the
 * limit, and keeps what the run leaves - its session and the file it hands back. It also says what
 * a run's tool calls are masked by.
 */
final class AgentRunSettling {

    private final PoreloContext context;

    private final java.util.function.Supplier<InstalledAgents> installedAgents;

    private final AgentRunPorts ports;

    /**
     * Constructor.
     *
     * @param context The machine.
     * @param installedAgents Where the installed agents come from; each answer is the caller's to
     *     close.
     * @param ports What the settling asks of the launch it belongs to.
     */
    AgentRunSettling(
            final PoreloContext context,
            final java.util.function.Supplier<InstalledAgents> installedAgents,
            final AgentRunPorts ports) {
        this.context = context;
        this.installedAgents = installedAgents;
        this.ports = ports;
    }

    /**
     * Ends a run whose time limit passed as a stop ends a task: only the podman exec client was
     * ended, and the agent in the container went on, unbounded and unrecorded. The end is recorded
     * first, so a fleet view never sees the task stopped without knowing why, and only by the stop
     * that stops it running: a task somebody stopped just before was stopped by them, not by its
     * limit.
     *
     * @param context The machine.
     * @param container The task.
     * @param minutes The limit that passed.
     * @param notices Where a failure is said, and what the stop left running.
     * @return Whether the stop went through: a task stopped, with nothing of it left running.
     */
    public static boolean endAtLimit(
            PoreloContext context, String container, int minutes, StartNotices notices) {
        try {
            final TaskControl.Stopped stopped =
                    new TaskControl(context)
                            .stopRunning(
                                    container,
                                    () -> recordEndAtLimit(context, container, minutes, notices));
            return TaskLaunch.reportStop(stopped, notices)
                    && stopped.outcome() == TaskControl.Outcome.STOPPED;
        } catch (RuntimeException ex) {
            TaskLaunch.warn(
                    notices,
                    StartLines.PREFIX
                            + "the task could not be stopped at its time limit, and its agent may"
                            + " still run: "
                            + ex.getMessage());
            return false;
        }
    }

    void settleLimit(
            String container,
            String run,
            boolean settled,
            int code,
            boolean answered,
            StartNotices notices) {
        final java.nio.file.Path state = context.paths().tasks().containerState(container);
        // A stop at the limit that went through closed it; what it left behind is cleaned up too.
        final boolean stoppedAtLimit =
                !settled
                        && !ports.leftOpen()
                        && code == TaskLaunch.TIMED_OUT
                        && RunLimit.endedRun(state, run);
        if (!settled && !stoppedAtLimit) {
            RunLimit.released(state, run);
            return;
        }
        try {
            if (!ports.reads(container)) {
                RunLimit.closed(state, run);
                return;
            }
            // Its clean-up comes once the run was shown, or is left to what settles a run.
            RunLimit.closing(state, run, code);
            if (answered && !ports.leftOpen()) {
                ports.uncleaned(run);
            } else {
                RunLimit.released(state, run);
            }
        } catch (java.io.IOException ex) {
            RunLimit.released(state, run);
            TaskLaunch.warn(
                    notices,
                    StartLines.PREFIX
                            + "could not close this run's time limit: "
                            + ex.getMessage());
        }
    }

    /**
     * Keeps which memory bound ended a run, before anything reads how it ended.
     *
     * @param gone Whether the whole task ended with it, so that its code says nothing.
     */
    void keepMemoryEnd(
            final MemoryEnding memory,
            final String container,
            final String run,
            final int code,
            final boolean gone,
            final StartNotices notices) {
        try {
            if (gone) {
                memory.taskGone(container, run, null);
            } else {
                memory.runEnded(container, run, code, null);
            }
        } catch (java.io.IOException ex) {
            TaskLaunch.warn(
                    notices,
                    StartLines.PREFIX
                            + "could not record that memory ended this run: "
                            + ex.getMessage());
        }
    }

    private static void recordEndAtLimit(
            PoreloContext context, String container, int minutes, StartNotices notices) {
        try {
            RunLimit.ended(
                    context.paths().tasks().containerState(container),
                    minutes,
                    java.time.Instant.now());
        } catch (java.io.IOException | RuntimeException ex) {
            TaskLaunch.warn(
                    notices,
                    StartLines.PREFIX
                            + "could not record the end at its time limit: "
                            + ex.getMessage());
        }
    }

    static void recordClient(Path state, String run, ProcessHandle client, StartNotices notices) {
        try {
            RunLimit.client(state, run, RunLimit.Waiter.of(client));
        } catch (java.io.IOException ex) {
            TaskLaunch.warn(
                    notices,
                    StartLines.PREFIX + "could not record this run's client: " + ex.getMessage());
        }
    }

    /** Keeps what a run that ended leaves: its session, and the file it hands back. */
    void keepOutcome(
            String container,
            org.fuin.porelo.agent.api.AgentDefinition definition,
            StartNotices notices) {
        final Path log = context.paths().tasks().containerState(container).resolve("task.log");
        // Whatever the run named, even one that was killed: the transcript up to there is worth
        // going on from.
        final org.fuin.porelo.agent.api.SessionIds ids = definition.sessionIds();
        if (ids != null && definition.supportsResume()) {
            TaskSession.fromRun(log, ids)
                    .ifPresent(id -> new TaskSession(context).record(container, id));
        }
        takeResult(container, notices);
    }

    /**
     * Takes the file a run hands back. The run is the task's end as far as it goes: its file is
     * taken now, before whatever follows removes the container.
     */
    private void takeResult(String container, StartNotices notices) {
        try {
            final String unusable = new TaskResult(context.paths()).takeAtEnd(container);
            if (unusable != null) {
                TaskLaunch.warn(notices, StartLines.PREFIX + unusable);
            }
        } catch (java.io.IOException ex) {
            TaskLaunch.warn(
                    notices,
                    StartLines.PREFIX
                            + "the file this task hands back could not be kept: "
                            + ex.getMessage());
        }
    }

    /**
     * Asks an agent for its definition.
     *
     * @param agent Its name, or {@code null}.
     * @param err Where a failure is reported.
     * @return The definition, or {@code null}.
     */
    org.fuin.porelo.agent.api.@Nullable AgentDefinition definitionOf(
            @Nullable String agent, PrintWriter err) {
        if (agent != null) {
            try (org.fuin.porelo.agent.api.InstalledAgents agents = installedAgents.get()) {
                return agents.find(agent).map(InstalledAgent::definition).orElse(null);
            } catch (RuntimeException ex) {
                TaskLaunch.warn(
                        new PrintedNotices(err, err),
                        StartLines.PREFIX
                                + "the run's session could not be read: "
                                + ex.getMessage());
            }
        }
        return null;
    }

    /**
     * Keeps what a run leaves whose waiter is gone, as the wait for it would have.
     *
     * @param container The task.
     * @param definition Its agent's, or {@code null}.
     * @param err Where a failure is reported.
     */
    void settledOutcome(
            String container,
            org.fuin.porelo.agent.api.@Nullable AgentDefinition definition,
            PrintWriter err) {
        final StartNotices notices = new PrintedNotices(err, err);
        if (definition == null) {
            takeResult(container, notices);
        } else {
            keepOutcome(container, definition, notices);
        }
    }

    /**
     * Ends a run whose waiter is gone as {@link AgentRunPorts#promptEnded} ends one that was waited
     * on.
     *
     * @param container The task.
     * @param code The run's exit code.
     * @param out Where the removal is said.
     * @param err Where what survived it is said.
     * @return Whether its clean-up went through, or none was to do.
     */
    boolean settledRunEnded(
            final String container, final int code, final PrintWriter out, final PrintWriter err) {
        // Its start handed it over long ago.
        ports.handOver();
        ports.promptEnded(container, code, new PrintedNotices(out, err));
        return !ports.cleanUpFailed();
    }

    /**
     * Returns the values a task was started with, as its record keeps them: a later run in the same
     * container is not given them again, and its command lines may hold them.
     *
     * @param paths Where the task's record is.
     * @param container The task.
     * @return The values; empty when the record holds none.
     */
    public static java.util.List<String> startValues(PoreloPaths paths, String container) {
        return TaskInventory.parametersGiven(paths.tasks().containerState(container))
                .values()
                .stream()
                .flatMap(given -> given.values().stream())
                .toList();
    }

    /**
     * Returns how this task's tool calls are masked: by every value of the vault this machine
     * holds, every value the run was given, every value the task was started with and the token of
     * its package repositories, which a later run in the same container is not given again; a vault
     * that cannot be read masks every command line whole, since its values cannot be looked for.
     *
     * @param container The task.
     * @param environment What the run was given.
     * @return The mask.
     */
    CommandMask commandMask(String container, java.util.Map<String, String> environment) {
        final org.fuin.porelo.vault.VaultFile vault = context.vault();
        final java.util.List<String> values = new java.util.ArrayList<>(environment.values());
        values.addAll(AgentRunSettling.startValues(context.paths(), container));
        // In the task's files and environment since its start, and in no later run's own values.
        final String repositories =
                org.fuin.porelo.app.model.TaskSecrets.fromRuntime(
                                context.paths().tasks().containerState(container))
                        .repositories();
        if (repositories != null) {
            values.add(repositories);
        }
        if (!vault.exists()) {
            return new CommandMask(values);
        }
        final java.util.Optional<org.fuin.porelo.vault.VaultFile.Opener> opener = context.opener();
        if (opener.isEmpty()) {
            return CommandMask.whole();
        }
        try {
            vault.read(opener.get()).values().forEach(entry -> values.add(entry.value()));
        } catch (org.fuin.porelo.vault.VaultException ex) {
            return CommandMask.whole();
        }
        return new CommandMask(values);
    }
}
