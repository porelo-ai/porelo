package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.AgentEnding;
import org.fuin.porelo.app.model.RunLimit;
import org.fuin.porelo.app.taskstate.MemoryEnding;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.runtime.container.CommandOutcome;
import org.fuin.porelo.runtime.container.RunAnswer;
import org.fuin.porelo.wire.TaskMode;
import org.fuin.porelo.wire.TaskProfile;
import org.jspecify.annotations.Nullable;

/**
 * Settles a run whose waiter is gone, as the wait for it would have: its record gets its end, the
 * file it hands back is taken, its session is recorded, its limit is closed and its task is cleaned
 * up as its start asked.
 *
 * <p>Only a run of this boot: a shutdown ends a run's client too, and its exit code does not tell
 * that from a run that ended. An earlier boot's is left open, unless its agent said in the log that
 * it finished. Nothing is settled while the machine goes down.
 *
 * <p>Nothing of the process that waited is needed: what is asked is the run's record, the file its
 * client wrote its exit code to, its log and its task's profile.
 */
final class RunSettling {

    private final PoreloContext context;

    private final Consumer<String> log;

    private final Supplier<Instant> clock;

    private final Predicate<RunLimit.Waiter> alive;

    private final Supplier<@Nullable String> boot;

    private final AgentEnding ending;

    /**
     * Constructor.
     *
     * @param context The machine.
     * @param log Where each run it settled is said, one line each.
     * @param clock The time.
     * @param alive Whether a process still runs.
     * @param boot The boot the machine is in, or {@code null} when it cannot be read.
     * @param ending Reads how an agent ended from its log.
     */
    RunSettling(
            final PoreloContext context,
            final Consumer<String> log,
            final Supplier<Instant> clock,
            final Predicate<RunLimit.Waiter> alive,
            final Supplier<@Nullable String> boot,
            final AgentEnding ending) {
        this.context = context;
        this.log = log;
        this.clock = clock;
        this.alive = alive;
        this.boot = boot;
        this.ending = ending;
    }

    /** Settles on this machine, as it is. */
    static RunSettling of(final PoreloContext context) {
        return new RunSettling(
                context,
                line -> {},
                Instant::now,
                RunLimit.Waiter::alive,
                MachineBoot::current,
                AgentEnding.of(context));
    }

    /** Forgets how the runs of every task but these ended. */
    void only(final Set<String> tasks) {
        ending.forgetGone(task -> !tasks.contains(task));
    }

    /**
     * Settles a task's run, when it ended and nothing waits on it.
     *
     * @param container The task.
     * @param running Whether its container runs.
     * @return Whether its run was settled now.
     * @throws IOException If its end cannot be kept; its run stays open, so it is tried again.
     */
    boolean settle(final String container, final boolean running) throws IOException {
        final Path state = context.paths().tasks().containerState(container);
        final RunLimit.Open open = RunLimit.open(state);
        if (open == null) {
            return cleanUp(container, state);
        }
        if (open.waited(state, alive)) {
            return false;
        }
        final End end = endOf(container, running, state, open);
        if (end == null || Boolean.TRUE.equals(MachineBoot.goingDown(context.runner()))) {
            return false;
        }
        try {
            return settleKnown(container, state, open, end);
        } catch (final IOException | RuntimeException ex) {
            throw new NotKept(ex);
        }
    }

    /** Thrown where a run's end was known and could not be kept: it is left to a next pass. */
    static final class NotKept extends IOException {

        private static final long serialVersionUID = 1L;

        NotKept(final Exception cause) {
            super(cause.getMessage(), cause);
        }
    }

    private boolean settleKnown(
            final String container, final Path state, final RunLimit.Open open, final End end)
            throws IOException {
        final StringWriter said = new StringWriter();
        // Asked before the lock, which every start on the account waits for.
        final org.fuin.porelo.agent.api.AgentDefinition definition =
                launch(false).definitionOf(agent(state), new PrintWriter(said, true));
        // Under the task's lock, which a start holds until its own run is recorded: a later run is
        // never closed for this one.
        return new TaskReservations(context)
                .mutate(
                        container,
                        () -> {
                            final RunLimit.Open now = RunLimit.open(state);
                            if (now == null
                                    || !now.run().id().equals(open.run().id())
                                    || now.waited(state, alive)) {
                                return Boolean.FALSE;
                            }
                            settled(container, state, now, end, definition, said);
                            return Boolean.TRUE;
                        });
    }

    /** What a start on a task found of its last run. */
    enum Before {
        /** No ended run of it is unsettled. */
        NOTHING,
        /** Its end, session and result are kept now; the start cleans nothing up. */
        KEPT,
        /** It ended, and how cannot be read yet. */
        TOO_SOON
    }

    /**
     * Keeps what the task's last run left, when it ended and nothing settled it, for a start that
     * is about to run the task again.
     *
     * @param container The task, which the start reserved.
     * @param running Whether its container runs.
     * @return What it found.
     * @throws IOException If it cannot be kept; the run stays open.
     */
    Before keepBeforeStart(final String container, final boolean running) throws IOException {
        final Path state = context.paths().tasks().containerState(container);
        final RunLimit.Open open = RunLimit.open(state);
        if (open == null) {
            return Before.NOTHING;
        }
        if (open.waited(state, alive)) {
            return Before.NOTHING;
        }
        final End end = endOf(container, running, state, open);
        if (end == null) {
            return endedJustNow(running, state, open) ? Before.TOO_SOON : Before.NOTHING;
        }
        return keep(container, state, open, end);
    }

    /**
     * Says whether the last run of a task whose container is up ended just now, so that how cannot
     * be read yet. Changes nothing.
     *
     * @param container The task, which the start reserved.
     * @return Whether it did.
     * @throws IOException If its end cannot be read.
     */
    boolean tooSoon(final String container) throws IOException {
        final Path state = context.paths().tasks().containerState(container);
        final RunLimit.Open open = RunLimit.open(state);
        return open != null
                && !open.waited(state, alive)
                && endOf(container, true, state, open) == null
                && endedJustNow(true, state, open);
    }

    /**
     * Keeps what the last run of a task left whose container is up, where it is known that nothing
     * waits on the run and that no agent runs any more: also one its own settlement leaves open, as
     * a stop at its limit that did not go through.
     *
     * @param container The task, which the start reserved.
     * @return What it found.
     * @throws IOException If it cannot be kept; the run stays open.
     */
    Before keepEnded(final String container) throws IOException {
        final Path state = context.paths().tasks().containerState(container);
        final RunLimit.Open open = RunLimit.open(state);
        if (open == null) {
            return Before.NOTHING;
        }
        final End read = endOf(container, true, state, open);
        if (read != null) {
            return keep(container, state, open, read);
        }
        final RunLimit.Waiter client = open.client();
        if (RunLimit.endedBy(state) == null && client != null && alive.test(client)) {
            // It writes how the run ended in a moment.
            return Before.TOO_SOON;
        }
        final AgentEnding.Ended said =
                AgentEnding.over(context, container).about(container, true, agent(state), state);
        final int code =
                said != null && said.finished()
                        ? 0
                        : RunLimit.endedBy(state) != null ? TaskLaunch.TIMED_OUT : 1;
        return keep(container, state, open, new End(code));
    }

    /**
     * Keeps what the last run of a task that is up left, when it ended and nothing settled it, for
     * a stop or somebody who goes into it. Its clean-up is not done any more.
     *
     * @param container The task.
     * @throws IOException If it cannot be kept.
     */
    void keepIfEnded(final String container) throws IOException {
        final Path state = context.paths().tasks().containerState(container);
        if (RunLimit.open(state) != null
                && !RunEndedReading.works(context, container)
                && keepEnded(container) == Before.KEPT) {
            RunLimit.usedAgain(state);
        }
    }

    private Before keep(
            final String container, final Path state, final RunLimit.Open open, final End end)
            throws IOException {
        if (Boolean.TRUE.equals(MachineBoot.goingDown(context.runner()))) {
            return Before.TOO_SOON;
        }
        final StringWriter said = new StringWriter();
        final org.fuin.porelo.agent.api.AgentDefinition definition =
                launch(false).definitionOf(agent(state), new PrintWriter(said, true));
        return new TaskReservations(context)
                .mutate(
                        container,
                        () -> {
                            final RunLimit.Open now = RunLimit.open(state);
                            if (now == null
                                    || !now.run().id().equals(open.run().id())
                                    || now.waited(state, alive)) {
                                return Before.NOTHING;
                            }
                            kept(
                                    container,
                                    state,
                                    now.run().id(),
                                    end,
                                    launch(false),
                                    definition,
                                    said);
                            // Marked until the start runs it again: one that is refused leaves it.
                            RunLimit.closing(state, now.run().id(), end.code());
                            return Before.KEPT;
                        });
    }

    /** Whether the run ended in this boot, so lately that its log may still be written. */
    private boolean endedJustNow(
            final boolean running, final Path state, final RunLimit.Open open) {
        final String now = boot.get();
        final RunLimit.Waiter client = open.client();
        return now != null
                && now.equals(open.run().boot())
                && RunLimit.endedBy(state) == null
                && RunLimit.exitCode(state, open.run().id()) == null
                && (client == null ? !running : !alive.test(client))
                && !quiet(state);
    }

    private void kept(
            final String container,
            final Path state,
            final String run,
            final End end,
            final TaskLaunch launch,
            final org.fuin.porelo.agent.api.@Nullable AgentDefinition definition,
            final StringWriter said)
            throws IOException {
        // Before the record, which keeps how the run ended.
        // A lost client's file is as old as the loss, not as the agent's end.
        final Instant at = end.lost() ? null : written(RunLimit.exitFile(state, run));
        if (end.gone() || end.lost()) {
            MemoryEnding.of(context).taskGone(container, run, at);
        } else {
            MemoryEnding.of(context).runEnded(container, run, end.code(), at);
        }
        new TaskRunRecords(context).runSettled(container, end.code(), end.gone() || end.lost());
        launch.settledOutcome(container, definition, new PrintWriter(said, true));
    }

    /** Does the clean-up of a run that was closed by a process that is gone before it did it. */
    private boolean cleanUp(final String container, final Path state) throws IOException {
        final RunLimit.CleanUp found = RunLimit.cleanUp(state);
        if (found == null
                || found.run().waited(state, alive)
                || Boolean.TRUE.equals(MachineBoot.goingDown(context.runner()))) {
            return false;
        }
        final StringWriter said = new StringWriter();
        final Boolean done =
                new TaskReservations(context)
                        .mutate(
                                container,
                                () -> {
                                    final RunLimit.CleanUp now = RunLimit.cleanUp(state);
                                    if (now == null
                                            || !now.run().run().id().equals(found.run().run().id())
                                            || now.run().waited(state, alive)) {
                                        return Boolean.FALSE;
                                    }
                                    try (PrintWriter err = new PrintWriter(said)) {
                                        if (!cleanedUp(
                                                container, state, now.run(), now.code(), err)) {
                                            throw new IOException(
                                                    "its clean-up did not go through: "
                                                            + said.toString().strip());
                                        }
                                    }
                                    return Boolean.TRUE;
                                });
        if (done) {
            log.accept(container + ": cleaned up after its run, which was left to do");
            said.toString().lines().forEach(line -> log.accept(container + ": " + line));
        }
        return done;
    }

    /** Whether the clean-up went through; its mark is taken away only then. */
    private boolean cleanedUp(
            final String container,
            final Path state,
            final RunLimit.Open run,
            final int code,
            final PrintWriter err)
            throws IOException {
        if (!launch(run.run().kept()).settledRunEnded(container, code, err, err)) {
            return false;
        }
        RunLimit.cleanedUp(state, run.run().id());
        return true;
    }

    /**
     * How a run is settled.
     *
     * @param code The exit code it is settled with.
     * @param gone Whether its whole task ended with it, so that the code is not its agent's.
     * @param lost Whether its agent went on without its client, so that nothing says how it ended.
     */
    private record End(int code, boolean gone, boolean lost) {

        End(final int code) {
            this(code, false, false);
        }
    }

    /** How the run is settled, or {@code null} when it is left open. */
    private @Nullable End endOf(
            final String container,
            final boolean running,
            final Path state,
            final RunLimit.Open open)
            throws IOException {
        final String now = boot.get();
        if (now == null || open.run().boot() == null || !now.equals(open.run().boot())) {
            final AgentEnding.Ended said = said(container, running, state);
            return said != null && said.finished() ? new End(0) : null;
        }
        if (RunLimit.endedBy(state) != null) {
            if (running) {
                // Its stop did not go through, and is tried again.
                return null;
            }
            final AgentEnding.Ended said = said(container, false, state);
            return new End(said != null && said.finished() ? 0 : TaskLaunch.TIMED_OUT);
        }
        final Integer kept = RunLimit.exitCode(state, open.run().id());
        if (kept != null) {
            return bounded(container, running, state, open.run().id(), kept);
        }
        final RunLimit.Waiter client = open.client();
        if (client == null ? running : alive.test(client)) {
            return null;
        }
        // Read again: it may have ended between the two.
        final Integer keptNow = RunLimit.exitCode(state, open.run().id());
        if (keptNow != null) {
            return bounded(container, running, state, open.run().id(), keptNow);
        }
        if (!quiet(state)) {
            // Its agent's end is read from a still log only.
            return null;
        }
        final AgentEnding.Ended said = said(container, running, state);
        if (said != null) {
            if (said.finished()) {
                return new End(0);
            }
            return running && agentMayRun(container, state) ? null : new End(1);
        }
        // Closed now, an agent that goes on without its client would lose its limit.
        if (running && !clock.get().isBefore(open.until())) {
            return null;
        }
        if (running && agentMayRun(container, state)) {
            RunLimit.lost(state, open.run().id());
            return null;
        }
        if (running
                && !TaskRunRecords.FAILED.equals(
                        new TaskRunRecords(context).current(container).get("end"))) {
            // A client writes how the run ended unless it was ended first, as by its terminal's
            // closing: nothing says then that the agent failed, but a record of its waiter's.
            RunLimit.lost(state, open.run().id());
        }
        return new End(1, false, RunLimit.wasLost(state, open.run().id()));
    }

    /**
     * How the run ended by the code its client kept, or {@code null} while the agent may go on
     * although its client failed: closed now, it would lose its limit.
     */
    private @Nullable End bounded(
            final String container,
            final boolean running,
            final Path state,
            final String run,
            final int code)
            throws IOException {
        final AgentEnding.Ended said =
                CommandOutcome.mayBeARunsClients(code) ? said(container, running, state) : null;
        if (code == CommandOutcome.CLIENT_INTERRUPTED && said != null && !said.finished()) {
            // Only its client writes the log, so it was there until the agent said that it failed.
            return new End(code);
        }
        final CommandOutcome outcome =
                CommandOutcome.ofRun(
                        code,
                        () -> running ? RunAnswer.RUNS : RunAnswer.ENDED,
                        () -> agentMayRun(container, state));
        if (outcome instanceof CommandOutcome.Unknown) {
            RunLimit.lost(state, run);
            return null;
        }
        if (said != null && said.finished()) {
            return new End(0);
        }
        return new End(
                code,
                outcome instanceof CommandOutcome.TaskGone,
                CommandOutcome.mayBeARunsClients(code) && RunLimit.wasLost(state, run));
    }

    private AgentEnding.@Nullable Ended said(
            final String container, final boolean running, final Path state) {
        return ending.about(container, running, agent(state), state);
    }

    private boolean agentMayRun(final String container, final Path state) {
        final String agent = agent(state);
        return agent == null || launch(false).agentMayRunIn(container, agent);
    }

    private static @Nullable String agent(final Path state) {
        final TaskProfile profile = TaskProfile.readFrom(state);
        return profile == null ? null : profile.agent();
    }

    /** When a run's client wrote its exit code, or {@code null} when it wrote none. */
    private static @Nullable Instant written(final Path exit) {
        try {
            return Files.getLastModifiedTime(exit).toInstant();
        } catch (IOException ex) {
            return null;
        }
    }

    private boolean quiet(final Path state) {
        try {
            final FileTime written = Files.getLastModifiedTime(state.resolve("task.log"));
            return !written.toInstant().isAfter(clock.get().minus(AgentEnding.QUIET));
        } catch (IOException ex) {
            // Without a log there is nothing to wait for.
            return true;
        }
    }

    private void settled(
            final String container,
            final Path state,
            final RunLimit.Open open,
            final End end,
            final org.fuin.porelo.agent.api.@Nullable AgentDefinition definition,
            final StringWriter said)
            throws IOException {
        kept(container, state, open.run().id(), end, launch(open.run().kept()), definition, said);
        try (PrintWriter err = new PrintWriter(said)) {
            // Marked: this process may die before the clean-up went through.
            RunLimit.closing(state, open.run().id(), end.code());
            cleanedUp(container, state, open, end.code(), err);
        }
        log.accept(
                container
                        + (end.lost()
                                ? ": the connection to its run was lost, and how the run ended is"
                                        + " not known"
                                : ": its run, which nothing waited on any more, ended "
                                        + TaskRunRecords.end(end.code(), end.gone())));
        said.toString().lines().forEach(line -> log.accept(container + ": " + line));
    }

    /** A launch that starts nothing: how a run ends is its. */
    private TaskLaunch launch(final boolean kept) {
        return new TaskLaunch(
                context,
                LaunchRequest.builder()
                        .task("")
                        .projectFile(Path.of(""))
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .tokenHours(1)
                        .upstream(null)
                        .noGate(false)
                        .dryRun(false)
                        .clearance("deny")
                        .keep(kept)
                        .mode(TaskMode.UNATTENDED)
                        .minutes(1)
                        .build());
    }
}
