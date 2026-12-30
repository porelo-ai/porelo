package org.fuin.porelo.app.task;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.contracts.daemon.taskcontrol.RunningStart;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartRefusal;
import org.jspecify.annotations.Nullable;

/**
 * Writes the starts as the contract's {@code RunningStart}, for the daemon and the command line.
 */
public final class StartRows {

    private StartRows() {}

    /**
     * Returns the starts as the contract writes them.
     *
     * @param entries The starts, read before the tasks were.
     * @param tasks The containers of the tasks there are: only one of them is a start's container,
     *     since a start that failed may have taken its own away again.
     * @param now The time it is, which the time left is counted from.
     * @return The rows.
     */
    public static List<RunningStart> of(
            final List<StartEntry> entries, final Collection<String> tasks, final Instant now) {
        return entries.stream().map(entry -> row(entry, tasks, now)).toList();
    }

    /**
     * Returns rows as the documents an answer holds.
     *
     * @param rows The rows.
     * @return Their documents.
     */
    public static List<Map<String, @Nullable Object>> documents(final List<RunningStart> rows) {
        return rows.stream().map(RunningStart::toDocument).toList();
    }

    private static RunningStart row(
            final StartEntry entry, final Collection<String> tasks, final Instant now) {
        final String container = tasks.contains(entry.container()) ? entry.container() : null;
        final Integer done = entry.done();
        final Integer of = entry.of();
        final RunningStart.Builder row =
                RunningStart.builder()
                        .id(entry.id())
                        .project(entry.described().project())
                        .task(entry.described().task())
                        .display(entry.described().display())
                        .agent(entry.described().agent())
                        .mode(entry.described().mode())
                        .callerKey(entry.described().callerKey())
                        .container(container)
                        .startedAt(entry.startedAt().toString())
                        .state(entry.state().name())
                        .step(step(entry.step(), container))
                        .done(done == null ? null : done.longValue())
                        .of(of == null ? null : of.longValue())
                        .progress(entry.progress())
                        .secondsLeft(entry.secondsLeft(now));
        if (entry.state() == StartEntry.State.FAILED) {
            final StartEntry.Refusal refusal = entry.refusal();
            row.reason(entry.reason())
                    .detail(entry.detail())
                    .refusal(
                            refusal == null
                                    ? null
                                    : new StartRefusal(refusal.name(), refusal.parameters()));
        }
        return row.build();
    }

    private static org.fuin.porelo.contracts.daemon.taskcontrol.@Nullable StartStep step(
            final @Nullable StartStep step, final @Nullable String container) {
        return step == null
                ? null
                : org.fuin.porelo.contracts.daemon.taskcontrol.StartStep.builder()
                        .step(step.step().name())
                        .state(step.state().name())
                        .text(step.text())
                        .waitingOn(step.waitingOn())
                        .cause(step.cause())
                        .container(container)
                        .directory(step.directory().isEmpty() ? null : step.directory())
                        .build();
    }
}
