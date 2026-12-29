package org.fuin.porelo.app.task;

import java.nio.file.Path;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.messaging.AgentWake;
import org.fuin.porelo.app.model.NoAgent;
import org.fuin.porelo.app.model.RunLimit;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.app.model.TaskSession;
import org.fuin.porelo.app.taskstate.AgentBinary;
import org.fuin.porelo.app.taskstate.MemoryEnding;
import org.fuin.porelo.app.taskstate.TaskDone;
import org.fuin.porelo.app.taskstate.TaskResult;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.runtime.container.CommandOutcome;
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

    private final AgentRunSettling settling;

    private final java.util.function.@Nullable Consumer<String> runLines;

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
     * @param runLines Where the lines of the start's run go as it writes them, as the agent shows
     *     them; may block, which never holds the run. {@code null} for nowhere.
     */
    AgentRun(
            final PoreloContext context,
            final java.util.function.Supplier<InstalledAgents> installedAgents,
            final AgentRunPorts ports,
            final java.util.function.@Nullable Consumer<String> runLines) {
        this.context = context;
        this.installedAgents = installedAgents;
        this.ports = ports;
        this.settling = new AgentRunSettling(context, installedAgents, ports);
        this.runLines = runLines;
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
            ports.steps().canceledBy(ex);
            ports.steps().reasoned(java.util.List.of(String.valueOf(ex.getMessage())));
            ports.steps().finish(StartRefusal.START_FAILED.exitCode());
            throw ex;
        } finally {
            ports.steps().clear();
        }
    }

    /**
     * Returns what settles this start's run once it ran or its waiter is gone.
     *
     * @return The settling.
     */
    AgentRunSettling settling() {
        return settling;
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
        try {
            sessions.recordStarted(container, continuing);
        } catch (java.io.UncheckedIOException ex) {
            TaskLaunch.warn(
                    notices,
                    StartLines.PREFIX
                            + "could not record whether this run continued a session: "
                            + ex.getMessage());
        }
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
        // Asked again as the last step before the run begins: a hold set since the run's first
        // look, while its binary, log and session were settled, keeps it back too.
        final String heldNow = ports.held();
        if (heldNow != null) {
            return new StartResult.Refused(
                    StartRefusal.STARTS_HELD, java.util.List.of(heldNow), false);
        }
        // One decision with a stop of the task: it calls this start off, or it ends the run.
        ports.settleStart();
        // Begun: its log is this run's and its limit open, so a start from now on finds it running.
        this.runBegun = true;
        ports.runBegins().run();
        final MemoryEnding memory = MemoryEnding.of(context);
        try {
            memory.begins(container, run);
        } catch (java.io.IOException ex) {
            TaskLaunch.warn(
                    notices,
                    StartLines.PREFIX
                            + "could not keep the memory counts this run begins with: "
                            + ex.getMessage());
        }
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
        final ToolCalls calls =
                new ToolCalls(container, settling.commandMask(container, environment));
        // Always followed, to read the run's tool calls as its lines arrive; shown only to a
        // caller that follows.
        final RunFollower follower =
                RunFollower.start(
                        log,
                        calls.readBy(selected::toolEvents),
                        lines -> {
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
            boolean gone = false;
            org.fuin.porelo.runtime.ContainerException killed = null;
            try {
                final CommandOutcome outcome =
                        runner.runAgent(
                                selected,
                                binary,
                                container,
                                agentRequest,
                                ports.runEffort(),
                                environment,
                                log,
                                java.time.Duration.ofMinutes(ports.request().minutes()),
                                new org.fuin.porelo.runtime.container.RunClient(
                                        RunLimit.exitFile(state, run),
                                        process ->
                                                AgentRunSettling.recordClient(
                                                        state, run, process, notices),
                                        () ->
                                                RunEndedReading.agentMayRunIn(
                                                        context,
                                                        installedAgents,
                                                        container,
                                                        selected.definition().name())));
                code = outcome.code();
                gone = outcome instanceof CommandOutcome.TaskGone;
                ports.leftOpen(
                        MachineBoot.endedByShutdown(
                                context.runner(), state, code, RunLimit.exitCode(state, run)));
                if (!ports.leftOpen() && outcome instanceof CommandOutcome.Unknown unknown) {
                    // As a wait that was interrupted: the agent may go on, so nothing says it
                    // ended.
                    ports.leftOpen(true);
                    lost(state, run, notices);
                    code = TaskLaunch.TIMED_OUT;
                    killed =
                            new org.fuin.porelo.runtime.ContainerException(
                                    "how the agent's run ended is not known: " + unknown.why());
                }
                unended = ports.leftOpen();
                settled = !ports.leftOpen();
                if (settled) {
                    // At once: whatever reaches a bound later would be read as this run's reason.
                    settling.keepMemoryEnd(memory, container, run, code, gone, notices);
                }
            } catch (org.fuin.porelo.runtime.RunTimedOut ex) {
                killed = ex;
                code = TaskLaunch.TIMED_OUT;
                // A stop that went through closed the limit itself.
                settled = false;
                AgentRunSettling.endAtLimit(context, container, ports.request().minutes(), notices);
            } catch (org.fuin.porelo.runtime.ContainerException ex) {
                ports.steps().canceledBy(ex);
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
                    // A stop at the limit that did not go through leaves the agent running.
                    records.runEnded(container, calls, code, killed == null, gone);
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
                    settling.keepOutcome(container, selected.definition(), notices);
                }
                answered = true;
            } finally {
                settling.settleLimit(container, run, settled, ending, answered, notices);
            }
        }
    }

    /** Keeps that the run may go on without its client, whose code then says nothing of its end. */
    private static void lost(final Path state, final String run, final StartNotices notices) {
        try {
            RunLimit.lost(state, run);
        } catch (java.io.IOException ex) {
            TaskLaunch.warn(
                    notices,
                    StartLines.PREFIX
                            + "could not record that this run lost its connection: "
                            + ex.getMessage());
        }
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
                            TaskRunner.of(context),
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
}
