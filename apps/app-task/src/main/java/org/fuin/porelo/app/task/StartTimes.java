package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.TreeMap;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.OwnerOnlyPaths;
import org.fuin.porelo.wire.WholeNumbers;
import org.jspecify.annotations.Nullable;

/**
 * How long the last starts of each project took, in one file of this account alone: names of steps
 * and repositories with milliseconds. What does not read counts as never measured.
 */
public final class StartTimes {

    /** How many starts of a project are kept. */
    private static final int KEPT = 5;

    private static final String FILE = "start-times.json";

    /** How long another start may hold the file: it writes one small file under the lock. */
    private static final Duration BUSY = Duration.ofSeconds(2);

    /** Longer than any start: a time past it is none, and no sum of them overflows. */
    private static final long LONGEST = Duration.ofDays(7).toMillis();

    private final Path directory;

    private final LimitFactors limits;

    /**
     * Creates it.
     *
     * @param directory The account's state directory.
     * @param limits The factors the wait for another start follows.
     */
    public StartTimes(final Path directory, final LimitFactors limits) {
        this.directory = directory;
        this.limits = limits;
    }

    /**
     * Returns how long the last starts of a project took.
     *
     * @param project The project's name.
     * @return Each start, the oldest first; empty where none was measured or the file does not
     *     read.
     */
    public List<StartProgress.Taken> of(final String project) {
        return all().getOrDefault(project, List.of());
    }

    /**
     * Keeps how long a start took that succeeded, and lets go of the project's oldest beyond five.
     *
     * @param project The project's name.
     * @param taken How long it took.
     * @throws IOException When it cannot be written, or another start holds the file too long; the
     *     times kept before stand.
     */
    public void keep(final String project, final StartProgress.Taken taken) throws IOException {
        if (taken.steps().isEmpty()) {
            return;
        }
        final boolean kept =
                FileLocks.holdingWithin(
                                directory.resolve("start-times.lock"),
                                limits.machines(BUSY),
                                limits,
                                () -> {
                                    final Map<String, List<StartProgress.Taken>> all = all();
                                    final List<StartProgress.Taken> starts =
                                            new ArrayList<>(all.getOrDefault(project, List.of()));
                                    starts.add(taken);
                                    all.put(project, last(starts));
                                    write(all);
                                    return Boolean.TRUE;
                                })
                        .isPresent();
        if (!kept) {
            throw new IOException("another start holds the record of how long starts take");
        }
    }

    private static List<StartProgress.Taken> last(final List<StartProgress.Taken> starts) {
        return List.copyOf(starts.subList(Math.max(0, starts.size() - KEPT), starts.size()));
    }

    private void write(final Map<String, List<StartProgress.Taken>> all) throws IOException {
        final Map<String, @Nullable Object> written = new LinkedHashMap<>();
        all.forEach(
                (project, starts) ->
                        written.put(project, starts.stream().map(StartTimes::written).toList()));
        final Path staged = OwnerOnlyPaths.create(directory, ".start-times-", ".json");
        try {
            Files.writeString(staged, Json.write(written));
            Files.move(
                    staged,
                    directory.resolve(FILE),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    private static Map<String, Object> written(final StartProgress.Taken taken) {
        final Map<String, Object> steps = new LinkedHashMap<>();
        new TreeMap<>(taken.steps()).forEach((step, ms) -> steps.put(step.name(), ms));
        final Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("steps", steps);
        entry.put("repositories", new TreeMap<>(taken.repositories()));
        return entry;
    }

    private Map<String, List<StartProgress.Taken>> all() {
        final Map<String, List<StartProgress.Taken>> all = new TreeMap<>();
        final Path file = directory.resolve(FILE);
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                    || !OwnerOnlyPaths.owned(file)
                    || !OwnerOnlyPaths.holds(file)
                    || !(Json.parseExact(Files.readString(file)) instanceof Map<?, ?> held)) {
                return all;
            }
            held.forEach(
                    (project, starts) -> {
                        final List<StartProgress.Taken> read = new ArrayList<>();
                        if (starts instanceof List<?> list) {
                            for (final Object each : list) {
                                final StartProgress.Taken taken = read(each);
                                if (taken != null) {
                                    read.add(taken);
                                }
                            }
                        }
                        if (!read.isEmpty()) {
                            all.put(String.valueOf(project), last(read));
                        }
                    });
            return all;
        } catch (final IOException | RuntimeException ex) {
            return new TreeMap<>();
        }
    }

    /** One start as it was kept, or {@code null} where any part of it is not what was written. */
    private static StartProgress.@Nullable Taken read(final @Nullable Object kept) {
        if (!(kept instanceof Map<?, ?> entry)
                || !(entry.get("steps") instanceof Map<?, ?> steps)
                || !(entry.get("repositories") instanceof Map<?, ?> repositories)) {
            return null;
        }
        final Map<StartStep.Step, Long> stepTimes = new EnumMap<>(StartStep.Step.class);
        for (final Map.Entry<?, ?> each : steps.entrySet()) {
            final StartStep.Step step = step(String.valueOf(each.getKey()));
            final Long ms = milliseconds(each.getValue());
            if (step == null || ms == null) {
                return null;
            }
            stepTimes.put(step, ms);
        }
        final Map<String, Long> repositoryTimes = new TreeMap<>();
        for (final Map.Entry<?, ?> each : repositories.entrySet()) {
            final Long ms = milliseconds(each.getValue());
            if (ms == null) {
                return null;
            }
            repositoryTimes.put(String.valueOf(each.getKey()), ms);
        }
        return stepTimes.isEmpty() ? null : new StartProgress.Taken(stepTimes, repositoryTimes);
    }

    private static StartStep.@Nullable Step step(final String name) {
        for (final StartStep.Step each : StartStep.Step.values()) {
            if (each.name().equals(name)) {
                return each;
            }
        }
        return null;
    }

    private static @Nullable Long milliseconds(final @Nullable Object value) {
        final OptionalLong whole = WholeNumbers.whole(value);
        return whole.isPresent() && whole.getAsLong() >= 0 && whole.getAsLong() <= LONGEST
                ? whole.getAsLong()
                : null;
    }
}
