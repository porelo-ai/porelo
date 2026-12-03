package org.fuin.porelo.app;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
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

    /** From here up a code may be podman's or a signal's, which says nothing of the agent. */
    private static final int LOST = 125;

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
        if (open == null || open.waited(state, alive)) {
            return false;
        }
        final Integer code = endOf(container, running, state, open);
        if (code == null || Boolean.TRUE.equals(MachineBoot.goingDown(context.runner()))) {
            return false;
        }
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
                            settled(container, state, now, code, definition, said);
                            return Boolean.TRUE;
                        });
    }

    /** The exit code the run is settled with, or {@code null} when it is left open. */
    private @Nullable Integer endOf(
            final String container,
            final boolean running,
            final Path state,
            final RunLimit.Open open) {
        final String now = boot.get();
        if (now == null || open.run().boot() == null || !now.equals(open.run().boot())) {
            final AgentEnding.Ended said = said(container, running, state);
            return said != null && said.finished() ? Integer.valueOf(0) : null;
        }
        if (RunLimit.endedBy(state) != null) {
            if (running) {
                // Its stop did not go through, and is tried again.
                return null;
            }
            final AgentEnding.Ended said = said(container, false, state);
            return said != null && said.finished() ? 0 : TaskLaunch.TIMED_OUT;
        }
        final Integer kept = RunLimit.exitCode(state, open.run().id());
        if (kept != null) {
            return bounded(container, running, state, kept);
        }
        final RunLimit.Waiter client = open.client();
        if (client == null ? running : alive.test(client)) {
            return null;
        }
        // Read again: it may have ended between the two.
        final Integer keptNow = RunLimit.exitCode(state, open.run().id());
        if (keptNow != null) {
            return bounded(container, running, state, keptNow);
        }
        if (!quiet(state)) {
            // Its agent's end is read from a still log only.
            return null;
        }
        final AgentEnding.Ended said = said(container, running, state);
        if (said != null) {
            if (said.finished()) {
                return 0;
            }
            return running && agentMayRun(container, state) ? null : Integer.valueOf(1);
        }
        // Closed now, an agent that goes on without its client would lose its limit.
        return running && (!clock.get().isBefore(open.until()) || agentMayRun(container, state))
                ? null
                : Integer.valueOf(1);
    }

    /**
     * The code, or {@code null} while the agent may go on although its client failed: closed now,
     * it would lose its limit.
     */
    private @Nullable Integer bounded(
            final String container, final boolean running, final Path state, final int code) {
        return running && code >= LOST && agentMayRun(container, state)
                ? null
                : Integer.valueOf(code);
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
            final int code,
            final org.fuin.porelo.agent.api.@Nullable AgentDefinition definition,
            final StringWriter said)
            throws IOException {
        new TaskWorkRecords(context).runSettled(container, code);
        final TaskLaunch launch = launch(open.run().kept());
        try (PrintWriter err = new PrintWriter(said)) {
            launch.settledOutcome(container, definition, err);
            RunLimit.closed(state, open.run().id());
            launch.settledRunEnded(container, code, err, err);
        }
        log.accept(
                container
                        + ": its run, which nothing waited on any more, ended "
                        + (code == 0 ? TaskWorkRecords.DONE : TaskWorkRecords.FAILED));
        said.toString().lines().forEach(line -> log.accept(container + ": " + line));
    }

    /** A launch that starts nothing: how a run ends is its. */
    private TaskLaunch launch(final boolean kept) {
        return new TaskLaunch(
                context,
                new TaskLaunch.Request(
                        "",
                        Path.of(""),
                        null,
                        null,
                        null,
                        1,
                        null,
                        false,
                        false,
                        "deny",
                        kept,
                        TaskMode.UNATTENDED,
                        null,
                        null,
                        null,
                        1,
                        null,
                        Map.of(),
                        Map.of(),
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        false));
    }
}
