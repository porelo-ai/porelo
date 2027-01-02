package org.fuin.porelo.app.taskstate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.MemoryGroup;
import org.fuin.porelo.core.process.PersonMemory;
import org.fuin.porelo.runtime.RuntimeUnreachable;
import org.fuin.porelo.runtime.container.AgentExit;
import org.fuin.porelo.runtime.container.RunMark;
import org.fuin.porelo.runtime.container.TaskContainers;
import org.fuin.porelo.runtime.container.TaskProcesses;
import org.fuin.porelo.runtime.container.TaskSessions;
import org.jspecify.annotations.Nullable;

/**
 * Whether a task's agent was ended because a memory bound was reached, and which: the kernel's
 * counts are kept as the agent begins, looked at while it goes on, and read again at its end.
 *
 * <p>A bound is named only when the agent was killed and the task's own count of ended processes
 * rose close to it: a build the kernel ended hours before explains nothing. A task held by a slice
 * of its own ends whole with any process of it that is ended, and what waited on its agent then
 * answers with a code of its own. The count is the task's own, so another task that reached the
 * account's bound never explains this one's end. What cannot be read names nothing. The reason
 * stands in the task's state until its next run or session begins.
 */
public final class MemoryEnding {

    /** The counts as the current run or session began. */
    static final String BEGAN = "memory-began.json";

    /** Which bound ended the last run or session. */
    static final String ENDED = "ended-by-memory.json";

    /** How a shell and podman say that a process was killed. */
    private static final int KILLED = 137;

    /** The rises of the counts that were found since, while the task went on. */
    static final String SEEN = "memory-seen.json";

    /** How close an end follows a rise that explains it, and the pause between two questions. */
    private static final Duration CLOSE = Duration.ofSeconds(10);

    /** How far the container's moment of an end, cut to a second, may lie off. */
    private static final Duration SECOND = Duration.ofSeconds(1);

    /** The most rises that are kept of one run or session. */
    private static final int MOST_RISES = 100;

    /** A memory bound, with the word and the sentence the contract gives it. */
    public enum Bound {
        /** The task's own limit. */
        TASK("memory_limit"),
        /** The bound the host sets for each person. */
        PERSON("person_memory_limit"),
        /** No bound: the machine had none left. */
        MACHINE("machine_memory");

        private final String word;

        Bound(final String word) {
            this.word = word;
        }

        /**
         * Returns the contract's word for it.
         *
         * @return The word.
         */
        public String word() {
            return word;
        }
    }

    /**
     * An agent ended for memory.
     *
     * @param by The bound that was reached.
     * @param limit The task's own limit as a project writes it, or {@code null} when it has none.
     * @param at When the agent ended.
     * @param attended Whether it ran in the task's session rather than for a prompt.
     */
    public record Ended(Bound by, @Nullable String limit, Instant at, boolean attended) {

        /**
         * Says it to a person.
         *
         * @return The sentence, as an ended run's error.
         */
        public String error() {
            return switch (by) {
                case TASK ->
                        limit == null
                                ? "its memory limit was reached"
                                : "its memory limit of " + limit + " was reached";
                case PERSON -> "the memory limit of this account on the host was reached";
                case MACHINE -> "the machine had no memory left";
            };
        }
    }

    /** What it asks of the machine. */
    public record Parts(
            Supplier<TaskContainers> containers,
            Supplier<Optional<TaskProcesses>> processes,
            Supplier<TaskSessions> sessions,
            Function<String, Path> state,
            Supplier<Path> machine,
            Supplier<PersonMemory> person,
            Clock clock) {

        /** Requires each part at the composition boundary without reading it. */
        public Parts {
            Objects.requireNonNull(containers, "containers");
            Objects.requireNonNull(processes, "processes");
            Objects.requireNonNull(sessions, "sessions");
            Objects.requireNonNull(state, "state");
            Objects.requireNonNull(machine, "machine");
            Objects.requireNonNull(person, "person");
            Objects.requireNonNull(clock, "clock");
        }

        /**
         * Takes them from a machine.
         *
         * @param context The machine.
         * @return Its parts.
         */
        public static Parts of(final PoreloContext context) {
            return new Parts(
                    context::containers,
                    context::processes,
                    context::sessions,
                    container -> context.paths().tasks().containerState(container),
                    () -> MemoryGroup.machine(context.paths().xdg()),
                    () -> PersonMemory.ofAccount(context.paths().xdg()),
                    Clock.systemUTC());
        }
    }

    /** The kernel's counts of a task's group, and of the person's bound where it can be read. */
    private record Counts(long ended, long reached, @Nullable Long person) {}

    /** The counts at a begin; {@code run} is {@code null} for a session. */
    private record Began(
            @Nullable String run, Path group, @Nullable String limit, Counts counts, Instant at) {}

    /**
     * Counts that were found risen.
     *
     * @param counts The counts.
     * @param after The last look before that found them lower.
     * @param at The look that found them.
     */
    private record Rise(Counts counts, Instant after, Instant at) {}

    /**
     * What the looks at a task that went on found since its begin.
     *
     * @param looked The last look its rises are complete to.
     * @param cut Whether the earliest rises are no longer kept.
     * @param rises Each rise, the earliest first.
     */
    private record Seen(Instant looked, boolean cut, List<Rise> rises) {}

    private final Parts parts;

    /** When a task's session was asked last, until {@link #forgetGone} finds the task gone. */
    private final Map<String, Instant> asked = new ConcurrentHashMap<>();

    /**
     * Creates it from its parts.
     *
     * @param parts What it asks of the machine.
     */
    public MemoryEnding(final Parts parts) {
        this.parts = parts;
    }

    /**
     * Creates it for a machine.
     *
     * @param context The machine.
     * @return It.
     */
    public static MemoryEnding of(final PoreloContext context) {
        return new MemoryEnding(Parts.of(context));
    }

    /**
     * Keeps the counts as an agent is about to begin, and forgets an earlier end.
     *
     * @param container The task, running.
     * @param run The run's id, or {@code null} for an agent in the task's session.
     * @throws IOException If the earlier end cannot be forgotten or the counts cannot be kept;
     *     counts that cannot be read are no failure, and the end then names no bound.
     */
    public void begins(final String container, final @Nullable String run) throws IOException {
        final Path state = parts.state().apply(container);
        Files.deleteIfExists(state.resolve(ENDED));
        Files.deleteIfExists(state.resolve(BEGAN));
        Files.deleteIfExists(state.resolve(SEEN));
        asked.remove(container);
        final MemoryGroup group = group(container);
        final Counts counts = group == null ? null : counts(group);
        if (group == null || counts == null || !Files.isDirectory(state)) {
            return;
        }
        final Map<String, Object> record = new LinkedHashMap<>();
        if (run != null) {
            record.put("run", run);
        }
        record.put("group", group.folder().toString());
        final Long limit = group.limit();
        if (limit != null) {
            record.put("limit", MemoryGroup.written(limit));
        }
        put(record, counts);
        record.put("at", parts.clock().instant().toString());
        write(state.resolve(BEGAN), record);
    }

    /**
     * Keeps which bound ended a run, when one did.
     *
     * @param container The task, its container up where the runtime left it up.
     * @param run The run that ended.
     * @param code Its exit code.
     * @param at When it ended, or {@code null} for now.
     * @throws IOException If it cannot be kept.
     */
    public void runEnded(
            final String container, final String run, final int code, final @Nullable Instant at)
            throws IOException {
        final Path state = parts.state().apply(container);
        final Began began = code == 0 ? null : began(state);
        if (began == null
                || code != KILLED && !new MemoryGroup(began.group()).ownSlice()
                || !run.equals(began.run())
                || endedBy(state) != null) {
            return;
        }
        final Instant now = parts.clock().instant();
        final Instant end = at == null || at.isAfter(now) ? now : at;
        final Bound bound =
                new MemoryGroup(began.group()).gone()
                        ? ofStopped(state, began, endedForMemory(container), end)
                        : ofRunning(state, began, end, now);
        if (bound != null) {
            keep(state, began, bound, end);
        }
    }

    /**
     * Keeps which bound ended a run that ended with its whole task, when one did.
     *
     * @param container The task.
     * @param run The run that ended.
     * @param at When it ended, or {@code null} for now.
     * @throws IOException If it cannot be kept.
     */
    public void taskGone(final String container, final String run, final @Nullable Instant at)
            throws IOException {
        // Its client's code says nothing of the task, which is asked for its end itself.
        runEnded(container, run, KILLED, at);
    }

    /**
     * Looks at a task's counts while it goes on, so that an end is explained only by a rise close
     * to it, and keeps which bound ended the agent of a task's session, when one did. Cheap to ask
     * on every listing: the container is asked only once the kernel ended a process of it, at most
     * every ten seconds, and no more once its agent was seen to go on ten seconds after a rise.
     *
     * @param container The task.
     * @throws IOException If it cannot be kept.
     */
    public void look(final String container) throws IOException {
        final Path state = parts.state().apply(container);
        final Began began = began(state);
        if (began == null || endedBy(state) != null) {
            return;
        }
        final Instant now = parts.clock().instant();
        final MemoryGroup group = new MemoryGroup(began.group());
        if (group.gone()) {
            if (began.run() == null) {
                sessionStopped(container, state, began);
            }
            return;
        }
        final Counts counts = counts(group);
        if (counts == null) {
            return;
        }
        final Instant risen = kept(state, began, counts, now);
        if (began.run() == null && counts.ended() > began.counts().ended()) {
            sessionGoesOn(container, state, began, risen, now);
        }
    }

    /** Forgets when the sessions of tasks were asked whose state directory is gone. */
    public void forgetGone() {
        asked.keySet().removeIf(task -> Files.notExists(parts.state().apply(task)));
    }

    private void sessionStopped(final String container, final Path state, final Began began)
            throws IOException {
        final Boolean any = endedForMemory(container);
        // It was up at the last look, and ended at some time after it.
        final Seen seen = seen(state, began);
        final Bound bound = ofStopped(state, began, any, seen.looked());
        if (bound != null) {
            keep(state, began, bound, parts.clock().instant());
        } else if (Boolean.FALSE.equals(any)
                || explained(began, seen, seen.looked())
                || any != null && last(began, seen).ended() > 0) {
            // Stopped by something else, or by a bound that cannot be told: nothing more is learned
            // of this session.
            Files.deleteIfExists(state.resolve(BEGAN));
        }
    }

    private void sessionGoesOn(
            final String container,
            final Path state,
            final Began began,
            final Instant risen,
            final Instant now)
            throws IOException {
        final Instant last = asked.get(container);
        if (last != null && (now.isBefore(last.plus(CLOSE)) || !last.isBefore(risen.plus(CLOSE)))) {
            return;
        }
        asked.put(container, now);
        final AgentExit exit = parts.sessions().get().agentExit(container);
        if (exit == null) {
            if (new MemoryGroup(began.group()).empty()) {
                // The whole task ended with that rise, and its counts outlived it.
                final Bound whole = ofRunning(state, began, risen, now);
                if (whole != null) {
                    keep(state, began, whole, risen);
                }
            }
            // Otherwise it goes on: what the kernel ended was something it had started.
            return;
        }
        final Instant at = exit.at();
        final Instant said = at == null ? null : at.truncatedTo(ChronoUnit.SECONDS);
        // The moment is the container's word: one that cannot be true is not repeated.
        final Instant end =
                said == null || said.isAfter(now) || said.isBefore(began.at().minus(SECOND))
                        ? now
                        : said;
        final Bound bound = exit.code() == KILLED ? ofRunning(state, began, end, now) : null;
        if (bound != null) {
            keep(state, began, bound, end);
        } else {
            // It ended otherwise: whatever is ended in the shell after it explains nothing.
            Files.deleteIfExists(state.resolve(BEGAN));
        }
    }

    /**
     * Keeps a rise, or that there was none until now.
     *
     * @return When the counts were first found as they are.
     */
    private static Instant kept(
            final Path state, final Began began, final Counts counts, final Instant now)
            throws IOException {
        final Seen seen = seen(state, began);
        final Rise last = seen.rises().isEmpty() ? null : seen.rises().getLast();
        final boolean same = counts.equals(last == null ? began.counts() : last.counts());
        if (same && now.isBefore(seen.looked().plus(CLOSE))) {
            return last == null ? began.at() : last.at();
        }
        final List<Rise> rises = new ArrayList<>(seen.rises());
        if (!same) {
            if (last != null && now.isBefore(last.at().plus(CLOSE))) {
                // Found again by a later look: a task at its limit rises without end.
                return now;
            }
            rises.add(new Rise(counts, seen.looked(), now));
        }
        final boolean full = rises.size() > MOST_RISES;
        write(
                state.resolve(SEEN),
                document(
                        began,
                        new Seen(
                                now,
                                seen.cut() || full,
                                full ? rises.subList(1, rises.size()) : rises)));
        return rises.isEmpty() ? began.at() : rises.getLast().at();
    }

    /**
     * Returns which bound ended a task's last run or session.
     *
     * @param state The task's state directory.
     * @return It, or {@code null} when none is known to have.
     */
    public static @Nullable Ended endedBy(final Path state) {
        if (!(read(state.resolve(ENDED)) instanceof Map<?, ?> map)
                || !(map.get("by") instanceof String by)
                || !(map.get("attended") instanceof Boolean attended)
                || !(instant(map.get("at")) instanceof Instant at)) {
            return null;
        }
        for (final Bound bound : Bound.values()) {
            if (bound.word().equals(by)) {
                return new Ended(
                        bound,
                        map.get("limit") instanceof String limit ? limit : null,
                        at,
                        attended);
            }
        }
        return null;
    }

    /**
     * The bound that was reached close to an end, in a container that is up: a rise found ten
     * seconds before the end or earlier was outlived, and one that came after it explains nothing.
     */
    private @Nullable Bound ofRunning(
            final Path state, final Began began, final Instant end, final Instant now) {
        final Counts counts = counts(new MemoryGroup(began.group()));
        final Seen seen = seen(state, began);
        final Counts outlived = outlived(began, seen, end);
        if (counts == null || outlived == null) {
            return null;
        }
        final List<Rise> rises = new ArrayList<>(seen.rises());
        rises.add(new Rise(counts, seen.looked(), now));
        Counts reached = outlived;
        for (final Rise rise : rises) {
            if (!rise.after().isAfter(end.plus(SECOND))) {
                reached = rise.counts();
            }
        }
        if (reached.ended() <= outlived.ended()) {
            return null;
        }
        if (reached.reached() > outlived.reached()) {
            return Bound.TASK;
        }
        final Boolean person = risen(outlived.person(), reached.person());
        return person == null ? null : person ? Bound.PERSON : Bound.MACHINE;
    }

    /**
     * The bound that was reached, of a container whose counts went with it: that a process in it
     * was ended for memory is all the runtime tells, whichever process and bound it was. So it
     * explains the end only where none was known to have been ended before.
     */
    private @Nullable Bound ofStopped(
            final Path state, final Began began, final @Nullable Boolean any, final Instant end) {
        final Seen seen = seen(state, began);
        final Counts outlived =
                Boolean.TRUE.equals(any) && !explained(began, seen, end)
                        ? outlived(began, seen, end)
                        : null;
        final Boolean person =
                outlived == null ? null : risen(outlived.person(), parts.person().get().reached());
        return person == null ? null : person ? Bound.PERSON : Bound.TASK;
    }

    /**
     * Whether a process was known to be ended for memory while the container was up. A slice of the
     * task's own is still there for a moment once memory ended the whole task, so a look may have
     * found that end before the container was gone: a rise close to the end is the end itself.
     */
    private static boolean explained(final Began began, final Seen seen, final Instant end) {
        final Counts known =
                new MemoryGroup(began.group()).ownSlice()
                        ? outlived(began, seen, end)
                        : last(began, seen);
        return known == null || known.ended() > 0;
    }

    /** The counts as they were last found while the container was up. */
    private static Counts last(final Began began, final Seen seen) {
        return seen.rises().isEmpty() ? began.counts() : seen.rises().getLast().counts();
    }

    /** The counts the agent went on with, or {@code null} when they are no longer known. */
    private static @Nullable Counts outlived(
            final Began began, final Seen seen, final Instant end) {
        Counts outlived = seen.cut() ? null : began.counts();
        for (final Rise rise : seen.rises()) {
            if (!rise.at().isAfter(end.minus(CLOSE))) {
                outlived = rise.counts();
            }
        }
        return outlived;
    }

    private static @Nullable Boolean risen(final @Nullable Long before, final @Nullable Long now) {
        return before == null || now == null ? null : now > before;
    }

    private @Nullable Counts counts(final MemoryGroup group) {
        final Long ended = group.ended();
        final Long reached = group.reached();
        return ended == null || reached == null
                ? null
                : new Counts(ended, reached, parts.person().get().reached());
    }

    private @Nullable MemoryGroup group(final String container) {
        try {
            final TaskProcesses told = parts.processes().get().orElse(null);
            final RunMark mark =
                    told == null ? null : parts.containers().get().markOf(container).orElse(null);
            return told == null || mark == null
                    ? null
                    : told.memoryOf(mark, parts.machine().get()).orElse(null);
        } catch (final RuntimeUnreachable | CommandException ex) {
            // The start goes on; its end then names no bound.
            return null;
        }
    }

    private @Nullable Boolean endedForMemory(final String container) {
        return parts.processes().get().flatMap(told -> told.endedForMemory(container)).orElse(null);
    }

    private static void keep(
            final Path state, final Began began, final Bound bound, final Instant at)
            throws IOException {
        final Map<String, Object> record = new LinkedHashMap<>();
        record.put("by", bound.word());
        if (began.limit() != null) {
            record.put("limit", began.limit());
        }
        record.put("at", at.toString());
        record.put("attended", began.run() == null);
        write(state.resolve(ENDED), record);
    }

    private static @Nullable Began began(final Path state) {
        if (!(read(state.resolve(BEGAN)) instanceof Map<?, ?> map)
                || !(map.get("group") instanceof String group)
                || !(counts(map) instanceof Counts counts)
                || !(instant(map.get("at")) instanceof Instant at)) {
            return null;
        }
        return new Began(
                map.get("run") instanceof String run ? run : null,
                Path.of(group),
                map.get("limit") instanceof String limit ? limit : null,
                counts,
                at);
    }

    /** What was seen since a begin; another begin's is none of it. */
    private static Seen seen(final Path state, final Began began) {
        final Seen none = new Seen(began.at(), false, List.of());
        if (!(read(state.resolve(SEEN)) instanceof Map<?, ?> map)
                || !began.at().toString().equals(map.get("began"))
                || !(instant(map.get("looked")) instanceof Instant looked)
                || !(map.get("rises") instanceof List<?> written)) {
            return none;
        }
        final List<Rise> rises = new ArrayList<>();
        for (final Object each : written) {
            if (!(each instanceof Map<?, ?> rise)
                    || !(counts(rise) instanceof Counts counts)
                    || !(instant(rise.get("after")) instanceof Instant after)
                    || !(instant(rise.get("at")) instanceof Instant at)) {
                return none;
            }
            rises.add(new Rise(counts, after, at));
        }
        return new Seen(looked, Boolean.TRUE.equals(map.get("cut")), rises);
    }

    private static Map<String, Object> document(final Began began, final Seen seen) {
        final Map<String, Object> record = new LinkedHashMap<>();
        record.put("began", began.at().toString());
        record.put("looked", seen.looked().toString());
        record.put("cut", seen.cut());
        record.put(
                "rises",
                seen.rises().stream()
                        .map(
                                rise -> {
                                    final Map<String, Object> each = new LinkedHashMap<>();
                                    put(each, rise.counts());
                                    each.put("after", rise.after().toString());
                                    each.put("at", rise.at().toString());
                                    return each;
                                })
                        .toList());
        return record;
    }

    private static void put(final Map<String, Object> record, final Counts counts) {
        record.put("ended", counts.ended());
        record.put("reached", counts.reached());
        if (counts.person() != null) {
            record.put("person", counts.person());
        }
    }

    private static @Nullable Counts counts(final Map<?, ?> map) {
        return map.get("ended") instanceof Number ended
                        && map.get("reached") instanceof Number reached
                ? new Counts(
                        ended.longValue(),
                        reached.longValue(),
                        map.get("person") instanceof Number person ? person.longValue() : null)
                : null;
    }

    private static @Nullable Instant instant(final @Nullable Object value) {
        try {
            return value instanceof String text ? Instant.parse(text) : null;
        } catch (final DateTimeException ex) {
            return null;
        }
    }

    private static @Nullable Object read(final Path file) {
        try {
            return Files.isRegularFile(file)
                    ? Json.parse(Files.readString(file, StandardCharsets.UTF_8))
                    : null;
        } catch (final IOException | RuntimeException ex) {
            // A record that cannot be read says nothing, as one that is missing.
            return null;
        }
    }

    private static void write(final Path file, final Map<String, Object> record)
            throws IOException {
        final Path written =
                file.resolveSibling(file.getFileName() + "." + UUID.randomUUID() + ".new");
        try {
            Files.writeString(written, Json.write(record), StandardCharsets.UTF_8);
            Files.move(
                    written,
                    file,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(written);
        }
    }
}
