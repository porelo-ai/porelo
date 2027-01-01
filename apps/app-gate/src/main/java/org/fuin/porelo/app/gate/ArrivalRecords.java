package org.fuin.porelo.app.gate;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.taskstate.TaskHistory;
import org.fuin.porelo.app.taskstate.TaskLacks;
import org.fuin.porelo.app.taskstate.TaskProtection;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.gate.GitHttpServer;
import org.fuin.porelo.runtime.ContainerSummary;
import org.jspecify.annotations.Nullable;

/**
 * Records each push's arrival at a task's gate, with its verdict: a task's commits are judged by
 * the time they arrive, so that time and what was decided are kept where a person can read them
 * back.
 */
final class ArrivalRecords {

    /** Where a record goes. */
    @FunctionalInterface
    interface Recorder {

        /**
         * Records one event.
         *
         * @param kind The event's kind.
         * @param project The project.
         * @param task The task's container.
         * @param detail What happened.
         * @param by The task whose push it was.
         * @param values How the task was held as it arrived.
         */
        void record(
                String kind,
                String project,
                String task,
                String detail,
                Caller by,
                Map<String, Object> values);
    }

    /** The verdict recorded for a push that nothing judged, as its task has no certificate. */
    static final String ACCEPTED_UNSIGNED = "accepted, unsigned";

    private ArrivalRecords() {}

    /**
     * Gives the recorder of the arrivals a served gate judges.
     *
     * @param context The machine.
     * @return One that writes to the event log.
     */
    static Recorder inEventLog(final PoreloContext context) {
        return (kind, project, task, detail, by, values) ->
                EventLog.record(context, kind, project, task, detail, by, values);
    }

    /**
     * Gives how the task of a served gate is held, asked anew at each push.
     *
     * @param context The machine.
     * @param project The project.
     * @param task The task's own name.
     * @return What its work record says; unknown when the task or its record cannot be found.
     */
    static Supplier<TaskProtection> held(
            final PoreloContext context, final String project, final String task) {
        return () -> {
            try {
                final TaskIdentity identity = TaskHistory.find(context.paths(), project, task);
                if (identity == null) {
                    return TaskProtection.UNKNOWN;
                }
                final String container = identity.container();
                return Files.exists(context.paths().tasks().workRecord(container))
                        ? TaskProtection.recorded(context.paths(), container)
                        : unrecorded(context, container);
            } catch (final RuntimeException ex) {
                return TaskProtection.UNKNOWN;
            }
        };
    }

    /**
     * How a task is held whose start has not written its work record yet, which comes last: by its
     * container's label and what stands beside its state. The record of a removed task answers only
     * once nothing of a task of that name is there.
     */
    private static TaskProtection unrecorded(final PoreloContext context, final String container) {
        final Path state = context.paths().tasks().containerState(container);
        if (!Files.isDirectory(state, LinkOption.NOFOLLOW_LINKS)) {
            return TaskProtection.recorded(context.paths(), container);
        }
        return TaskProtection.of(
                context.containers().poreloTasks().stream()
                        .filter(task -> task.name().equals(container))
                        .findFirst()
                        .map(ContainerSummary::runtime)
                        .orElse(null),
                TaskLacks.read(state).orElse(null));
    }

    /**
     * The facts as an event's values, kept with the arrival since a later task may take the name:
     * the runtime's word and the missing protections, a space between them; each only when known.
     */
    private static Map<String, Object> values(final TaskProtection held) {
        final Map<String, Object> values = new LinkedHashMap<>();
        if (held.runtime() != null) {
            values.put(ArrivalVerdicts.RUNTIME, held.runtime());
        }
        if (held.lacks() != null) {
            values.put(ArrivalVerdicts.LACKS, String.join(" ", held.lacks()));
        }
        return values;
    }

    /**
     * Returns a judge for a task that has no certificate, so nothing can judge its signatures: it
     * accepts every push the trailer judge accepts, as the gate always did for such a task, and
     * records each one as {@code accepted, unsigned} - never a bare {@code accepted}, which reads
     * as judged; a push the trailer judge refuses is recorded as refused.
     *
     * @param byTrailers The judge of the task's commit trailers, or {@code null} for a task given
     *     no work.
     * @param project The project.
     * @param task The task's container, the only one the served gate lets push; each record names
     *     it as who pushed.
     * @param held How the task is held, asked at each push.
     * @param recorder Where each arrival is recorded.
     * @param clock Says when a push arrives.
     * @return A judge that accepts.
     */
    static GitHttpServer.Arrivals unjudged(
            GitHttpServer.@Nullable Arrivals byTrailers,
            String project,
            String task,
            Supplier<TaskProtection> held,
            Recorder recorder,
            Clock clock) {
        // The task the gate was served for, never whoever started the gate.
        final Caller pusher = new Caller.Task(project, task);
        return (old, commit) -> {
            final String arrived = clock.instant().toString();
            final String verdict = byTrailers == null ? null : byTrailers.judge(old, commit);
            recorder.record(
                    EventLog.ARRIVED,
                    project,
                    task,
                    old
                            + ".."
                            + commit
                            + " arrived "
                            + arrived
                            + ": "
                            + (verdict == null ? ACCEPTED_UNSIGNED : "refused, " + verdict),
                    pusher,
                    values(held.get()));
            return verdict;
        };
    }

    /**
     * Returns a judge that asks the trailer judge first and the other only when it accepts, so both
     * must hold.
     *
     * @param byTrailers The judge of the task's commit trailers, or {@code null} for none.
     * @param then The judge asked after it.
     * @return The two in order.
     */
    static GitHttpServer.Arrivals inOrder(
            GitHttpServer.@Nullable Arrivals byTrailers, GitHttpServer.Arrivals then) {
        if (byTrailers == null) {
            return then;
        }
        return (old, commit) -> {
            final String first = byTrailers.judge(old, commit);
            return first != null ? first : then.judge(old, commit);
        };
    }

    /**
     * Wraps a judge so that every verdict is recorded.
     *
     * @param judge What decides.
     * @param project The project.
     * @param task The task's container, the only one the served gate lets push; each record names
     *     it as who pushed.
     * @param held How the task is held, asked at each push.
     * @param recorder Where each arrival is recorded.
     * @param clock Says when a push arrives.
     * @return A judge answering as {@code judge} does.
     */
    static GitHttpServer.Arrivals recording(
            GitHttpServer.Arrivals judge,
            String project,
            String task,
            Supplier<TaskProtection> held,
            Recorder recorder,
            Clock clock) {
        // The task the gate was served for, never whoever started the gate.
        final Caller pusher = new Caller.Task(project, task);
        return (old, commit) -> {
            final String arrived = clock.instant().toString();
            final String verdict = judge.judge(old, commit);
            recorder.record(
                    EventLog.ARRIVED,
                    project,
                    task,
                    old
                            + ".."
                            + commit
                            + " arrived "
                            + arrived
                            + ": "
                            + (verdict == null ? "accepted" : "refused, " + verdict),
                    pusher,
                    values(held.get()));
            return verdict;
        };
    }
}
