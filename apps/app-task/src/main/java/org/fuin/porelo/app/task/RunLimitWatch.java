package org.fuin.porelo.app.task;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.BackgroundPass;
import org.fuin.porelo.app.model.AgentEnding;
import org.fuin.porelo.app.model.RunLimit;
import org.fuin.porelo.app.taskstate.MemoryEnding;
import org.fuin.porelo.core.process.ProgramLog;
import org.fuin.porelo.runtime.ContainerSummary;

/**
 * Ends an unattended run at its time limit when nothing waits on it any more, and settles one that
 * ended meanwhile.
 *
 * <p><strong>The limit was only the wait in the process that started the run.</strong> A run
 * started through {@code porelod} waits in the daemon, and the agent goes on running in its
 * container when the daemon restarts: nothing then remembered that the run had a limit. So the run
 * keeps its deadline and its waiter in the task's state ({@link RunLimit#started}), and this pass
 * reads them, at the daemon's start and once a minute: a run whose deadline passed, that is not
 * closed and whose waiter is gone is ended as its own wait would have ended it. A run whose waiter
 * still runs is left to it, so a limit is never ended twice.
 *
 * <p><strong>A run that ended meanwhile is settled first</strong> ({@link RunSettling}), a stopped
 * container's too: ended at its limit instead, it was recorded as stopped though its agent had
 * finished.
 *
 * <p>Only the confirmed stop closes the run ({@link TaskControl} closes it as it stops a running
 * task): one closed before it, whose stop then failed, was never tried again and ran on unbounded.
 * A stop that fails is tried again at the next pass, and said once.
 */
public final class RunLimitWatch implements AutoCloseable {

    /** How often it looks while the daemon runs. */
    public static final Duration INTERVAL = Duration.ofMinutes(1);

    /** Ends one task's run at its limit. */
    @FunctionalInterface
    interface Ending {
        /**
         * Ends the run.
         *
         * @param container The task.
         * @param minutes The limit that passed.
         * @return Whether the stop went through.
         */
        boolean end(String container, int minutes);
    }

    private final PoreloContext context;

    private final Duration every;

    private final Consumer<String> log;

    private final Supplier<Instant> clock;

    private final Predicate<RunLimit.Waiter> alive;

    private final Ending ending;

    private final RunSettling settling;

    private final MemoryEnding memory;

    private final HelperWatch helpers;

    private final PortKeeping ports;

    private final ContainersKeeping containers;

    private volatile boolean running = true;

    /** The tasks whose stop failed, said once until it goes through. */
    private final java.util.Set<String> failing = new java.util.HashSet<>();

    /** The tasks whose run could not be settled, said once until it is. */
    private final java.util.Set<String> unsettled = new java.util.HashSet<>();

    /**
     * Constructor.
     *
     * @param context The account.
     * @param every How often to look.
     * @param log Where each run it ended, and each it could not, is said, one line each.
     */
    public RunLimitWatch(
            final PoreloContext context, final Duration every, final Consumer<String> log) {
        this(
                context,
                every,
                log,
                Instant::now,
                RunLimit.Waiter::alive,
                null,
                MachineBoot::current,
                AgentEnding.of(context));
    }

    RunLimitWatch(
            final PoreloContext context,
            final Duration every,
            final Consumer<String> log,
            final Supplier<Instant> clock,
            final Predicate<RunLimit.Waiter> alive,
            final @org.jspecify.annotations.Nullable Ending ending,
            final Supplier<@org.jspecify.annotations.Nullable String> boot,
            final AgentEnding agentEnding) {
        this.settling = new RunSettling(context, log, clock, alive, boot, agentEnding);
        this.memory = MemoryEnding.of(context);
        this.helpers = new HelperWatch(context, clock);
        this.ports = new PortKeeping(context, log);
        this.containers = new ContainersKeeping(context, log);
        this.context = context;
        this.every = every;
        this.log = log;
        this.clock = clock;
        this.alive = alive;
        this.ending = ending == null ? this::endAtLimit : ending;
    }

    /**
     * Settles once every run that ended while nothing waited on it: what the daemon's start does
     * before anything reads which tasks a restart interrupted.
     */
    public void settleOnce() {
        final List<ContainerSummary> tasks = tasks();
        if (tasks != null) {
            tasks.forEach(this::settle);
        }
    }

    /** Whether the task's run is settled now, or its known end is left to the next pass. */
    private boolean settle(final ContainerSummary task) {
        try {
            final boolean settled = settling.settle(task.name(), task.running());
            if (settled) {
                unsettled.remove(task.name());
            }
            return settled;
        } catch (final java.io.IOException | RuntimeException ex) {
            if (unsettled.add(task.name())) {
                log.accept(
                        task.name()
                                + ": could not settle its run, tried again each pass: "
                                + ex.getMessage());
            }
            // A run whose end is not known keeps its limit.
            return ex instanceof RunSettling.NotKept;
        }
    }

    /**
     * Looks once at every task.
     *
     * @return The running tasks whose run it ended at its limit.
     */
    List<String> passOnce() {
        final List<String> ended = new ArrayList<>();
        final Instant now = clock.get();
        final List<ContainerSummary> tasks = tasks();
        if (tasks == null) {
            return ended;
        }
        settling.only(
                tasks.stream()
                        .map(ContainerSummary::name)
                        .collect(java.util.stream.Collectors.toSet()));
        memory.forgetGone();
        final List<String> up =
                tasks.stream()
                        .filter(ContainerSummary::running)
                        .map(ContainerSummary::name)
                        .toList();
        helpers.only(up);
        ports.only(up);
        // Before anything that can take long: until then only the task's own helper holds them.
        ports.look(up);
        containers.look(up);
        for (final ContainerSummary task : tasks) {
            if (task.running()) {
                lookAtMemory(task.name());
                lookAtHelpers(task);
            }
            if (settle(task) || !task.running()) {
                continue;
            }
            final String container = task.name();
            final java.nio.file.Path state = context.paths().tasks().containerState(container);
            final Integer minutes = RunLimit.due(state, now, alive);
            if (minutes == null) {
                continue;
            }
            boolean stopped;
            String why = "its stop did not go through";
            try {
                stopped = ending.end(container, minutes);
            } catch (RuntimeException ex) {
                stopped = false;
                why = String.valueOf(ex.getMessage());
            }
            if (stopped) {
                failing.remove(container);
                log.accept(
                        container
                                + ": ended at its time limit of "
                                + minutes
                                + " minutes, which nothing waited on any more");
                ended.add(container);
            } else if (failing.add(container)) {
                log.accept(
                        container
                                + ": could not end at its time limit, tried again each pass: "
                                + why);
            }
        }
        return ended;
    }

    /** So that a build ended for memory does not explain the end of an agent that outlived it. */
    private void lookAtMemory(final String container) {
        try {
            memory.look(container);
        } catch (final java.io.IOException | RuntimeException ex) {
            ProgramLog.failed(
                    "porelod: "
                            + container
                            + "'s memory counts were not kept, tried again each pass: "
                            + ex.getMessage(),
                    "a task's memory counts were not kept",
                    ex);
        }
    }

    /** So that a listing can say that memory ended a helper without asking the journal. */
    private void lookAtHelpers(final ContainerSummary task) {
        try {
            helpers.look(task.name(), task.since());
        } catch (final java.io.IOException | RuntimeException ex) {
            ProgramLog.failed(
                    "porelod: why a helper of "
                            + task.name()
                            + " ended was not kept, tried again each pass: "
                            + ex.getMessage(),
                    "why a task's helper ended was not kept",
                    ex);
        }
    }

    private boolean endAtLimit(final String container, final int minutes) {
        // What a part prints comes in pieces, a line of it across several notices, so the text is
        // kept whole and split into lines at the end, as a printed stream is read.
        final StringBuilder said = new StringBuilder();
        final boolean stopped =
                TaskLaunch.endAtLimit(
                        context,
                        container,
                        minutes,
                        new StartNotices() {
                            /** {@inheritDoc} */
                            @Override
                            public void notice(final Notice notice) {
                                if (notice.kind() == Notice.Kind.PRINTED) {
                                    said.append(notice.text());
                                    return;
                                }
                                StartLines.lines(notice)
                                        .forEach(line -> said.append(line).append('\n'));
                            }

                            /** {@inheritDoc} */
                            @Override
                            public void ended(final StartResult result) {
                                StartLines.lines(result)
                                        .forEach(line -> said.append(line).append('\n'));
                            }
                        });
        if (stopped || !failing.contains(container)) {
            // A stop that fails again says nothing new.
            said.toString().lines().forEach(line -> log.accept(container + ": " + line));
        }
        return stopped;
    }

    /** Starts looking, on a thread of its own: at once, then every interval. */
    public void start() {
        if (every.isZero() || every.isNegative()) {
            return;
        }
        BackgroundPass.start(
                "porelo-run-limit",
                () -> {
                    try (ports) {
                        while (running) {
                            passOnce();
                            try {
                                Thread.sleep(every.toMillis());
                            } catch (final InterruptedException ex) {
                                Thread.currentThread().interrupt();
                                return;
                            }
                        }
                    }
                });
    }

    @Override
    public void close() {
        running = false;
    }

    /** The tasks, or {@code null} when they could not be listed. */
    private @org.jspecify.annotations.Nullable List<ContainerSummary> tasks() {
        try {
            return context.containers().taskCandidates();
        } catch (RuntimeException ex) {
            log.accept("could not list the tasks for their runs: " + ex.getMessage());
            return null;
        }
    }
}
