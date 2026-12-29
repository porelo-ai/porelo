package org.fuin.porelo.host;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.locks.ReentrantLock;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Spec;

/**
 * The host's hold on its persons' starts: the reasons {@value #LOCK} and {@value #DOWN}, set and
 * taken in each person's own account by {@code porelo host hold-starts} and {@code porelo host
 * release-starts} run as that person, and the host-wide record that the host is down.
 *
 * <p>One root-owned lock file, {@value #LOCK_FILE}, serializes every change of a hold and of the
 * record within the host's program; it is taken once per process and thread, so a step that holds
 * it may call another that takes it.
 */
final class HostStarts {

    /** The lock every change of a person's hold, and of the down record, is made under. */
    static final String LOCK_FILE = "/etc/porelo-host/starts.lock";

    /** The record that the host is down, kept until {@code starts release}; its text is when. */
    static final String DOWN_FILE = "/etc/porelo-host/starts-down";

    /** The reason the host holds while it locks a person. */
    static final String LOCK = "lock";

    /** The reason the host holds while it is down. */
    static final String DOWN = "down";

    /** One step as a person's account. */
    private static final Duration COMMAND = Duration.ofSeconds(60);

    /**
     * The lock is a flock on one file: a second open of it in this process would wait on itself.
     */
    private static final ReentrantLock HERE = new ReentrantLock();

    private final HostFiles files;
    private final ProjectRuntime runtime;
    private final Clock clock;

    HostStarts(HostFiles files, ProjectRuntime runtime, Clock clock) {
        this.files = files;
        this.runtime = runtime;
        this.clock = clock;
    }

    /** How long {@code starts hold} and {@code starts release} wait for the starts lock. */
    private static final Duration WAIT = Duration.ofSeconds(5);

    /** The starts lock could not be made, checked or taken: nothing ran under it. */
    static final class Unavailable extends IOException {
        private static final long serialVersionUID = 1L;

        Unavailable(String message, @org.jspecify.annotations.Nullable Throwable cause) {
            super(message, cause);
        }
    }

    /** What runs under the starts lock. */
    @FunctionalInterface
    interface Locked<T> {
        T run() throws IOException;
    }

    /**
     * Runs something under the starts lock.
     *
     * @param locked What runs.
     * @return Its answer.
     * @throws IOException When the lock cannot be made or taken, or what runs fails.
     */
    <T> T serialized(Locked<T> locked) throws IOException {
        return serialized(null, locked);
    }

    /**
     * Runs something under the starts lock, waiting for it at most the time given.
     *
     * @param wait How long to wait, or {@code null} for as long as it takes.
     * @param locked What runs.
     * @return Its answer.
     * @throws Unavailable When the lock cannot be made, checked or taken in time; nothing ran.
     * @throws IOException When what runs fails.
     */
    <T> T serialized(@org.jspecify.annotations.Nullable Duration wait, Locked<T> locked)
            throws IOException {
        final long until = wait == null ? 0 : System.nanoTime() + wait.toNanos();
        if (wait == null) {
            HERE.lock();
        } else {
            try {
                if (!HERE.tryLock(wait.toNanos(), java.util.concurrent.TimeUnit.NANOSECONDS)) {
                    throw new Unavailable("another run of the host's program holds it", null);
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new Unavailable("interrupted while waiting for it", ex);
            }
        }
        try {
            if (HERE.getHoldCount() > 1) {
                return locked.run();
            }
            final HostConfigurationLock lock;
            try {
                lock =
                        acquire(
                                wait == null
                                        ? null
                                        : Duration.ofNanos(Math.max(0, until - System.nanoTime())));
            } catch (IOException | HostRefusal ex) {
                throw new Unavailable(
                        ex instanceof HostRefusal
                                ? String.valueOf(ex.getMessage())
                                : "it cannot be taken",
                        ex);
            }
            try (lock) {
                return locked.run();
            }
        } finally {
            HERE.unlock();
        }
    }

    private HostConfigurationLock acquire(@org.jspecify.annotations.Nullable Duration wait)
            throws IOException {
        final Path lock = files.path(LOCK_FILE);
        final Path parent =
                java.util.Objects.requireNonNull(lock.getParent(), "The starts lock has a parent");
        if (!files.check(parent, 73, false, true, -1)) files.directories(parent);
        try {
            Files.createFile(
                    lock,
                    PosixFilePermissions.asFileAttribute(
                            PosixFilePermissions.fromString("rw-------")));
            // The mask of the unit that runs it may take more than group and others.
            Files.setAttribute(lock, "unix:mode", 0600);
        } catch (FileAlreadyExistsException ex) {
            // Another of the host's programs made it first.
        }
        files.check(lock, 73, true, false, 0600);
        return wait == null
                ? HostConfigurationLock.acquire(lock, false)
                : HostConfigurationLock.acquire(lock, false, wait, runtime.limits());
    }

    /**
     * Tells whether the host is down: {@code starts hold} recorded it and no {@code starts release}
     * cleared it since.
     *
     * @return Whether the record stands.
     */
    boolean down() {
        return files.check(files.path(DOWN_FILE), 73, false, false, 0600);
    }

    private void recordDown() throws IOException {
        final Path path = files.path(DOWN_FILE);
        files.check(path, 73, false, false, 0600);
        final Path staged =
                ProjectFiles.stagePrivate(
                        path, ProjectFiles.STAGED_PREFIX, clock.instant() + "\n", null);
        try {
            Files.move(
                    staged,
                    path,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    private void clearDown() throws IOException {
        files.remove(DOWN_FILE);
    }

    /**
     * Sets and takes reasons of one person's hold, as that person, in one write that the person's
     * account reads back. A person with no account, or a host without Porelo, has nothing that
     * could start, so nothing is changed.
     *
     * @param login The person.
     * @param set The reasons to set.
     * @param taken The reasons to take.
     * @return Whether the person's hold changed.
     * @throws HostRefusal When the step fails, or answers a hold other than the one asked for.
     */
    boolean change(String login, Set<String> set, Set<String> taken) throws IOException {
        return serialized(
                () -> {
                    final var account = runtime.find(login);
                    if (account == null || !runtime.available("porelo")) {
                        return false;
                    }
                    runtime.require("runuser", "env");
                    final List<String> inner =
                            new ArrayList<>(List.of(runtime.checked("porelo").toString(), "host"));
                    final String verb;
                    if (taken.isEmpty()) {
                        verb = "hold-starts";
                        inner.add(verb);
                        inner.addAll(ordered(set));
                    } else {
                        verb = "release-starts";
                        inner.add(verb);
                        inner.addAll(ordered(taken));
                        for (String reason : ordered(set)) {
                            inner.add("--hold");
                            inner.add(reason);
                        }
                    }
                    final HostPrograms.Result result;
                    try {
                        result =
                                runtime.run(
                                        runtime.switched(account, inner),
                                        new byte[0],
                                        HostPrograms.ENVIRONMENT,
                                        runtime.limits().machines(COMMAND));
                    } catch (IOException ex) {
                        throw new HostRefusal(
                                69,
                                "porelo host "
                                        + verb
                                        + " did not complete ("
                                        + HostPrograms.failureKind(ex)
                                        + ")");
                    }
                    if (result.exitCode() != 0) {
                        throw new HostRefusal(
                                69,
                                "porelo host " + verb + " failed (exit " + result.exitCode() + ")");
                    }
                    return answered(verb, result.output(), set, taken);
                });
    }

    /**
     * Writes and reads back the reasons due for a person before their manager starts: {@value
     * #LOCK} for a locked person, and {@value #DOWN} while the host is down. Nothing is due for an
     * admitted person of a host that is up.
     *
     * @param login The person.
     * @param locked Whether the person's record is locked.
     * @throws HostRefusal When a due reason cannot be written or read back; the manager must not
     *     start then.
     */
    void due(String login, boolean locked) throws IOException {
        serialized(
                () -> {
                    final Set<String> reasons = new java.util.HashSet<>();
                    if (locked) {
                        reasons.add(LOCK);
                    }
                    if (down()) {
                        reasons.add(DOWN);
                    }
                    if (!reasons.isEmpty()) {
                        change(login, reasons, Set.of());
                    }
                    return Boolean.TRUE;
                });
    }

    /**
     * Lifts the lock of a person admitted again, in one write that keeps or adds {@value #DOWN}
     * while the host is down, then runs what marks the person unlocked, both under the starts lock:
     * a {@code starts hold} either finds the person locked and the down already recorded, or finds
     * them admitted.
     *
     * @param login The person.
     * @param admitted Marks the person unlocked; runs only after the lift was read back.
     * @throws HostRefusal When the lift cannot be written or read back; then nothing is marked.
     */
    void admit(String login, Locked<?> admitted) throws IOException {
        serialized(
                () -> {
                    change(login, down() ? Set.of(DOWN) : Set.of(), Set.of(LOCK));
                    admitted.run();
                    return Boolean.TRUE;
                });
    }

    private static List<String> ordered(Set<String> reasons) {
        return List.of(LOCK, DOWN).stream().filter(reasons::contains).toList();
    }

    /** Reads the step's answer: the reasons read back hold every one set and none taken. */
    static boolean answered(String verb, String output, Set<String> set, Set<String> taken) {
        final Object parsed;
        try {
            parsed = HostJson.parse(output.strip());
        } catch (RuntimeException ex) {
            throw new HostRefusal(69, "porelo host " + verb + " answered no hold");
        }
        if (!(parsed instanceof Map<?, ?> answer)
                || !(answer.get("reasons") instanceof List<?> reasons)
                || !(answer.get("changed") instanceof Boolean changed)) {
            throw new HostRefusal(69, "porelo host " + verb + " answered no hold");
        }
        if (!reasons.containsAll(set) || reasons.stream().anyMatch(taken::contains)) {
            throw new HostRefusal(69, "porelo host " + verb + " read the hold back as " + reasons);
        }
        return changed;
    }

    /**
     * {@code starts hold}: under the follow flock, so that no follow runs from here to the down's
     * end, records that the host is down and sets {@value #DOWN} for every recorded person whose
     * lock is not finished, under the starts lock; then, with the starts lock released and the
     * follow flock still held, stops the tasks of every person whose hold was set and read back,
     * and returns only once each one's manager and runtime directory are as before the stop.
     *
     * <p>The locks are taken in the one order every path keeps: the configuration lock (not taken
     * here), the follow flock, the starts lock.
     *
     * @param out Where each person whose hold changed is named.
     * @param err Where each person it failed for is named.
     * @return 0, or 1 when a lock could not be had, or a hold or a stop failed for a person.
     */
    int hold(PrintWriter out, PrintWriter err) throws IOException {
        return hold(out, err, runtime.limits().machines(HostFollow.FOLLOW.plus(WAIT)));
    }

    /**
     * {@code starts hold}, waiting for the follow flock at most the time given.
     *
     * @param out Where each person whose hold changed is named.
     * @param err Where each person it failed for is named.
     * @param follow How long to wait for a follow under way: one whole pass and a margin.
     * @return 0, or 1 when a lock could not be had, or a hold or a stop failed for a person.
     */
    int hold(PrintWriter out, PrintWriter err, Duration follow) throws IOException {
        final HostFollowLock following;
        try {
            following =
                    HostFollowLock.acquire(HostFollowLock.prepare(files), follow, runtime.limits());
        } catch (IOException | HostRefusal ex) {
            err.println(
                    "porelo-host: starts hold: the host's follow lock "
                            + HostFollowLock.PATH
                            + " could not be had ("
                            + ex.getMessage()
                            + "); nobody's hold changed");
            err.flush();
            return 1;
        }
        try (following) {
            // Each with whether a lock or a purge of theirs broke off, which leaves them expired.
            final Map<String, Boolean> held = new java.util.LinkedHashMap<>();
            final int written =
                    timed(
                            "hold",
                            err,
                            () -> {
                                recordDown();
                                boolean failed = false;
                                for (var entry : new HostRecords(files).read().entrySet()) {
                                    final var record = entry.getValue();
                                    // A finished lock holds already, and its manager is stopped.
                                    if (record.locked() && !record.pending()) {
                                        continue;
                                    }
                                    if (each(
                                            "hold",
                                            entry.getKey(),
                                            Set.of(DOWN),
                                            Set.of(),
                                            out,
                                            err)) {
                                        held.put(entry.getKey(), record.pending());
                                    } else {
                                        failed = true;
                                    }
                                }
                                return failed ? 1 : 0;
                            });
            // Outside the starts lock: a release, and the starts-lock users of a follow, wait for
            // the holds' writing alone, never for every person's stop.
            final boolean stopped = stopHeld(held, err);
            return written == 0 && stopped ? 0 : 1;
        }
    }

    /**
     * Stops the tasks of every person whose hold was read back, as the lock step does, and names
     * each person whose stop, hold set again or settling after the manager's stop failed.
     *
     * @return Whether every stop succeeded.
     */
    private boolean stopHeld(Map<String, Boolean> held, PrintWriter err) {
        final var revocations = new HostRevocations(files, runtime);
        boolean stopped = true;
        for (var entry : held.entrySet()) {
            final String login = entry.getKey();
            final List<HostRefusal> errors = new ArrayList<>();
            try {
                final var account = runtime.find(login);
                if (account != null) {
                    revocations.stopHeld(login, account, false, entry.getValue(), errors);
                }
            } catch (HostRefusal error) {
                errors.add(error);
            }
            for (HostRefusal error : errors) {
                err.println("porelo-host: starts hold: " + login + ": " + error.getMessage());
            }
            err.flush();
            stopped &= errors.isEmpty();
        }
        return stopped;
    }

    /**
     * {@code starts release}: clears the record that the host is down, then takes {@value #DOWN}
     * from every recorded person, locked ones too, leaving {@value #LOCK}.
     *
     * @param out Where each person whose hold changed is named.
     * @param err Where each person it failed for is named.
     * @return 0, or 1 when it failed for a person.
     */
    int release(PrintWriter out, PrintWriter err) throws IOException {
        return timed(
                "release",
                err,
                () -> {
                    clearDown();
                    boolean failed = false;
                    for (String login : new HostRecords(files).read().keySet()) {
                        failed |= !each("release", login, Set.of(), Set.of(DOWN), out, err);
                    }
                    return failed ? 1 : 0;
                });
    }

    /** Runs a step under the starts lock, waiting a few seconds; one it cannot have ends 1. */
    private int timed(String verb, PrintWriter err, Locked<Integer> locked) throws IOException {
        try {
            return serialized(runtime.limits().machines(WAIT), locked);
        } catch (Unavailable ex) {
            err.println(
                    "porelo-host: starts "
                            + verb
                            + ": the host's starts lock "
                            + LOCK_FILE
                            + " could not be had ("
                            + ex.getMessage()
                            + "); nobody's hold changed");
            err.flush();
            return 1;
        }
    }

    private boolean each(
            String verb,
            String login,
            Set<String> set,
            Set<String> taken,
            PrintWriter out,
            PrintWriter err)
            throws IOException {
        try {
            if (change(login, set, taken)) {
                out.println((verb.equals("hold") ? "held: " : "released: ") + login);
                out.flush();
            }
            return true;
        } catch (HostRefusal ex) {
            err.println("porelo-host: starts " + verb + ": " + login + ": " + ex.getMessage());
            err.flush();
            return false;
        }
    }

    static CommandLine commandLine(
            HostFiles files, ProjectRuntime runtime, Map<String, String> environment, Clock clock) {
        final HostStarts starts = new HostStarts(files, runtime, clock);
        return new CommandLine(new PoreloHost.Group())
                .addSubcommand("hold", new Step(starts, environment, true))
                .addSubcommand("release", new Step(starts, environment, false));
    }

    /** {@code starts hold} or {@code starts release}: root's, with no options. */
    @Command(mixinStandardHelpOptions = true, exitCodeOnInvalidInput = 64)
    private static final class Step implements Callable<Integer> {
        private final HostStarts starts;
        private final Map<String, String> environment;
        private final boolean hold;
        @Spec private CommandLine.Model.CommandSpec spec;

        private Step(HostStarts starts, Map<String, String> environment, boolean hold) {
            this.starts = starts;
            this.environment = environment;
            this.hold = hold;
        }

        @Override
        public Integer call() throws IOException {
            if (environment.keySet().stream().anyMatch(name -> name.startsWith("SUDO_"))) {
                throw new HostRefusal(
                        65,
                        "starts " + spec.name() + " is root's alone and never runs through sudo");
            }
            final PrintWriter out = spec.commandLine().getOut();
            final PrintWriter err = spec.commandLine().getErr();
            return hold ? starts.hold(out, err) : starts.release(out, err);
        }
    }
}
