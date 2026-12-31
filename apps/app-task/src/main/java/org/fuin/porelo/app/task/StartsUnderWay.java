package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.channels.ClosedByInterruptException;
import java.nio.channels.FileLockInterruptionException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.process.ProcessStarts;
import org.fuin.porelo.core.process.ProgramLog;
import org.fuin.porelo.wire.Directories;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * The starts of this account, whichever process makes them: one record per start, readable by its
 * owner alone, that every other process reads to list, await or stop it.
 *
 * <p>The process that starts writes its own record while the start goes on. What orders the starts
 * among each other - that one is accepted, failed, took another's place, is too old or is deleted -
 * happens under one lock over the folder.
 */
public final class StartsUnderWay {

    /** How long a failed start is listed. */
    static final Duration LISTED = Duration.ofHours(24);

    /** How long a start that is listed no more can still be asked for by its id. */
    static final Duration READABLE = Duration.ofMinutes(10);

    /** How often a start looks whether it is asked to stop, and a stop whether it has ended. */
    static final Duration LOOK = Duration.ofMillis(250);

    /** How long a start that was asked to stop may take to clean up what it made. */
    static final Duration STOP_WAIT = TaskStopper.START_END_WAIT;

    private static final Pattern ID = Pattern.compile("[0-9a-f]{32}");

    private static final String RECORD = ".json";

    private static final String REQUEST = ".stop";

    private static final String LOCK = ".lock";

    /**
     * What a start's records are made with.
     *
     * @param directory Where they lie.
     * @param clock What time it is.
     * @param processes Tells which process is which.
     * @param limits The account's time factors.
     * @param withholding Gives, asked anew for each text, what takes the secrets out of it.
     * @param warnings Where it is said that a record could not be written.
     */
    record Parts(
            Path directory,
            Clock clock,
            ProcessStarts processes,
            LimitFactors limits,
            Supplier<UnaryOperator<String>> withholding,
            PrintWriter warnings) {

        /** The parts on this machine. */
        static Parts of(final PoreloContext context) {
            return new Parts(
                    context.paths().xdg().state().resolve("starts"),
                    Clock.systemUTC(),
                    new ProcessStarts(),
                    context.limits(),
                    () -> {
                        final List<String> values = CredentialWiring.openVaultValues(context);
                        return text -> HelperLogEnd.withheld(text, values);
                    },
                    ProgramLog.writer("the record of a start could not be written"));
        }
    }

    /** What became of a request to stop a start. */
    public enum Outcome {
        /** It ended, and nothing of it is left. */
        STOPPED,
        /** Nothing was under way by that id. */
        ALREADY_OVER,
        /** It could not be ended. */
        NOT_STOPPED
    }

    /**
     * The answer to a request to stop a start.
     *
     * @param outcome What became of it.
     * @param detail Why it was not stopped, else empty.
     */
    public record Stopping(Outcome outcome, String detail) {}

    private final Parts parts;

    /**
     * Constructor.
     *
     * @param parts What the records are made with.
     */
    StartsUnderWay(final Parts parts) {
        this.parts = parts;
    }

    /**
     * Returns the starts of an account.
     *
     * @param context The machine.
     * @return They.
     */
    public static StartsUnderWay of(final PoreloContext context) {
        return new StartsUnderWay(Parts.of(context));
    }

    /**
     * Lists a start of the calling thread from now on: its arguments are accepted.
     *
     * @param described What is started, as far as it is known.
     * @return The start, whose end the caller owes.
     */
    public StartUnderWay begin(final StartEntry.Described described) {
        return begin(described, StartStep.Step.SOURCE);
    }

    /**
     * Lists a start of the calling thread from now on, in the step it begins with.
     *
     * @param described What is started, as far as it is known.
     * @param first The step it is in until it says another, and again when it begins again.
     * @return The start, whose end the caller owes.
     */
    public StartUnderWay begin(final StartEntry.Described described, final StartStep.Step first) {
        final StartUnderWay start =
                new StartUnderWay(this, UUID.randomUUID().toString().replace("-", ""), first);
        start.accepted(described);
        return start;
    }

    /**
     * Returns the starts under way and the failed ones nothing took the place of yet, in the order
     * they were accepted in. A record that does not read is left out.
     *
     * @return They.
     */
    public List<StartEntry> list() {
        final Instant now = parts.clock().instant();
        return all().stream()
                .filter(
                        entry ->
                                entry.state() == StartEntry.State.STARTING
                                        || entry.failed() && !past(entry.endedAt(), LISTED, now))
                .toList();
    }

    /**
     * Finds a start by its id, for ten minutes after it is listed no more too.
     *
     * @param id The id.
     * @return The start, or empty when there is none by that id.
     */
    public Optional<StartEntry> find(final String id) {
        return ID.matcher(id).matches()
                ? all().stream().filter(entry -> entry.id().equals(id)).findFirst()
                : Optional.empty();
    }

    /**
     * Finds the start accepted last for a task, whatever became of it.
     *
     * @param project The project.
     * @param task The task's name in it.
     * @return The start, or empty when none is known.
     */
    public Optional<StartEntry> latest(final String project, final String task) {
        return all().stream()
                .filter(
                        entry ->
                                entry.described().project().equals(project)
                                        && entry.described().task().equals(task))
                .max(Comparator.comparingLong(StartEntry::number));
    }

    /**
     * Asks the process that makes a start to end it, and waits for that end. No process is
     * signalled: the start reads the request itself.
     *
     * @param id The start.
     * @return What became of it.
     * @throws IOException When the request cannot be left.
     * @throws InterruptedException When the waiting thread is interrupted.
     */
    public Stopping stop(final String id) throws IOException, InterruptedException {
        return stop(id, parts.limits().machines(STOP_WAIT));
    }

    /** As the other, waiting for the start's end as long as given. */
    Stopping stop(final String id, final Duration limit) throws IOException, InterruptedException {
        final long until = System.nanoTime() + limit.toNanos();
        if (!underWay(id)) {
            return new Stopping(Outcome.ALREADY_OVER, "");
        }
        final Boolean asked =
                FileLocks.holdingWithin(
                                parts.directory().resolve(LOCK),
                                limit,
                                parts.limits(),
                                () -> {
                                    final StartEntry now = read(record(id));
                                    if (now == null || now.state() != StartEntry.State.STARTING) {
                                        return false;
                                    }
                                    write(request(id), "");
                                    return true;
                                })
                        .orElse(null);
        if (asked == null) {
            return new Stopping(
                    Outcome.NOT_STOPPED, "the records of starts are held by another program");
        }
        while (asked && underWay(id)) {
            if (System.nanoTime() - until > 0) {
                return new Stopping(
                        Outcome.NOT_STOPPED,
                        "the start has not ended within "
                                + limit.toSeconds()
                                + " seconds of being told to; stop it again");
            }
            Thread.sleep(parts.limits().polling(LOOK));
        }
        final StartEntry over = read(record(id));
        if (over == null || !asked) {
            return new Stopping(Outcome.ALREADY_OVER, "");
        }
        if (over.state() == StartEntry.State.STOPPED) {
            return new Stopping(Outcome.STOPPED, "");
        }
        return StartRefusal.START_STOPPED.word().equals(over.reason())
                ? new Stopping(Outcome.NOT_STOPPED, String.join("\n", over.detail()))
                : new Stopping(Outcome.ALREADY_OVER, "");
    }

    /** Read from its record alone: a look at every start may wait for the folder's lock. */
    private boolean underWay(final String id) {
        final StartEntry entry = ID.matcher(id).matches() ? read(record(id)) : null;
        return entry != null && entry.state() == StartEntry.State.STARTING && !left(entry);
    }

    Parts parts() {
        return parts;
    }

    /** Whether somebody asked that a start ends. */
    boolean asked(final String id) {
        return Files.exists(request(id));
    }

    /**
     * Writes an accepted start as the last of all, in the place of the failed ones of the same
     * task.
     *
     * @param accepted Gives the record for its number.
     * @return The record written.
     */
    StartEntry accept(final java.util.function.LongFunction<StartEntry> accepted)
            throws IOException {
        return locked(
                () -> {
                    final List<StartEntry> before = swept();
                    final StartEntry entry =
                            accepted.apply(
                                    1
                                            + before.stream()
                                                    .mapToLong(StartEntry::number)
                                                    .max()
                                                    .orElse(0));
                    for (final StartEntry other : before) {
                        if (other.failed()
                                && other.number() < entry.number()
                                && !other.id().equals(entry.id())
                                && other.described().sameAs(entry.described())) {
                            save(other.replaced(parts.clock().instant()));
                        }
                    }
                    save(entry);
                    return entry;
                });
    }

    /**
     * Writes how a start ended; a failure is listed only where no later start took its place. One
     * that cannot be written leaves no record, which would say for good that the start goes on.
     */
    void end(final StartEntry ended) throws IOException {
        try {
            locked(
                    () -> {
                        final boolean replaced =
                                ended.state() == StartEntry.State.FAILED
                                        && swept().stream().anyMatch(other -> later(other, ended));
                        save(replaced ? ended.replaced(parts.clock().instant()) : ended);
                        return true;
                    });
        } catch (final IOException ex) {
            Files.deleteIfExists(record(ended.id()));
            throw ex;
        }
        Files.deleteIfExists(request(ended.id()));
    }

    private static boolean later(final StartEntry other, final StartEntry entry) {
        return other.number() > entry.number() && other.described().sameAs(entry.described());
    }

    /** Writes a record whole, so no reader sees half of one. */
    void save(final StartEntry entry) throws IOException {
        write(record(entry.id()), Json.write(entry.document()));
    }

    private void write(final Path file, final String text) throws IOException {
        final Path directory = parts.directory();
        final Path staged = Files.createTempFile(directory, ".start-", ".tmp");
        try {
            Files.writeString(staged, text);
            Files.move(
                    staged,
                    file,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    private Path record(final String id) {
        return parts.directory().resolve(id + RECORD);
    }

    private Path request(final String id) {
        return parts.directory().resolve(id + REQUEST);
    }

    /** Every record that reads, a start whose process is gone ended as that, in their order. */
    private List<StartEntry> all() {
        final List<StartEntry> read = entries();
        if (read.stream().noneMatch(this::left)) {
            return read;
        }
        try {
            return locked(this::swept);
        } catch (final IOException ex) {
            // Told as it is, though it cannot be written down.
            final Instant now = parts.clock().instant();
            return read.stream().map(entry -> left(entry) ? entry.gone(now) : entry).toList();
        }
    }

    /** Whether a start is said to go on and its process is gone. */
    private boolean left(final StartEntry entry) {
        return entry.state() == StartEntry.State.STARTING
                && !parts.processes().holds(entry.pid(), entry.processStart());
    }

    /**
     * Ends the starts whose process is gone and deletes what nobody asks for any more; under the
     * lock.
     */
    private List<StartEntry> swept() throws IOException {
        final Instant now = parts.clock().instant();
        final List<StartEntry> judged = new ArrayList<>();
        final List<StartEntry> read = entries();
        for (final StartEntry entry : read) {
            if (left(entry)) {
                final StartEntry gone = entry.gone(now);
                final StartEntry kept =
                        read.stream().anyMatch(other -> later(other, entry))
                                ? gone.replaced(now)
                                : gone;
                save(kept);
                judged.add(kept);
            } else {
                judged.add(entry);
            }
        }
        final List<StartEntry> kept = new ArrayList<>();
        for (final StartEntry entry : judged) {
            if (over(entry, now) && judged.stream().noneMatch(other -> stillNeeds(other, entry))) {
                Files.deleteIfExists(record(entry.id()));
                Files.deleteIfExists(request(entry.id()));
            } else {
                kept.add(entry);
            }
        }
        deleteStaged(now);
        return kept;
    }

    /** Whether a start still under way is older than another, which its failure must not hide. */
    private static boolean stillNeeds(final StartEntry running, final StartEntry ended) {
        return running.state() == StartEntry.State.STARTING && later(ended, running);
    }

    private static boolean over(final StartEntry entry, final Instant now) {
        return switch (entry.state()) {
            case STARTING -> false;
            case FAILED ->
                    entry.replacedAt() == null
                            ? past(entry.endedAt(), LISTED, now)
                            : past(entry.replacedAt(), READABLE, now);
            case SUCCEEDED, STOPPED -> past(entry.endedAt(), READABLE, now);
        };
    }

    private static boolean past(
            final @Nullable Instant since, final Duration limit, final Instant now) {
        return since != null && Duration.between(since, now).compareTo(limit) >= 0;
    }

    /** Deletes what a process that died while it wrote left. */
    private void deleteStaged(final Instant now) throws IOException {
        try (DirectoryStream<Path> staged =
                Files.newDirectoryStream(parts.directory(), ".start-*.tmp")) {
            for (final Path file : staged) {
                try {
                    if (past(Files.getLastModifiedTime(file).toInstant(), READABLE, now)) {
                        Files.deleteIfExists(file);
                    }
                } catch (final NoSuchFileException ex) {
                    // Its writer moved it into place meanwhile.
                }
            }
        }
    }

    private List<StartEntry> entries() {
        final List<Path> files;
        try (Stream<Path> found = Files.list(parts.directory())) {
            files = found.filter(file -> file.toString().endsWith(RECORD)).toList();
        } catch (final IOException | java.io.UncheckedIOException ex) {
            // No start was ever made here, or the folder cannot be read: no start is known.
            return List.of();
        }
        final List<StartEntry> entries = new ArrayList<>();
        for (final Path file : files) {
            final StartEntry entry = read(file);
            if (entry != null) {
                entries.add(entry);
            }
        }
        entries.sort(Comparator.comparingLong(StartEntry::number));
        return entries;
    }

    /** Reads one record; what does not read, or names another start than its file, is none. */
    private static @Nullable StartEntry read(final Path file) {
        try {
            final StartEntry entry = StartEntry.of(Json.parse(Files.readString(file)));
            return entry != null
                            && ID.matcher(entry.id()).matches()
                            && file.endsWith(entry.id() + RECORD)
                    ? entry
                    : null;
        } catch (final IOException | RuntimeException ex) {
            return null;
        }
    }

    /**
     * Runs under the folder's lock. A stop's interrupt on the start's own thread neither breaks it
     * off nor is lost.
     */
    private <T> T locked(final FileLocks.Locked<T> run) throws IOException {
        // Before the lock's file, whose own folder would be one that others read.
        Directories.create(
                parts.directory(),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        boolean interrupted = Thread.interrupted();
        try {
            while (true) {
                try {
                    return FileLocks.holding(parts.directory().resolve(LOCK), run);
                } catch (final FileLockInterruptionException | ClosedByInterruptException ex) {
                    Thread.interrupted();
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
