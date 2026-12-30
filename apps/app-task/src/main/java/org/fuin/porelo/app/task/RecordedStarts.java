package org.fuin.porelo.app.task;

import java.util.List;
import org.fuin.porelo.app.model.StartStep;
import org.jspecify.annotations.Nullable;

/** What a terminal that waits for a start reads, out of the account's records of starts. */
final class RecordedStarts implements AwaitedStarts {

    private final StartsUnderWay starts;

    /**
     * Creates it.
     *
     * @param starts The account's starts.
     */
    RecordedStarts(final StartsUnderWay starts) {
        this.starts = starts;
    }

    /** {@inheritDoc} */
    @Override
    public List<Start> underWay() {
        return starts.list().stream()
                .filter(entry -> entry.state() == StartEntry.State.STARTING)
                .map(
                        entry ->
                                new Start(
                                        entry.id(),
                                        entry.described().project(),
                                        entry.described().task(),
                                        container(entry)))
                .toList();
    }

    /** {@inheritDoc} */
    @Override
    public @Nullable Reading read(final String id) {
        return starts.find(id).map(RecordedStarts::reading).orElse(null);
    }

    private static Reading reading(final StartEntry entry) {
        final StartStep step = entry.step();
        return new Reading(
                switch (entry.state()) {
                    case STARTING -> State.STARTING;
                    case FAILED -> State.FAILED;
                    case SUCCEEDED -> State.SUCCEEDED;
                    case STOPPED -> State.STOPPED;
                },
                container(entry),
                step == null ? null : step.step(),
                String.join(" ", entry.detail()),
                entry.exitCode());
    }

    private static @Nullable String container(final StartEntry entry) {
        return entry.container().isEmpty() ? null : entry.container();
    }
}
