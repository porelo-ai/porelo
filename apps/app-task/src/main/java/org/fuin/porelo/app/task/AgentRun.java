package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import java.nio.file.Path;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.base.AgentBinary;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.app.base.TaskDone;
import org.fuin.porelo.app.base.TaskResult;
import org.fuin.porelo.app.base.TaskRunner;
import org.fuin.porelo.app.messaging.AgentWake;
import org.fuin.porelo.app.model.NoAgent;
import org.fuin.porelo.app.model.RunLimit;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.TaskSession;
import org.jspecify.annotations.Nullable;

/**
 * The agent's run in a task that is started or exists already: it is begun, followed and ended at
 * its time limit here, and what it leaves is kept. One per launch; what the launch settled and what
 * stays with it is reached through {@link AgentRunPorts}, read and written live, never copied.
 */
final class AgentRun {

    private final PoreloContext context;

    private final java.util.function.Supplier<InstalledAgents> installedAgents;

    private final AgentRunPorts ports;

    private java.util.function.@Nullable Consumer<String> runLines;

    private @Nullable RunResult runResult;

    private boolean runBegun;

    private long runLinesDropped;

    /**
     * Constructor.
     *
     * @param context The machine.
     * @param installedAgents Where the installed agents come from; each answer is the caller's to
     *     close.
     * @param ports What the run asks of the launch it belongs to.
     */
    AgentRun(
            final PoreloContext context,
            final java.util.function.Supplier<InstalledAgents> installedAgents,
            final AgentRunPorts ports) {
        this.context = context;
        this.installedAgents = installedAgents;
        this.ports = ports;
    }

    /**
     * Runs the agent against the prompt this task was started with.
     *
     * <p>In the launch rather than in the CLI, because a task started over the socket is as
     * unattended as one started at a terminal and has to do the same thing. What stays in the CLI
     * is the rendering: the agent formats its own log for a person, and a socket has no person on
     * the far end - only the file, which {@code Tail} already serves.
     *
     * @param runner Runs the container.
     * @param selected The agent, or {@code null} when none is installed.
     * @param container Container name.
     * @param environment What the container was given, so the agent runs with the same.
     * @param notices Where what the run says goes, and how it ended.
     * @return {@link StartResult.Started} with the agent's own exit code, or why it did not run.
     */
    public StartResult runAgent(
            TaskRunner runner,
            @Nullable InstalledAgent selected,
            String container,
            java.util.Map<String, String> environment,
            StartNotices notices) {
        return runAgentOnly(runner, selected, container, environment, notices, true);
    }

    /**
     * Runs the agent as {@link #runAgent(TaskRunner, InstalledAgent, String, java.util.Map,
     * StartNotices)} does, and says how it ended before its step ends: a refusal is said before the
     * step's own failed line.
     *
     * @param endStarted Whether a run that went through is said to have ended here; one that did
     *     not go through always is.
     */
    private StartResult runAgentOnly(
            final TaskRunner runner,
            final @Nullable InstalledAgent selected,
            final String container,
            final java.util.Map<String, String> environment,
            final StartNotices notices,
            final boolean endStarted) {
        NoAgent.requireAgent(context, container);
        if (runPrompt() == null) {
            final StartResult result =
                    runAgentSteps(runner, selected, container, environment, notices);
            if (endStarted || !(result instanceof StartResult.Started)) {
                notices.ended(result);
            }
            return result;
        }
        ports.steps().at(container);
        ports.steps().started(StartStep.Step.AGENT);
        try {
            ports.steps().recordIn(context.paths().tasks().containerState(container));
            final StartNotices fed = new TaskLaunch.StepsFed(notices, ports.steps());
            final StartResult result = runAgentSteps(runner, selected, container, environment, fed);
            // Said first, as a launch says its end: the refusal, then the step's failed line.
            if (endStarted || !(result instanceof StartResult.Started)) {
                fed.ended(result);
            }
            ports.steps().finish(result.exitCode());
            return result;
        } catch (RuntimeException ex) {
            ports.steps().reasoned(java.util.List.of(String.valueOf(ex.getMessage())));
            ports.steps().finish(StartRefusal.START_FAILED.exitCode());
            throw ex;
        } finally {
            ports.steps().clear();
        }
    }

    /**
     * Has the lines of this start's run sent as it writes them, as the agent shows them.
     *
     * @param lines Where each line goes; may block, which never holds the run.
     */
    public void followRun(java.util.function.Consumer<String> lines) {
        this.runLines = lines;
    }

    /**
     * Returns what this start's own run answered, read at its end.
     *
     * @return The result, or {@code null} when this start ran no agent.
     */
    public @Nullable RunResult runResult() {
        return this.runResult;
    }

    /**
     * Says whether this start's own agent run began: its log restarted and its time limit open.
     *
     * @return {@code false} when the start ran no agent, or one refused before its run began.
     */
    public boolean runBegun() {
        return this.runBegun;
    }

    /**
     * Returns how many of the run's lines were not sent to a caller that read too slowly.
     *
     * @return The count, 0 when nothing was followed or all was sent.
     */
    public long runLinesDropped() {
        return this.runLinesDropped;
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

    private void settleLimit(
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

    private StartResult runAgentSteps(
            TaskRunner runner,
            @Nullable InstalledAgent selected,
            String container,
            java.util.Map<String, String> environment,
            StartNotices notices) {
        // Every run passes here, one from a task's inbox included: none runs while a hold stands.
        final String heldRun = ports.held();
        if (heldRun != null) {
            return new StartResult.Refused(
                    StartRefusal.STARTS_HELD, java.util.List.of(heldRun), false);
        }
        // What a run of this call says, never what an earlier call's did.
        this.runResult = null;
        this.runBegun = false;
        ports.leftOpen(false);
        ports.uncleaned(null);
        this.runLinesDropped = 0;
        if (selected == null) {
            return new StartResult.Refused(
                    StartRefusal.AGENT_MISSING,
                    java.util.List.of("a prompt needs an agent, and none is installed"),
                    false);
        }
        final String prompt = runPrompt();
        if (prompt == null) {
            return new StartResult.Refused(
                    StartRefusal.NO_PROMPT,
                    java.util.List.of(
                            "this task was started without a prompt, so there is nothing to run"),
                    false);
        }
        // Before anything of the run is written: a refused binary leaves no run behind.
        final AgentBinary.Pinned binary;
        switch (runner.agentBinary(container, selected.definition())) {
            case AgentBinary.Pinned pinned -> binary = pinned;
            case AgentBinary.Refused refused -> {
                return new StartResult.Refused(
                        StartRefusal.BINARY_REFUSED, java.util.List.of(refused.said()), false);
            }
        }
        final Path log = context.paths().tasks().containerState(container).resolve("task.log");
        // This run's log alone: a resumed task's last run must not answer for this one, nor stream
        // as if it were. A new empty file takes the last run's place in one rename, so a reader
        // never finds it missing, and a client paging the last run's log is told it is gone
        // rather than shown this run's lines at its positions. A link in its place is replaced,
        // never followed.
        try {
            RunLog.begin(log);
        } catch (java.io.IOException ex) {
            return new StartResult.Refused(
                    StartRefusal.RUN_NOT_BEGUN,
                    java.util.List.of(
                            "the run's log could not be emptied, so nothing was run: "
                                    + ex.getMessage()),
                    false);
        }
        // Continuing is what starting a task that has a session does - not a verb of its own - and
        // only where the agent says how to name one: nothing is guessed, and a fresh session says
        // it is one.
        final TaskSession sessions = new TaskSession(context);
        sessions.rememberFiles(container, selected.definition());
        final String continuing =
                sessions.toContinue(container, selected.definition()).orElse(null);
        final org.fuin.porelo.agent.api.RunRequest agentRequest =
                new org.fuin.porelo.agent.api.RunRequest(
                        prompt,
                        ports.runModel(),
                        ports.request().maxTurns(),
                        continuing,
                        false,
                        true,
                        ports.subagents());

        notices.notice(Notice.blank());
        notices.notice(
                Notice.said(
                        "running   "
                                + selected.name()
                                + " (up to "
                                + ports.request().minutes()
                                + " minutes)"));
        notices.notice(
                Notice.said(
                        "session   "
                                + (continuing != null
                                        ? "continuing " + continuing
                                        : selected.definition().sessionIds() == null
                                                ? "a fresh one - this agent does not say how to continue one"
                                                : "a fresh one")));
        notices.flush();

        final java.util.function.Consumer<String> following = this.runLines;
        final Path state = context.paths().tasks().containerState(container);
        final String run = java.util.UUID.randomUUID().toString();
        try {
            RunLimit.recordMinutes(
                    java.util.List.of(state, context.paths().tasks().taskRecord(container)),
                    ports.request().minutes());
        } catch (java.io.IOException ex) {
            TaskLaunch.warn(
                    notices,
                    StartLines.PREFIX
                            + "could not record this task's run limit: "
                            + ex.getMessage());
        }
        try {
            RunLimit.started(
                    state,
                    ports.request().minutes(),
                    new RunLimit.Run(run, MachineBoot.current(), ports.request().keep()));
        } catch (java.io.IOException ex) {
            TaskLaunch.warn(
                    notices,
                    StartLines.PREFIX
                            + "could not record this run's time limit: "
                            + ex.getMessage());
        }
        // Begun: its log is this run's and its limit open, so a start from now on finds it running.
        this.runBegun = true;
        ports.runBegins().run();
        // A run answers for itself: the last run's declared end and its handed-back file are not
        // this run's, as a stopped task brought back clears them; a run refused before this point
        // leaves them.
        new TaskDone(context.paths()).clear(container);
        new TaskResult(context.paths()).clear(container);
        ports.releaseReservation();
        final TaskRunRecords records = new TaskRunRecords(context);
        try {
            records.runStarted(container);
        } catch (java.io.IOException ex) {
            TaskLaunch.warn(
                    notices,
                    StartLines.PREFIX
                            + "could not mark this task's work record: "
                            + ex.getMessage());
        }
        final ToolCalls calls = new ToolCalls(container, commandMask(container, environment));
        // Always followed, to read the run's tool calls as its lines arrive; shown only to a
        // caller that follows.
        final RunFollower follower =
                RunFollower.start(
                        log,
                        lines -> {
                            try {
                                calls.read(selected.toolEvents(lines), java.time.Instant.now());
                            } catch (RuntimeException ex) {
                                // The lines are still shown; the record says the agent could not
                                // say, never that no tool ran.
                                calls.read(java.util.Optional.empty(), java.time.Instant.now());
                            }
                            if (following == null) {
                                final java.util.List<@Nullable String> hidden =
                                        new java.util.ArrayList<>();
                                lines.forEach(line -> hidden.add(null));
                                return hidden;
                            }
                            return selected.format(lines);
                        },
                        following == null ? line -> {} : following,
                        context.limits().polling(java.time.Duration.ofMillis(250)),
                        context.limits().machines(RunFollower.LAST_WAIT));
        // Closed at the run's end however it ended, but where the agent may still run: a wait that
        // was interrupted, and a stop at the limit that did not go through; and where the machine
        // is going down, which ends the run as no run ends. Those are left to what ends or settles
        // a run nothing waits on.
        boolean settled = true;
        boolean unended = false;
        boolean answered = false;
        // Where the run failed without a code, its clean-up follows a failure.
        int ending = 1;
        try {
            int code;
            org.fuin.porelo.runtime.ContainerException killed = null;
            try {
                code =
                        runner.runAgent(
                                selected,
                                binary,
                                container,
                                agentRequest,
                                ports.runEffort(),
                                environment,
                                log,
                                java.time.Duration.ofMinutes(ports.request().minutes()),
                                new org.fuin.porelo.runtime.Podman.Client(
                                        RunLimit.exitFile(state, run),
                                        process -> recordClient(state, run, process, notices)));
                ports.leftOpen(
                        MachineBoot.endedByShutdown(
                                context.runner(), state, code, RunLimit.exitCode(state, run)));
                unended = ports.leftOpen();
                settled = !ports.leftOpen();
            } catch (org.fuin.porelo.runtime.RunTimedOut ex) {
                killed = ex;
                code = TaskLaunch.TIMED_OUT;
                // A stop that went through closed the limit itself.
                settled = false;
                endAtLimit(context, container, ports.request().minutes(), notices);
            } catch (org.fuin.porelo.runtime.ContainerException ex) {
                killed = ex;
                code = TaskLaunch.TIMED_OUT;
                // The agent goes on: what follows a run follows when it is settled.
                ports.leftOpen(ex.getCause() instanceof InterruptedException);
                unended = ports.leftOpen();
                settled = !unended;
            } finally {
                // Before anything else is written to the caller: while it runs, the follower is
                // the only one writing there.
                follower.close();
                if (following != null) {
                    this.runLinesDropped = follower.dropped();
                }
            }
            ending = code;
            try {
                if (RunLimit.superseded(state, run)) {
                    // The task was started again meanwhile: what is there is the later run's.
                    ports.leftOpen(true);
                    unended = true;
                }
                if (!unended) {
                    records.runEnded(container, calls, code);
                }
            } catch (java.io.IOException ex) {
                // Left to what settles a run nothing waits on.
                settled = false;
                TaskLaunch.warn(
                        notices,
                        StartLines.PREFIX
                                + "could not complete this task's work record: "
                                + ex.getMessage());
            }
            if (killed != null) {
                // Whatever the agent managed to say before it was killed is the most useful thing
                // there is at this point. Throwing here would discard it, which is the opposite of
                // what someone diagnosing a stuck run needs.
                TaskLaunch.warn(notices, StartLines.PREFIX + String.valueOf(killed.getMessage()));
            }
            return new StartResult.Started(code);
        } finally {
            // Closed last: until then a process that takes over where this one ended settles it.
            try {
                final org.fuin.porelo.agent.api.Waiting waiting = selected.definition().waiting();
                this.runResult =
                        RunResult.of(
                                log,
                                waiting == null ? null : waiting.lastMessage(),
                                selected::format);
                if (!unended) {
                    keepOutcome(container, selected.definition(), notices);
                }
                answered = true;
            } finally {
                settleLimit(container, run, settled, ending, answered, notices);
            }
        }
    }

    private static void recordClient(
            Path state, String run, ProcessHandle client, StartNotices notices) {
        try {
            RunLimit.client(state, run, RunLimit.Waiter.of(client));
        } catch (java.io.IOException ex) {
            TaskLaunch.warn(
                    notices,
                    StartLines.PREFIX + "could not record this run's client: " + ex.getMessage());
        }
    }

    /** Keeps what a run that ended leaves: its session, and the file it hands back. */
    private void keepOutcome(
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
            new TaskResult(context.paths()).take(container);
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
        ports.handedOver();
        ports.promptEnded(container, code, new PrintedNotices(out, err));
        return !ports.cleanUpFailed();
    }

    /**
     * Runs the prompt in a task that existed already and is up again, with the agent it was made
     * with.
     *
     * <p><strong>Continuing is what starting a task with a prompt does</strong>, whether the task
     * is new or comes back: a start that brought a stopped task back and then ignored its prompt
     * reported a run nobody performed. The agent is the task's own, not whatever a caller names - a
     * conversation belongs to the agent that had it - and the run continues its session where the
     * agent can ({@link #runAgent}).
     *
     * @param container The task's container, running.
     * @param rendered What shows the run to a person afterwards, given the agent; the daemon passes
     *     nothing.
     * @param notices Where what the run says goes, and how it ended.
     * @return {@link StartResult.BroughtBack} with the agent's own exit code, or why it did not
     *     run.
     */
    public StartResult runAgentInExisting(
            String container,
            java.util.function.@Nullable BiConsumer<InstalledAgent, String> rendered,
            StartNotices notices) {
        return runAgentInExisting(container, rendered, null, notices);
    }

    /**
     * Says whether a start of this task without a prompt runs its agent: the task is unattended, so
     * nobody is at a terminal to go in, and what waits in its inbox is what the agent is for.
     *
     * @param container The task's container.
     * @return Whether its profile records the unattended mode.
     */
    public boolean continuesFromInbox(final String container) {
        // After a reboot the runtime directory is gone until the resume puts it back: the saved
        // copy says the same of the task.
        final org.fuin.porelo.wire.TaskProfile profile = ports.keptProfile(container);
        return profile != null && profile.mode() == org.fuin.porelo.wire.TaskMode.UNATTENDED;
    }

    /**
     * Runs the agent of a task that existed already with the one fixed line that tells it to read
     * its inbox and go on, continuing its session where the agent can.
     *
     * <p>Not the task's stored first prompt: that would do the task's work again.
     *
     * @param container The task's container, running.
     * @param rendered What shows the run to a person afterwards, given the agent; the daemon passes
     *     nothing.
     * @param notices Where what the run says goes, and how it ended.
     * @return {@link StartResult.BroughtBack} with the agent's own exit code, or why it did not
     *     run.
     */
    public StartResult runAgentFromInbox(
            String container,
            java.util.function.@Nullable BiConsumer<InstalledAgent, String> rendered,
            StartNotices notices) {
        return runAgentInExisting(container, rendered, AgentWake.LINE, notices);
    }

    private @Nullable String runPrompt() {
        return ports.request().prompt() != null ? ports.request().prompt() : ports.inboxPrompt();
    }

    private StartResult runAgentInExisting(
            String container,
            java.util.function.@Nullable BiConsumer<InstalledAgent, String> rendered,
            @Nullable String prompt,
            StartNotices notices) {
        try {
            return runAgentInExistingSteps(container, rendered, prompt, notices);
        } finally {
            final String abandoned = ports.uncleaned();
            ports.uncleaned(null);
            if (abandoned != null) {
                // Failed before its clean-up, which is left to what settles a run.
                RunLimit.released(context.paths().tasks().containerState(container), abandoned);
            }
            // A run that never began, refused or failed before it, frees the task it held.
            ports.releaseReservation();
        }
    }

    /**
     * Runs the agent of a task that exists, shows its run and ends it: a run that did not begin is
     * said as it is refused, before what its end cleans up says anything.
     */
    private StartResult runAgentInExistingSteps(
            String container,
            java.util.function.@Nullable BiConsumer<InstalledAgent, String> rendered,
            @Nullable String prompt,
            StartNotices notices) {
        NoAgent.requireAgent(context, container);
        ports.inboxPrompt(prompt);
        if (ports.recordedLimit() && prompt != null) {
            final @Nullable Integer recorded =
                    RunLimit.recordedMinutes(
                            java.util.List.of(
                                    context.paths().tasks().containerState(container),
                                    context.paths().tasks().taskRecord(container)));
            if (recorded != null) {
                ports.request(ports.request().toBuilder().minutes(recorded).build());
            }
        }
        final org.fuin.porelo.wire.TaskProfile profile =
                org.fuin.porelo.wire.TaskProfile.readFrom(
                        context.paths().tasks().containerState(container));
        try (org.fuin.porelo.agent.api.InstalledAgents agents = installedAgents.get()) {
            final InstalledAgent selected =
                    profile == null || profile.agent() == null
                            ? null
                            : agents.find(profile.agent()).orElse(null);
            // Its number and its model as its start settled them: the run request is where an
            // unattended agent hears them, on every run, never from a file read again now.
            ports.profiled(
                    profile == null ? 0 : profile.subagents(),
                    profile == null ? null : profile.model(),
                    profile == null ? null : profile.effort());
            // Checked against the agent as installed now, before anything runs in the container.
            final String gone =
                    selected == null
                            ? null
                            : TaskSession.effortGone(
                                    container, selected.definition(), ports.runEffort());
            if (gone != null) {
                final StartResult refused =
                        new StartResult.Refused(
                                StartRefusal.EFFORT_GONE, java.util.List.of(gone), false);
                notices.ended(refused);
                return refused;
            }
            // Nothing extra for the exec: a container that exists already carries what it was
            // given.
            final StartResult ran =
                    runAgentOnly(
                            context.tasks(),
                            selected,
                            container,
                            java.util.Map.of(),
                            notices,
                            false);
            if (ran instanceof StartResult.Refused refused
                    && refused.reason() == StartRefusal.STARTS_HELD) {
                // The run never began: no earlier run's log is shown, and nothing is cleaned up.
                return ran;
            }
            if (rendered != null && selected != null) {
                rendered.accept(selected, container);
            }
            final int ended = ports.promptEnded(container, ran.exitCode(), notices);
            if (!(ran instanceof StartResult.Started)) {
                return ran;
            }
            final StartResult back = new StartResult.BroughtBack(ended);
            notices.ended(back);
            return back;
        }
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
     * holds, every value the run was given and every value the task was started with, which a later
     * run in the same container is not given again; a vault that cannot be read masks every command
     * line whole, since its values cannot be looked for.
     *
     * @param container The task.
     * @param environment What the run was given.
     * @return The mask.
     */
    private CommandMask commandMask(String container, java.util.Map<String, String> environment) {
        final org.fuin.porelo.vault.VaultFile vault = context.vault();
        final java.util.List<String> values = new java.util.ArrayList<>(environment.values());
        values.addAll(startValues(context.paths(), container));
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
