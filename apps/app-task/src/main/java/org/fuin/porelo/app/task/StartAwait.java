package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.jspecify.annotations.Nullable;

/**
 * Waits for the start of a task somebody goes into. It only reads: the start is neither held up nor
 * ended by whoever waits, and the wait ends with the start or with the process that runs it.
 */
final class StartAwait {

    /** How often the start is looked at. */
    private static final Duration LOOK = Duration.ofMillis(250);

    /** The exit where no task is there to go into. */
    static final int NOT_UP = 69;

    /** Lets time pass between two looks. */
    @FunctionalInterface
    interface Pause {

        /**
         * Waits until the next look.
         *
         * @throws InterruptedException When the wait is broken off.
         */
        void next() throws InterruptedException;
    }

    /**
     * What waiting needs.
     *
     * @param reservations Who holds the tasks' names.
     * @param retained Reads whose task a container's name is, from its records alone.
     * @param starts The records of starts.
     * @param pause What passes the time between two looks.
     */
    record Parts(
            TaskReservations reservations,
            Function<String, TaskIdentities.Result> retained,
            AwaitedStarts starts,
            Pause pause) {

        /**
         * Returns the parts of this machine.
         *
         * @param context The machine.
         * @return The parts.
         */
        static Parts of(final PoreloContext context) {
            final TaskIdentities identities = new TaskIdentities(context);
            return new Parts(
                    new TaskReservations(context),
                    identities::retained,
                    new RecordedStarts(StartsUnderWay.of(context)),
                    () -> Thread.sleep(context.limits().polling(LOOK)));
        }
    }

    /**
     * One start under way, followed as itself: another start of the same task is another one.
     *
     * @param project Its project.
     * @param task The task's own name.
     * @param container The task's container, or {@code null} while it is not known.
     * @param id Its record's id, or {@code null} when it has none.
     * @param hold Its claim of the task's name, or {@code null} before it made one.
     */
    record Awaited(
            String project,
            String task,
            @Nullable String container,
            @Nullable String id,
            TaskReservations.@Nullable StartHold hold) {

        /** The name a person is told. */
        String shown() {
            return container == null ? task : container;
        }
    }

    /**
     * How a wait ended.
     *
     * @param code 0 when the start let its task go, otherwise the exit to end with, the reason
     *     said.
     * @param container The task's container, or {@code null} when it is still not known.
     */
    record Ended(int code, @Nullable String container) {}

    private final Parts parts;

    /**
     * Creates it.
     *
     * @param parts What it needs.
     */
    StartAwait(final Parts parts) {
        this.parts = parts;
    }

    /**
     * Returns the wait on this machine.
     *
     * @param context The machine.
     * @return The wait.
     */
    static StartAwait of(final PoreloContext context) {
        return new StartAwait(Parts.of(context));
    }

    /**
     * Returns the start under way of the task a container's name is of.
     *
     * @param container The task's container.
     * @return The start; empty when none is under way, when this thread is it, or when what holds
     *     the name is of another task.
     */
    Optional<Awaited> ofContainer(final String container) {
        final TaskReservations.StartHold hold =
                parts.reservations().startHold(container).orElse(null);
        if (hold != null) {
            return ownsName(hold) ? Optional.of(awaited(hold)) : Optional.empty();
        }
        // A start that brings a task back has not said its container before it claims its name.
        final TaskIdentity own =
                parts.retained().apply(container) instanceof TaskIdentities.Found found
                        ? found.identity()
                        : null;
        return starts().stream()
                .filter(
                        start ->
                                container.equals(start.container())
                                        || own != null
                                                && start.project().equals(own.project())
                                                && start.task().equals(own.task()))
                .findFirst()
                .map(StartAwait::awaited);
    }

    /**
     * Returns the starts under way of the tasks with a name of their own, one of each project.
     *
     * @param task The task's own name.
     * @return The starts, possibly none.
     */
    List<Awaited> ofTask(final String task) {
        // The records first: a start that claims its name in between is found by its claim.
        final List<AwaitedStarts.Start> starts = starts();
        final List<Awaited> found = new ArrayList<>();
        try {
            parts.reservations().startHolds().stream()
                    .filter(hold -> hold.task().equals(task) && ownsName(hold))
                    .forEach(hold -> found.add(awaited(hold)));
        } catch (final IOException ex) {
            throw new UncheckedIOException(ex);
        }
        for (final AwaitedStarts.Start start : starts) {
            if (start.task().equals(task)
                    && found.stream().noneMatch(each -> each.project().equals(start.project()))) {
                found.add(awaited(start));
            }
        }
        return List.copyOf(found);
    }

    private List<AwaitedStarts.Start> starts() {
        return parts.starts().underWay();
    }

    /**
     * Lets as much time pass as between two looks at a start.
     *
     * @return Whether it passed; {@code false} when the wait was broken off.
     */
    boolean paused() {
        try {
            parts.pause().next();
            return true;
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Whether the task whose start holds a name is the one the name's records are of, if any. */
    private boolean ownsName(final TaskReservations.StartHold hold) {
        return !(parts.retained().apply(hold.container()) instanceof TaskIdentities.Found found)
                || found.identity().project().equals(hold.project())
                        && found.identity().task().equals(hold.task());
    }

    /** The claim names its start's record: another start of the same name has another one. */
    private static Awaited awaited(final TaskReservations.StartHold hold) {
        return new Awaited(
                hold.project(),
                hold.task(),
                hold.container(),
                hold.by().isEmpty() ? null : hold.by(),
                hold);
    }

    private static Awaited awaited(final AwaitedStarts.Start start) {
        return new Awaited(start.project(), start.task(), start.container(), start.id(), null);
    }

    /**
     * Waits until a start is over, which is said in one line, and says why where it failed.
     *
     * @param start The start.
     * @param err Where it is said.
     * @return How the wait ended.
     */
    Ended await(final Awaited start, final PrintWriter err) {
        say(
                err,
                start.shown()
                        + " is still being started; waiting for its start to end, which Ctrl+C"
                        + " leaves alone");
        String container = start.container();
        boolean recorded = start.id() != null;
        try {
            while (true) {
                if (recorded) {
                    final AwaitedStarts.Reading now =
                            parts.starts().read(Objects.requireNonNull(start.id(), "its id"));
                    if (now != null && now.container() != null) {
                        container = now.container();
                    }
                    if (now != null
                            && (now.state() == AwaitedStarts.State.FAILED
                                    || now.state() == AwaitedStarts.State.STOPPED)) {
                        return failed(start.shown(), container, now, err);
                    }
                    // Without a record, or once it says the task is up, the claim alone decides.
                    recorded = now != null && now.state() == AwaitedStarts.State.STARTING;
                }
                final TaskReservations.Holding holding =
                        start.hold() == null
                                ? TaskReservations.Holding.LET_GO
                                : parts.reservations().holding(start.hold());
                if (holding == TaskReservations.Holding.DIED) {
                    return died(start, container, err);
                }
                if (!recorded && holding == TaskReservations.Holding.LET_GO) {
                    return new Ended(0, container);
                }
                parts.pause().next();
            }
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new Ended(TaskRunCommand.INTERRUPTED, container);
        }
    }

    /** The process that held the name is gone: its record may say more than that. */
    private Ended died(
            final Awaited start, final @Nullable String container, final PrintWriter err) {
        final AwaitedStarts.Reading last =
                start.id() == null ? null : parts.starts().read(start.id());
        if (last != null && last.state() == AwaitedStarts.State.FAILED) {
            return failed(start.shown(), container, last, err);
        }
        say(err, "the start of " + start.shown() + " failed: the process that ran it is gone");
        return new Ended(NOT_UP, container);
    }

    private static Ended failed(
            final String shown,
            final @Nullable String container,
            final AwaitedStarts.Reading end,
            final PrintWriter err) {
        final StartStep.Step step = end.step();
        final String cause = StartStep.cleanCause(end.cause());
        say(
                err,
                "the start of "
                        + shown
                        + (end.state() == AwaitedStarts.State.STOPPED
                                ? " was stopped"
                                : " failed"
                                        + (step == null
                                                ? ""
                                                : " at the step "
                                                        + step.name().toLowerCase(Locale.ROOT)))
                        + (cause.isEmpty() ? "" : ": " + cause));
        final Integer code = end.exitCode();
        return new Ended(code == null || code == 0 ? NOT_UP : code, container);
    }

    private static void say(final PrintWriter err, final String line) {
        err.println(StartLines.PREFIX + line);
        err.flush();
    }
}
