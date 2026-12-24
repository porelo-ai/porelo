package org.fuin.porelo.app.task;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.taskstate.HelperEndings;
import org.fuin.porelo.core.process.HelperScope;
import org.fuin.porelo.core.process.PersonMemory;
import org.fuin.porelo.core.project.Limits;
import org.jspecify.annotations.Nullable;

/**
 * Finds the helpers of running tasks that ended by themselves, and learns from the account's
 * journal whether memory ended one and which memory was short.
 *
 * <p>The person's count is remembered from one look to the next only here: a rise while porelod did
 * not run may be hours old and explains no end.
 */
final class HelperWatch {

    /** How long before the last look that found a helper running memory may have ended it. */
    private static final Duration CLOSE = Duration.ofSeconds(10);

    /**
     * What is known of the time around an end that was found.
     *
     * @param running The last look before it, or {@code null} when there was none.
     * @param person Whether the person's bound was reached since, or {@code null} when not known.
     */
    record Around(@Nullable Instant running, @Nullable Boolean person) {}

    /**
     * One look at a task.
     *
     * @param since When the container it looked at had started.
     * @param at The moment.
     * @param person The person's count.
     * @param ends Each end that is not told yet, by its process.
     */
    private record Look(
            String since, Instant at, @Nullable Long person, Map<String, Around> ends) {}

    private final PoreloContext context;

    private final Supplier<Instant> clock;

    private final Map<String, Look> looks = new HashMap<>();

    HelperWatch(final PoreloContext context, final Supplier<Instant> clock) {
        this.context = context;
        this.clock = clock;
    }

    /**
     * Looks at one running task.
     *
     * @param container The task.
     * @param since When its container started, ISO-8601.
     * @throws IOException If what was learned cannot be kept.
     */
    void look(final String container, final String since) throws IOException {
        final HelperEndings endings =
                new HelperEndings(context.paths().tasks().containerState(container));
        final PersonMemory person = PersonMemory.ofAccount(context.paths().xdg());
        final Instant now = clock.get();
        final Look before = looks.get(container);
        // One at an earlier run says nothing of this one.
        final Look last = before != null && before.since().equals(since) ? before : null;
        // Read before the helpers are looked at, so a later rise is never missed.
        final Look look =
                new Look(
                        since, now, person.reached(), last == null ? new HashMap<>() : last.ends());
        looks.put(container, look);
        final Map<String, String> asked = endings.untold(now);
        if (asked.isEmpty()) {
            return;
        }
        final Long reached = person.reached();
        for (final String process : asked.values()) {
            look.ends()
                    .computeIfAbsent(
                            process,
                            none ->
                                    last == null
                                            ? new Around(null, null)
                                            : new Around(last.at(), risen(last.person(), reached)));
        }
        final Map<String, HelperMemory.End> ends =
                HelperMemory.ends(context.runner(), container, since, asked.keySet());
        if (ends == null) {
            // Not answered: asked again at the next look.
            return;
        }
        final Map<String, HelperEndings.Bound> by = new HashMap<>();
        asked.forEach(
                (helper, process) -> {
                    final HelperMemory.End end = ends.get(helper);
                    final Around around = look.ends().get(process);
                    final HelperEndings.Bound bound =
                            end == null || around == null
                                    ? null
                                    : bound(end, HelperScope.bounds(helper), around);
                    if (bound != null) {
                        by.put(helper, bound);
                    }
                });
        endings.keep(asked, by, now);
        asked.forEach(
                (helper, process) -> {
                    if (endings.told(helper)) {
                        look.ends().remove(process);
                    }
                });
    }

    /**
     * Forgets the tasks that do not run.
     *
     * @param containers The ones that do.
     */
    void only(final Collection<String> containers) {
        looks.keySet().retainAll(containers);
    }

    /**
     * Says which memory was short as a helper ended.
     *
     * @param end What the journal says of it.
     * @param limits The unit properties it was started with.
     * @param around What is known of the time around it.
     * @return The bound, or {@code null} when the helper went on after the kernel ended a process
     *     of it, and so ended for something else, or where that cannot be told.
     */
    static HelperEndings.@Nullable Bound bound(
            final HelperMemory.End end, final List<String> limits, final Around around) {
        final Instant at = end.at();
        // Without a look that found it running, the journal's own word on its end stands in for it.
        final Instant running = around.running() == null ? end.ended() : around.running();
        if (at == null || running == null || at.isBefore(running.minus(CLOSE))) {
            return null;
        }
        final Long own = own(limits);
        final Long peak = end.peak();
        if (own == null || peak == null) {
            return HelperEndings.Bound.UNKNOWN;
        }
        if (peak >= own) {
            return HelperEndings.Bound.HELPER;
        }
        // So close below it that neither can be told apart from the other.
        if (peak > own - own / 64 || around.person() == null) {
            return HelperEndings.Bound.UNKNOWN;
        }
        return around.person() ? HelperEndings.Bound.PERSON : HelperEndings.Bound.MACHINE;
    }

    private static @Nullable Long own(final List<String> limits) {
        final String bound = "MemoryMax=";
        return limits.stream()
                .filter(limit -> limit.startsWith(bound))
                .map(limit -> Limits.bytes(limit.substring(bound.length()), "MemoryMax"))
                .findFirst()
                .orElse(null);
    }

    private static @Nullable Boolean risen(final @Nullable Long before, final @Nullable Long now) {
        return before == null || now == null ? null : now > before;
    }
}
