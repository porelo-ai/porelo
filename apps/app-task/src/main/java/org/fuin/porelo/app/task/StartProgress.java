package org.fuin.porelo.app.task;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.app.model.StartSteps;
import org.jspecify.annotations.Nullable;

/**
 * How far one start is and how long it still takes, judged by how long the starts of its project
 * before it took. It ends where the task is up: running the agent is no part of it.
 *
 * <p>A step's time runs from the end of the one before it, so that what a start does between two
 * steps is counted too.
 */
public final class StartProgress implements StartSteps.Judge {

    /** The steps of a start, in the order they are said to come. */
    private static final Set<StartStep.Step> STEPS =
            Collections.unmodifiableSet(EnumSet.complementOf(EnumSet.of(StartStep.Step.AGENT)));

    private static final long NANOS = 1_000_000L;

    private final LongSupplier clock;

    /** The median of each step's kept times in milliseconds; empty without a measured start. */
    private final Map<StartStep.Step, Long> usual = new EnumMap<>(StartStep.Step.class);

    /** The median of each repository's kept times in milliseconds. */
    private final Map<String, Long> usualRepositories = new HashMap<>();

    private final Set<StartStep.Step> done = EnumSet.noneOf(StartStep.Step.class);

    /** How long each step took so far, in nanoseconds. */
    private final Map<StartStep.Step, Long> spent = new EnumMap<>(StartStep.Step.class);

    private final Map<String, Long> spentRepositories = new LinkedHashMap<>();

    private StartStep.@Nullable Step running;

    private boolean failed;

    /** When the step before ended. */
    private long since;

    private List<String> repositories = List.of();

    /** How many repositories are done, or -1 while none are counted. */
    private int counted = -1;

    /** Those of the repositories that are done, in whatever order they ended. */
    private final Set<String> fetchedNames = new HashSet<>();

    private double share;

    /**
     * How long one start took.
     *
     * @param steps The milliseconds of each step it took.
     * @param repositories The milliseconds of each repository it fetched, by name.
     */
    public record Taken(Map<StartStep.Step, Long> steps, Map<String, Long> repositories) {

        /** Copies both. */
        public Taken {
            steps = Map.copyOf(steps);
            repositories = Map.copyOf(repositories);
        }
    }

    /**
     * Creates it for a start that begins now.
     *
     * @param before How long the starts before it took; empty where none was measured.
     * @param clock Nanoseconds that only go on, as {@link System#nanoTime} gives them.
     */
    public StartProgress(final List<Taken> before, final LongSupplier clock) {
        this.clock = clock;
        final Map<StartStep.Step, List<Long>> steps = new EnumMap<>(StartStep.Step.class);
        final Map<String, List<Long>> names = new HashMap<>();
        for (final Taken each : before) {
            each.steps().forEach((step, ms) -> times(steps, step).add(ms));
            each.repositories().forEach((name, ms) -> times(names, name).add(ms));
        }
        for (final StartStep.Step each : STEPS) {
            final List<Long> measured = steps.get(each);
            if (measured != null) {
                usual.put(each, median(measured));
            }
        }
        names.forEach((name, ms) -> usualRepositories.put(name, median(ms)));
        since = clock.getAsLong();
    }

    private static <K> List<Long> times(final Map<K, List<Long>> of, final K key) {
        return of.computeIfAbsent(key, any -> new ArrayList<>());
    }

    private static long median(final Collection<Long> values) {
        final List<Long> sorted = values.stream().sorted().toList();
        final int middle = sorted.size() / 2;
        return sorted.size() % 2 == 1
                ? sorted.get(middle)
                : (sorted.get(middle - 1) + sorted.get(middle)) / 2;
    }

    /**
     * Takes one transition of the start.
     *
     * @param event The transition.
     */
    @Override
    public synchronized void step(final StartStep event) {
        switch (event.state()) {
            case STARTED -> begun(event.step());
            // One source of a checkout is done, and others may follow: a later step ends them all.
            case DONE -> ended(event.step(), event.directory().isEmpty());
            case FAILED -> {
                ended(event.step(), false);
                // An agent whose run fails had its task up: nothing of the start changes.
                failed = STEPS.contains(event.step());
            }
            case WAITING -> {}
        }
        moved();
    }

    private void begun(final StartStep.Step step) {
        final StartStep.Step before = running;
        if (before != null) {
            ended(before, true);
        }
        failed = false;
        for (final StartStep.Step each : STEPS) {
            // A task that only reads fetches its repositories after it joined the conversation.
            final boolean mayFollow =
                    step == StartStep.Step.CONVERSATION && each == StartStep.Step.WORKSPACE;
            if (each.compareTo(step) < 0 && !mayFollow) {
                done.add(each);
            }
        }
        done.remove(step);
        running = STEPS.contains(step) ? step : null;
    }

    private void ended(final StartStep.Step step, final boolean whole) {
        if (step == running) {
            final long now = clock.getAsLong();
            spent.merge(step, Math.max(0, now - since), Long::sum);
            since = now;
            running = null;
            counted = -1;
        }
        if (whole && STEPS.contains(step)) {
            done.add(step);
        }
    }

    /**
     * Says which repositories are fetched next, several at once.
     *
     * @param names Their names, each once and in order.
     */
    @Override
    public synchronized void reading(final List<String> names) {
        repositories = List.copyOf(names);
        fetchedNames.clear();
        counted = -1;
    }

    /**
     * Says how many of the repositories are done, fetched or left out.
     *
     * @param now How many are.
     * @param of How many there are.
     * @param last The one that ended last, or {@code null} for the first count.
     */
    @Override
    public synchronized void counted(
            final int now, final int of, final StartSteps.@Nullable Fetched last) {
        if (running != StartStep.Step.WORKSPACE
                || of != repositories.size()
                || of == 0
                || now < 0
                || now > of) {
            return;
        }
        if (last != null && repositories.contains(last.repository())) {
            fetchedNames.add(last.repository());
            spentRepositories.put(last.repository(), Math.max(0, last.took().toNanos()));
        }
        counted = now;
        moved();
    }

    /**
     * Returns the part of the start that is done, by the usual time of its steps, or in equal
     * shares without a measured start. It moves when something is done and never goes back.
     *
     * @return From 0 to 1.
     */
    @Override
    public synchronized double share() {
        return share;
    }

    private void moved() {
        final boolean equal = usual.values().stream().noneMatch(ms -> ms > 0);
        double all = 0;
        double over = 0;
        for (final StartStep.Step each : STEPS) {
            final double weight = equal ? 1 : usual.getOrDefault(each, 0L);
            all += weight;
            if (done.contains(each)) {
                over += weight;
            } else if (each == running && counted >= 0) {
                over += weight * fetched();
            }
        }
        share = Math.max(share, Math.min(1, over / all));
    }

    /** The part of the repositories that is done. */
    private double fetched() {
        return 1
                - shareOf(
                        repositories.stream()
                                .filter(name -> !fetchedNames.contains(name))
                                .toList());
    }

    /** The part some of the repositories are of all, by their usual times. */
    private double shareOf(final List<String> some) {
        final Map<String, Long> each = usualOfRepositories();
        final long all = sum(each.values());
        return all == 0
                ? (double) some.size() / repositories.size()
                : (double) sum(some.stream().map(name -> each.getOrDefault(name, 0L)).toList())
                        / all;
    }

    /**
     * The usual time of each repository, one never measured with the median of the others; none at
     * all where no one was.
     */
    private Map<String, Long> usualOfRepositories() {
        final List<Long> known =
                repositories.stream()
                        .filter(usualRepositories::containsKey)
                        .map(usualRepositories::get)
                        .toList();
        if (known.isEmpty()) {
            return Map.of();
        }
        final long others = median(known);
        final Map<String, Long> each = new HashMap<>();
        repositories.forEach(name -> each.put(name, usualRepositories.getOrDefault(name, others)));
        return each;
    }

    private static long sum(final Collection<Long> values) {
        return values.stream().mapToLong(Long::longValue).sum();
    }

    /**
     * Returns how long the start still takes by the usual times: what is left of the step under way
     * and every step still to come.
     *
     * @return Whole seconds, or {@code null} without a measured start and once a step failed.
     */
    @Override
    public synchronized @Nullable Long secondsLeft() {
        if (usual.isEmpty() || failed) {
            return null;
        }
        long left = 0;
        for (final StartStep.Step each : STEPS) {
            if (!done.contains(each)) {
                left += left(each);
            }
        }
        return Math.ceilDiv(left, 1000L);
    }

    /** {@inheritDoc} */
    @Override
    public synchronized long laterSeconds() {
        if (usual.isEmpty() || failed) {
            return 0;
        }
        long later = 0;
        for (final StartStep.Step each : STEPS) {
            if (!done.contains(each) && each != running) {
                later += left(each);
            }
        }
        if (running == StartStep.Step.WORKSPACE && counted >= 0) {
            // Those that run now pass by waiting; the ones behind them do not.
            later +=
                    ofStep(
                            shareOf(
                                    repositories.stream()
                                            .filter(name -> !fetchedNames.contains(name))
                                            .skip(RepositoryReads.AT_ONCE)
                                            .toList()));
        }
        return Math.ceilDiv(later, 1000L);
    }

    private long left(final StartStep.Step step) {
        if (step == running && counted >= 0) {
            return ofStep(1 - fetched());
        }
        final long now = clock.getAsLong();
        return rest(
                usual.getOrDefault(step, 0L),
                spent.getOrDefault(step, 0L) + (step == running ? now - since : 0));
    }

    /** A part of the usual time of fetching the repositories, which run several at once. */
    private long ofStep(final double part) {
        return Math.round(usual.getOrDefault(StartStep.Step.WORKSPACE, 0L) * part);
    }

    private static long rest(final long usualMs, final long spentNanos) {
        return Math.max(0, usualMs - Math.max(0, spentNanos) / NANOS);
    }

    /**
     * Returns how long the start took so far, for {@link StartTimes} once it succeeded.
     *
     * @return The time of every step that ended and every repository that was counted.
     */
    public synchronized Taken taken() {
        final Map<StartStep.Step, Long> steps = new EnumMap<>(StartStep.Step.class);
        spent.forEach((step, nanos) -> steps.put(step, nanos / NANOS));
        final Map<String, Long> names = new HashMap<>();
        spentRepositories.forEach((name, nanos) -> names.put(name, nanos / NANOS));
        return new Taken(steps, names);
    }
}
