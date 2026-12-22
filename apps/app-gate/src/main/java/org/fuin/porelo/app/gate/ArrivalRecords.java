package org.fuin.porelo.app.gate;

import java.time.Clock;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.gate.GitHttpServer;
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
         */
        void record(String kind, String project, String task, String detail, Caller by);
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
        return (kind, project, task, detail, by) ->
                EventLog.record(context, kind, project, task, detail, by);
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
     * @param recorder Where each arrival is recorded.
     * @param clock Says when a push arrives.
     * @return A judge that accepts.
     */
    static GitHttpServer.Arrivals unjudged(
            GitHttpServer.@Nullable Arrivals byTrailers,
            String project,
            String task,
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
                    pusher);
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
     * @param recorder Where each arrival is recorded.
     * @param clock Says when a push arrives.
     * @return A judge answering as {@code judge} does.
     */
    static GitHttpServer.Arrivals recording(
            GitHttpServer.Arrivals judge,
            String project,
            String task,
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
                    pusher);
            return verdict;
        };
    }
}
