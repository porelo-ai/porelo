package org.fuin.porelo.app.model;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import org.fuin.porelo.contracts.base.Json;
import org.jspecify.annotations.Nullable;

/**
 * An unattended run's time limit, kept in its task's state: what the run was given, and whether it
 * was ended by it. A fleet view reads both; the service sets the limit per phase.
 */
public final class RunLimit {

    /** What the current run was given. */
    public static final String GIVEN = "run-limit.json";

    /**
     * The limit a task's start gave its runs, in minutes, kept apart from the run's own record so a
     * task brought back after a restart of the host keeps it.
     */
    public static final String RECORDED = "run-minutes";

    /** Written when porelo ended the run because its limit passed. */
    static final String ENDED = "ended-by-limit.json";

    /** Begins the name of the file that names a run's client; the run's id ends it. */
    private static final String CLIENT = "run-client-";

    /** Begins the name of the file a run's client writes its exit code to; the run's id ends it. */
    private static final String EXIT = "run-exit-";

    /** In a closed run's record, while its clean-up is still to come. */
    private static final String CLEAN_UP = "cleanUp";

    private static final java.util.regex.Pattern RUN =
            java.util.regex.Pattern.compile("[0-9a-f-]{1,64}");

    /**
     * A run ended by its limit.
     *
     * @param minutes The limit that passed.
     * @param at When porelo ended it, ISO 8601.
     */
    public record Ended(int minutes, String at) {}

    /**
     * The runs this process waits on, by their state directory, each with its id, or empty. The
     * waiter is a process, and a daemon outlives each run it waited on: by its pid alone, a run
     * whose wait ended without closing its limit - a stop at the limit that failed - looked waited
     * on until the daemon restarted.
     */
    private static final java.util.Map<Path, String> WAITING =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** The longest limit a run may be given: the largest number the command line takes. */
    public static final int MOST = Integer.MAX_VALUE;

    private RunLimit() {}

    /**
     * Reads a run's limit as the command line or a call gives it, where every number of a call may
     * be a double.
     *
     * @param given What was given.
     * @return The minutes, or {@code null} when it is no whole number from 1 to {@link #MOST}: zero
     *     or less, a fraction, a number past the bound, a string or a boolean is no limit.
     */
    public static @Nullable Integer wholeMinutes(@Nullable Object given) {
        if (!(given instanceof Number number)) {
            return null;
        }
        final double minutes = number.doubleValue();
        return minutes >= 1 && minutes <= MOST && minutes == Math.rint(minutes)
                ? Integer.valueOf((int) minutes)
                : null;
    }

    /**
     * Says why a run's limit is refused, in the same words on the command line and by the call
     * Start: one of zero ended the run before it began, and one read as another number bounded the
     * agent to something nobody asked for.
     *
     * @param given What was given.
     * @return The refusal, or {@code null} when it is a whole number from 1 up.
     */
    public static @Nullable String refusal(@Nullable Object given) {
        if (wholeMinutes(given) != null) {
            return null;
        }
        return "takes a whole number of minutes from 1 to "
                + MOST
                + ", not "
                + (given instanceof String text ? "'" + text + "'" : given);
    }

    /**
     * Keeps the limit a task's start gave its runs, in its runtime state and in its durable record
     * where it has one.
     *
     * @param states The task's state directories, the runtime one and the durable one.
     * @param minutes The limit.
     * @throws IOException If one that exists cannot be written.
     */
    public static void recordMinutes(java.util.List<Path> states, int minutes) throws IOException {
        for (final Path state : states) {
            if (Files.isDirectory(state)) {
                Files.writeString(state.resolve(RECORDED), Integer.toString(minutes));
            }
        }
    }

    /**
     * Reads the limit a task's start gave its runs.
     *
     * @param states The task's state directories, the runtime one first and the durable one after.
     * @return The minutes of the first that reads, or {@code null} when none is recorded.
     */
    public static @Nullable Integer recordedMinutes(java.util.List<Path> states) {
        for (final Path state : states) {
            try {
                final Integer minutes =
                        wholeMinutes(
                                Long.valueOf(
                                        Files.readString(
                                                        state.resolve(RECORDED),
                                                        StandardCharsets.UTF_8)
                                                .strip()));
                if (minutes != null) {
                    return minutes;
                }
            } catch (IOException | NumberFormatException ex) {
                // Not recorded here: the next one says.
            }
        }
        return null;
    }

    /**
     * Records a run's limit as it starts, and forgets an earlier run's end by its limit.
     *
     * @param state The task's state directory.
     * @param minutes The limit.
     * @throws IOException If it cannot be written.
     */
    public static void started(Path state, int minutes) throws IOException {
        WAITING.put(key(state), "");
        started(state, minutes, Instant.now(), Waiter.current());
    }

    /**
     * Records that this process no longer waits on the run, leaving its limit open: what ends the
     * runs nothing waits on ends it at its deadline.
     *
     * @param state The task's state directory.
     */
    public static void released(Path state) {
        WAITING.remove(key(state));
    }

    /**
     * Records that this process no longer waits on a run, unless it waits on a later one of its
     * task by now.
     *
     * @param state The task's state directory.
     * @param run The run.
     */
    public static void released(Path state, String run) {
        WAITING.remove(key(state), run);
    }

    /**
     * Says whether the task was started again after a run.
     *
     * @param state The task's state directory.
     * @param run The run.
     * @return {@code true} when the record there is another run's.
     */
    public static boolean superseded(Path state, String run) {
        return read(state.resolve(GIVEN)) instanceof Map<?, ?> map
                && map.get("run") instanceof String found
                && !run.equals(found);
    }

    /**
     * Records that a run ended, unless its task was started again: the later run keeps its limit.
     *
     * @param state The task's state directory.
     * @param run The run.
     * @throws IOException If it cannot be written.
     */
    public static void closed(Path state, String run) throws IOException {
        released(state, run);
        if (!superseded(state, run)) {
            close(state);
        }
    }

    /**
     * Records that a run ended and that its clean-up is still to come, unless its task was started
     * again. This process goes on waiting on it, if it did, until it cleaned up.
     *
     * @param state The task's state directory.
     * @param run The run.
     * @param code The exit code its clean-up follows.
     * @throws IOException If it cannot be written.
     */
    public static void closing(Path state, String run, int code) throws IOException {
        if (superseded(state, run)) {
            released(state, run);
            return;
        }
        close(state, record -> record.put(CLEAN_UP, code));
    }

    /**
     * Records that a run's clean-up went through, unless its task was started again.
     *
     * @param state The task's state directory.
     * @param run The run.
     * @throws IOException If it cannot be written.
     */
    public static void cleanedUp(Path state, String run) throws IOException {
        if (!superseded(state, run)) {
            close(state, record -> record.remove(CLEAN_UP));
        }
        // Last: let go with the mark still there, it would be cleaned up a second time.
        released(state, run);
    }

    /**
     * Records that a task is in use again: its last run is ended, and the clean-up that was still
     * to come is not done to it.
     *
     * @param state The task's state directory.
     * @throws IOException If it cannot be written.
     */
    public static void usedAgain(Path state) throws IOException {
        released(state);
        close(state, record -> record.remove(CLEAN_UP));
    }

    /**
     * Records that somebody goes into the task: a clean-up that was still to come is not done to
     * it. A run that still goes on keeps its limit.
     *
     * @param state The task's state directory.
     * @throws IOException If it cannot be written.
     */
    public static void goneInto(Path state) throws IOException {
        if (cleanUp(state) != null) {
            usedAgain(state);
        }
    }

    /**
     * A run that ended and whose clean-up is still to come.
     *
     * @param run The run.
     * @param code The exit code its clean-up follows.
     */
    public record CleanUp(Open run, int code) {}

    /**
     * Returns the task's run whose clean-up is still to come.
     *
     * @param state The task's state directory.
     * @return It, or {@code null} when there is none.
     */
    public static @Nullable CleanUp cleanUp(Path state) {
        if (!(read(state.resolve(GIVEN)) instanceof Map<?, ?> map)
                || !Boolean.TRUE.equals(map.get("closed"))
                || !(map.get(CLEAN_UP) instanceof Number code)) {
            return null;
        }
        final Open run = recorded(state, map);
        return run == null ? null : new CleanUp(run, code.intValue());
    }

    private static Path key(Path state) {
        return state.toAbsolutePath().normalize();
    }

    /**
     * Records a run's limit as it starts: its minutes, the moment they pass, and the process that
     * waits on the run, so that something else can end it when that process is gone.
     *
     * @param state The task's state directory.
     * @param minutes The limit.
     * @param now When the run starts.
     * @param waiter The process waiting on the run.
     * @throws IOException If it cannot be written.
     */
    public static void started(Path state, int minutes, Instant now, Waiter waiter)
            throws IOException {
        started(state, minutes, now, waiter, null);
    }

    /**
     * Records a run as it starts, before its client does, so that a later process can settle it
     * when this one is gone.
     *
     * @param state The task's state directory.
     * @param minutes The limit.
     * @param run What it is settled by.
     * @throws IOException If it cannot be written.
     */
    public static void started(Path state, int minutes, Run run) throws IOException {
        WAITING.put(key(state), run.id());
        started(state, minutes, Instant.now(), Waiter.current(), run);
    }

    /** Public for the tests that use it, which live in another package. */
    public static void started(
            Path state, int minutes, Instant now, Waiter waiter, @Nullable Run run)
            throws IOException {
        Files.deleteIfExists(state.resolve(ENDED));
        forgetExits(state);
        final Map<String, Object> record = new java.util.LinkedHashMap<>();
        record.put("minutes", minutes);
        record.put("until", now.plus(java.time.Duration.ofMinutes(minutes)).toString());
        waiter.putInto(record, "waiter");
        if (run != null) {
            record.put("run", run.id());
            record.put("keep", run.kept());
            if (run.boot() != null) {
                record.put("boot", run.boot());
            }
        }
        write(state.resolve(GIVEN), record);
    }

    /**
     * Records the process that runs a run's client, once it is there.
     *
     * @param state The task's state directory.
     * @param run The run; another run's record is left as it is.
     * @param client The process.
     * @throws IOException If it cannot be written.
     */
    public static void client(Path state, String run, Waiter client) throws IOException {
        if (!(read(state.resolve(GIVEN)) instanceof Map<?, ?> map) || !run.equals(map.get("run"))) {
            return;
        }
        // A file of its own: written into the run's record, it undid a close made meanwhile.
        final Map<String, Object> record = new java.util.LinkedHashMap<>();
        client.putInto(record, "client");
        try {
            replace(state.resolve(CLIENT + run), record);
        } catch (java.nio.file.NoSuchFileException ex) {
            // Removed between the read and the write: no run is left to settle.
        }
    }

    /**
     * What a run is settled by when the process that waited on it is gone.
     *
     * @param id Its id, which no other run of the task has.
     * @param boot The machine's boot it starts in, or {@code null} when that cannot be read.
     * @param kept Whether its task is kept at its end.
     */
    public record Run(String id, @Nullable String boot, boolean kept) {

        /** Refuses an id that cannot be part of a file name. */
        public Run {
            if (!RUN.matcher(id).matches()) {
                throw new IllegalArgumentException("no run's id");
            }
        }
    }

    /**
     * A run that is recorded as not ended.
     *
     * @param run What it is settled by.
     * @param until When its limit passes.
     * @param waiter The process that waits on it.
     * @param client The process that runs its client, or {@code null} while none is recorded.
     */
    public record Open(Run run, Instant until, Waiter waiter, @Nullable Waiter client) {

        /**
         * Says whether something still waits on this run.
         *
         * @param state The task's state directory.
         * @param alive Whether a process still runs.
         * @return {@code true} while its waiter runs and has not let it go.
         */
        public boolean waited(Path state, java.util.function.Predicate<Waiter> alive) {
            // This process knows which runs it still waits on; any other is asked whether it runs.
            return waiter.same(Waiter.current())
                    ? WAITING.containsKey(key(state))
                    : alive.test(waiter);
        }
    }

    /**
     * Returns the task's run that is recorded as not ended, with what settles it.
     *
     * @param state The task's state directory.
     * @return It, or {@code null} when the last run is closed, or its record is missing, cannot be
     *     read or does not say what settles it.
     */
    public static @Nullable Open open(Path state) {
        if (!(read(state.resolve(GIVEN)) instanceof Map<?, ?> map)
                || Boolean.TRUE.equals(map.get("closed"))) {
            return null;
        }
        return recorded(state, map);
    }

    /**
     * Says whether a run's record is closed and still the run's own.
     *
     * @param state The task's state directory.
     * @param run The run.
     * @return {@code true} when it is.
     */
    public static boolean endedRun(Path state, String run) {
        return read(state.resolve(GIVEN)) instanceof Map<?, ?> map
                && run.equals(map.get("run"))
                && Boolean.TRUE.equals(map.get("closed"));
    }

    private static @Nullable Open recorded(Path state, Map<?, ?> map) {
        if (!(map.get("run") instanceof String id)
                || !RUN.matcher(id).matches()
                || !(map.get("keep") instanceof Boolean kept)
                || !(map.get("until") instanceof String until)) {
            return null;
        }
        final Waiter waiter = Waiter.from(map, "waiter");
        if (waiter == null) {
            return null;
        }
        try {
            return new Open(
                    new Run(id, map.get("boot") instanceof String boot ? boot : null, kept),
                    Instant.parse(until),
                    waiter,
                    read(state.resolve(CLIENT + id)) instanceof Map<?, ?> named
                            ? known(Waiter.from(named, "client"))
                            : null);
        } catch (java.time.format.DateTimeParseException ex) {
            return null;
        }
    }

    /** A process read after it ended says no start: another of its pid would be taken for it. */
    private static @Nullable Waiter known(@Nullable Waiter client) {
        return client == null || (client.started() == null && client.ticks() == null)
                ? null
                : client;
    }

    /**
     * Returns the file a run's client writes its exit code to as it ends.
     *
     * @param state The task's state directory.
     * @param run The run's id.
     * @return The file, the run's own: a client that ends late never answers for a later run.
     */
    public static Path exitFile(Path state, String run) {
        return state.resolve(EXIT + run);
    }

    /**
     * Returns the exit code a run's client wrote.
     *
     * @param state The task's state directory.
     * @param run The run's id.
     * @return The code, or {@code null} when none is there or what is there is none.
     */
    public static @Nullable Integer exitCode(Path state, String run) {
        final Path file = exitFile(state, run);
        try {
            if (!Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                    || Files.size(file) > 8) {
                return null;
            }
            final String text = Files.readString(file, StandardCharsets.UTF_8).strip();
            return text.matches("[0-9]{1,3}") ? Integer.valueOf(text) : null;
        } catch (IOException ex) {
            return null;
        }
    }

    private static void forgetExits(Path state) throws IOException {
        if (!Files.isDirectory(state)) {
            return;
        }
        try (java.nio.file.DirectoryStream<Path> exits =
                Files.newDirectoryStream(state, "{" + EXIT + "," + CLIENT + "}*")) {
            for (final Path exit : exits) {
                Files.deleteIfExists(exit);
            }
        }
    }

    /**
     * Records that the run ended, whatever ended it, so that its deadline ends nothing more, and
     * that this process no longer waits on it.
     *
     * <p>Only into a record that is there: a task removed meanwhile has no state directory, and one
     * made again by this write was a removed task's left behind, which refused every later start of
     * its name.
     *
     * @param state The task's state directory.
     * @throws IOException If it cannot be written.
     */
    public static void closed(Path state) throws IOException {
        released(state);
        close(state);
    }

    private static void close(Path state) throws IOException {
        close(state, record -> {});
    }

    private static void close(Path state, java.util.function.Consumer<Map<String, Object>> change)
            throws IOException {
        if (!(read(state.resolve(GIVEN)) instanceof Map<?, ?> map)) {
            return;
        }
        final Map<String, Object> record = new java.util.LinkedHashMap<>();
        map.forEach((key, value) -> record.put(String.valueOf(key), value));
        record.put("closed", true);
        change.accept(record);
        try {
            replace(state.resolve(GIVEN), record);
        } catch (java.nio.file.NoSuchFileException ex) {
            // Removed between the read and the write: nothing is left to close.
        }
    }

    /**
     * Returns the limit of a run whose deadline passed while nothing waits on it: not closed, and
     * its waiter gone. A run ended by its limit whose stop did not go through is still due: only
     * the confirmed stop closes it.
     *
     * @param state The task's state directory.
     * @param now The moment to read the deadline against.
     * @param alive Whether a waiter still runs.
     * @return The minutes the run was given, or {@code null} when nothing is due: a record without
     *     a deadline (written before one was kept) is never due.
     */
    public static @Nullable Integer due(
            Path state, Instant now, java.util.function.Predicate<Waiter> alive) {
        if (!(read(state.resolve(GIVEN)) instanceof Map<?, ?> map)
                || Boolean.TRUE.equals(map.get("closed"))
                || !(map.get("minutes") instanceof Number minutes)
                || !(map.get("until") instanceof String until)
                || !(Waiter.from(map, "waiter") instanceof Waiter waiter)) {
            return null;
        }
        final Instant deadline;
        try {
            deadline = Instant.parse(until);
        } catch (java.time.format.DateTimeParseException ex) {
            return null;
        }
        if (now.isBefore(deadline)) {
            return null;
        }
        // This process knows which runs it still waits on; any other is asked whether it runs.
        final boolean waited =
                waiter.same(Waiter.current())
                        ? WAITING.containsKey(key(state))
                        : alive.test(waiter);
        return waited ? null : Integer.valueOf(minutes.intValue());
    }

    /**
     * Says whether something may still wait on the task's last run: its record is open and its
     * waiter runs. A record that is there and cannot be read, or names no waiter, may be waited on:
     * what cannot be read is no proof that a run ended.
     *
     * @param state The task's state directory.
     * @param alive Whether a waiter still runs.
     * @return {@code false} only when no record is there, it is closed, or its waiter is gone.
     */
    public static boolean mayBeWaitedOn(Path state, java.util.function.Predicate<Waiter> alive) {
        final Path given = state.resolve(GIVEN);
        if (!Files.exists(given, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        if (!(read(given) instanceof Map<?, ?> map)) {
            return true;
        }
        if (Boolean.TRUE.equals(map.get("closed"))) {
            return false;
        }
        if (!(Waiter.from(map, "waiter") instanceof Waiter waiter)) {
            return true;
        }
        // This process knows which runs it still waits on; any other is asked whether it runs.
        return waiter.same(Waiter.current()) ? WAITING.containsKey(key(state)) : alive.test(waiter);
    }

    /**
     * The process waiting on a run, or running its client: its pid, and when it started, so a pid
     * used again is not taken for it.
     *
     * @param pid The process id.
     * @param started When it started, ISO 8601, or {@code null} when the system does not say.
     * @param ticks When it started, in clock ticks since the machine's boot, or {@code null} when
     *     the system does not say. It goes before {@code started}, which another process reads
     *     otherwise once the clock was set.
     */
    public record Waiter(long pid, @Nullable String started, @Nullable Long ticks) {

        /** A process whose start is known by the clock alone. */
        public Waiter(long pid, @Nullable String started) {
            this(pid, started, null);
        }

        /**
         * Returns this process.
         *
         * @return It.
         */
        public static Waiter current() {
            return of(ProcessHandle.current());
        }

        /**
         * Returns a process.
         *
         * @param process Its handle.
         * @return It.
         */
        public static Waiter of(ProcessHandle process) {
            return new Waiter(
                    process.pid(),
                    process.info().startInstant().map(Instant::toString).orElse(null),
                    ticksOf(process.pid()));
        }

        private static @Nullable Waiter from(Map<?, ?> record, String name) {
            if (!(record.get(name + "Pid") instanceof Number pid)) {
                return null;
            }
            return new Waiter(
                    pid.longValue(),
                    record.get(name + "Started") instanceof String started ? started : null,
                    record.get(name + "Ticks") instanceof String ticks
                                    && ticks.matches("[0-9]{1,18}")
                            ? Long.valueOf(ticks)
                            : null);
        }

        private void putInto(Map<String, Object> record, String name) {
            record.put(name + "Pid", pid);
            if (started != null) {
                record.put(name + "Started", started);
            }
            if (ticks != null) {
                record.put(name + "Ticks", ticks.toString());
            }
        }

        /** Field 22 of the process's stat file; a stream, since it reports no size. */
        private static @Nullable Long ticksOf(long pid) {
            final String stat;
            try (java.io.InputStream in = Files.newInputStream(Path.of("/proc/" + pid + "/stat"))) {
                stat = new String(in.readNBytes(4096), StandardCharsets.UTF_8);
            } catch (IOException ex) {
                return null;
            }
            final int name = stat.lastIndexOf(')');
            final String[] fields =
                    name < 0 ? new String[0] : stat.substring(name + 1).strip().split("\\s+");
            return fields.length > 19 && fields[19].matches("[0-9]{1,18}")
                    ? Long.valueOf(fields[19])
                    : null;
        }

        /**
         * Returns whether this process still runs.
         *
         * @return {@code true} when a process of this pid runs and, where both say when it started,
         *     started then.
         */
        public boolean alive() {
            return ProcessHandle.of(pid)
                    .filter(ProcessHandle::isAlive)
                    .map(Waiter::of)
                    .filter(this::startedAs)
                    .isPresent();
        }

        private boolean same(Waiter other) {
            return pid == other.pid() && startedAs(other);
        }

        private boolean startedAs(Waiter found) {
            if (ticks != null && found.ticks() != null) {
                return ticks.equals(found.ticks());
            }
            return started == null || found.started() == null || started.equals(found.started());
        }
    }

    /**
     * Records that porelo ended a run because its limit passed.
     *
     * @param state The task's state directory.
     * @param minutes The limit that passed.
     * @param at When.
     * @throws IOException If it cannot be written.
     */
    public static void ended(Path state, int minutes, Instant at) throws IOException {
        write(state.resolve(ENDED), Map.of("minutes", minutes, "at", at.toString()));
    }

    /**
     * Returns the limit the task's last run was given.
     *
     * @param state The task's state directory.
     * @return Minutes, or 0 when no run recorded one: an attended session, or a task started before
     *     it was recorded.
     */
    public static int minutes(Path state) {
        return read(state.resolve(GIVEN)) instanceof Map<?, ?> map
                        && map.get("minutes") instanceof Number number
                ? number.intValue()
                : 0;
    }

    /**
     * Returns whether the task's last run was ended by its limit.
     *
     * @param state The task's state directory.
     * @return How, or {@code null} when it was not.
     */
    public static @Nullable Ended endedBy(Path state) {
        return read(state.resolve(ENDED)) instanceof Map<?, ?> map
                        && map.get("minutes") instanceof Number number
                        && map.get("at") instanceof String at
                ? new Ended(number.intValue(), at)
                : null;
    }

    private static void write(Path file, Map<String, Object> record) throws IOException {
        Files.createDirectories(file.getParent());
        replace(file, record);
    }

    private static void replace(Path file, Map<String, Object> record) throws IOException {
        final Path written =
                file.resolveSibling(
                        file.getFileName() + "." + java.util.UUID.randomUUID() + ".new");
        try {
            Files.writeString(written, Json.write(record), StandardCharsets.UTF_8);
            Files.move(
                    written,
                    file,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(written);
        }
    }

    private static @Nullable Object read(Path file) {
        try {
            return Files.isRegularFile(file)
                    ? Json.parse(Files.readString(file, StandardCharsets.UTF_8))
                    : null;
        } catch (IOException | RuntimeException ex) {
            // A record that cannot be read says nothing, as one that is missing.
            return null;
        }
    }
}
