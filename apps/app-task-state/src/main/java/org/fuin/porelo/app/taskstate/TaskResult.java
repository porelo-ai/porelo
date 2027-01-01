package org.fuin.porelo.app.taskstate;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.base.JsonException;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.runtime.ContainerException;
import org.fuin.porelo.runtime.container.FileRead;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * The one file a task hands back at its end, taken from the box its agent writes it into and kept
 * on the host, bounded, until the next start of its name.
 *
 * <p>The box is the only part mounted into the task. What was taken lives beside it, where the
 * agent cannot reach, and is answered after the container is gone and after the task is removed.
 *
 * <p>Where the task's runtime shares no folder with this machine, the box is a folder in the task
 * and stays empty here: the file is then fetched out of the running task, and goes through the same
 * checks. A task that does not run hands back nothing more; what was kept of it stays.
 *
 * @param paths The machine's roots.
 * @param fetch Fetches the file of such a task, or {@code null} for a reader that only answers what
 *     is kept.
 */
public record TaskResult(PoreloPaths paths, @Nullable Fetch fetch) {

    /** Reads the file of a task whose box is not on this machine. */
    @FunctionalInterface
    public interface Fetch {

        /**
         * Reads it as the agent.
         *
         * @param container The task.
         * @param path The file in the task.
         * @param most The most bytes read.
         * @param target A new file of this account's.
         * @return How it ended, or {@code null} when the task does not run.
         * @throws IOException When that cannot be told.
         */
        @Nullable FileRead read(String container, String path, long most, Path target)
                throws IOException;
    }

    /**
     * Constructor for a reader that fetches nothing.
     *
     * @param paths The machine's roots.
     */
    public TaskResult(final PoreloPaths paths) {
        this(paths, null);
    }

    /**
     * Returns the results of a machine's tasks, each fetched from where it is.
     *
     * @param context The machine.
     * @return The results.
     */
    public static TaskResult of(final PoreloContext context) {
        return new TaskResult(
                context.paths(),
                (container, path, most, target) ->
                        switch (context.containers().runs(container)) {
                            case RUNS -> context.files().read(container, path, most, target);
                            case ENDED -> null;
                            case UNANSWERED ->
                                    throw new IOException(
                                            "the container runtime did not say whether the task"
                                                    + " runs");
                        });
    }

    /** Where the box appears inside the container. */
    public static final String MOUNT = "/run/porelo/result";

    /** The most bytes a handed-back file may have. */
    public static final int MOST = 1024 * 1024;

    /** The most UTF-8 bytes of a result file's name. */
    public static final int MOST_NAME = 255;

    private static final int MOST_RECORD = 4 * 1024;

    private static final String NAME = "name";

    private static final String BOX = "box";

    private static final String RECORD = "taken.json";

    private static final String CONTENT = "taken";

    private static final String HELD = "held";

    /** Says that the box is a folder in the task and not on this machine. */
    private static final String FETCHED = "fetched";

    /** Why the file could not be fetched before the task's stop, while that is so. */
    private static final String UNFETCHED = "unfetched";

    private static final String LOCK = "result.lock";

    /** Why a task has handed back its file, or why not. */
    public enum State {
        /** Taken whole, as UTF-8 text. */
        HANDED("handed"),
        /** No file of that name was there. */
        MISSING("missing"),
        /** Larger than {@link #MOST}. */
        TOO_LARGE("too-large"),
        /** Not a regular file, not readable by the host, or not text. */
        UNREADABLE("unreadable");

        private final String wire;

        State(final String wire) {
            this.wire = wire;
        }

        /**
         * Returns the spelling an interface reads.
         *
         * @return The state's word.
         */
        public String wire() {
            return wire;
        }

        static @Nullable State of(final String wire) {
            for (final State state : values()) {
                if (state.wire.equals(wire)) return state;
            }
            return null;
        }
    }

    /**
     * What was taken from a task.
     *
     * @param name The file's name, as its start gave it.
     * @param state Whether it was handed back, or why not.
     * @param bytes Its size: what was read, or for one too large the size its attributes give; for
     *     one fetched from the task one byte more than {@link #MOST}, as no more of it is read.
     */
    public record Taken(String name, State state, long bytes) {

        /**
         * Returns it as an interface reads it.
         *
         * @return Name, state and bytes.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("name", name);
            map.put("state", state.wire());
            map.put("bytes", bytes);
            return map;
        }
    }

    /**
     * What a reader is answered.
     *
     * @param taken What was taken, or {@code missing} while nothing was.
     * @param content The text, only when it was handed back.
     * @param takenAt When the content answered was taken, RFC 3339 UTC; only with a content.
     * @param found What a take on request found when it found no file to hand back and an earlier
     *     handed file is answered; {@code null} otherwise. Never kept.
     */
    public record Answer(
            Taken taken,
            @Nullable String content,
            @Nullable String takenAt,
            @Nullable State found) {

        /**
         * An answer with no take time and no finding of a take on request.
         *
         * @param taken What was taken.
         * @param content The text, only when it was handed back.
         */
        public Answer(final Taken taken, final @Nullable String content) {
            this(taken, content, null, null);
        }
    }

    /**
     * What the record keeps beside what was taken: when its content was taken, and whether the take
     * was final, a declared end's, which no later take replaces, and whether it is of an earlier
     * run, which the next take of this one replaces whatever it finds.
     */
    private record Kept(Taken taken, @Nullable String takenAt, boolean last, boolean earlier) {}

    /**
     * Says why a name cannot be a result file's, or {@code null} when it can.
     *
     * @param name The name a start was given.
     * @return The refusal, a sentence; {@code null} for a name that is one file's.
     */
    public static @Nullable String refusal(final @Nullable String name) {
        return name == null ? null : refusal(name, "a result file");
    }

    /**
     * Says why a name cannot be one file's in a directory a task is given, or {@code null} when it
     * can: what a result file's name is held to, for any file of a task's.
     *
     * @param name The name.
     * @param what What the file is, as a sentence names it, such as "a given file".
     * @return The refusal, a sentence; {@code null} for a name that is one file's.
     */
    static @Nullable String refusal(final String name, final String what) {
        if (name.isEmpty()) return what + " needs a name";
        if (name.equals(".") || name.equals("..")) return "'" + name + "' names no file";
        if (name.contains("/")) return what + " is named without a directory";
        if (name.codePoints().anyMatch(Character::isISOControl)) {
            return what + "'s name holds no control character";
        }
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(name)) {
            return what + "'s name is UTF-8 text";
        }
        if (name.getBytes(StandardCharsets.UTF_8).length > MOST_NAME) {
            return what + "'s name has at most " + MOST_NAME + " bytes";
        }
        return null;
    }

    private Path directory(final String container) {
        if (!named(container)) {
            throw new IllegalArgumentException("no task's name: " + container);
        }
        return paths.tasks().result(container);
    }

    /**
     * Tells whether a name is one a task's results are kept under: a task's container name, one
     * path element of letters, digits, {@code _}, {@code .} and {@code -}.
     *
     * @param container The name as given.
     * @return {@code true} for a task's name; a name with a directory part is none.
     */
    public static boolean named(final String container) {
        return org.fuin.porelo.core.project.ContainerName.isTask(container)
                && container.matches("[A-Za-z0-9_.-]{1,64}")
                && !container.contains("..");
    }

    /**
     * Makes the task's box for the file it is to hand back, forgetting whatever an earlier task of
     * the same name left.
     *
     * @param container The task, being made now.
     * @param name The file's name.
     * @throws IOException Making it failed.
     */
    public void prepare(final String container, final String name) throws IOException {
        final String refused = refusal(name);
        if (refused != null) throw new IllegalArgumentException(refused);
        forget(container);
        final Path directory = directory(container);
        Directories.create(directory.getParent());
        Files.createDirectory(
                directory,
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
        staged(directory, NAME, name.getBytes(StandardCharsets.UTF_8));
        final Path box = Files.createDirectory(directory.resolve(BOX));
        // Open: the agent is another user than the account, a subordinate id under rootless podman;
        // only the box is mounted, and the directory around it keeps every other account out.
        Files.setPosixFilePermissions(box, PosixFilePermissions.fromString("rwxrwxrwx"));
    }

    /**
     * Returns whether the task has a box to mount.
     *
     * @param container The task.
     * @return {@code true} when its start named a file and its box is a directory.
     */
    public boolean hasBox(final String container) {
        return name(container) != null
                && Files.isDirectory(directory(container).resolve(BOX), LinkOption.NOFOLLOW_LINKS);
    }

    /**
     * Notes that the task's box is a folder in the task, which shares none with this machine.
     *
     * @param container The task, being made now.
     * @throws IOException Noting it failed.
     */
    void fetched(final String container) throws IOException {
        staged(directory(container), FETCHED, new byte[0]);
    }

    /**
     * Tells whether the task's file is fetched out of the task, which only works while it runs.
     *
     * @param container The task.
     * @return {@code true} when its box is not on this machine.
     */
    public boolean isFetched(final String container) {
        return named(container)
                && Files.isRegularFile(
                        directory(container).resolve(FETCHED), LinkOption.NOFOLLOW_LINKS);
    }

    /**
     * Returns the host path of the task's box.
     *
     * @param container The task.
     * @return The directory mounted at {@link #MOUNT}.
     */
    public Path box(final String container) {
        return directory(container).resolve(BOX);
    }

    /**
     * Returns the name of the file the task is to hand back.
     *
     * @param container The task.
     * @return The name, or {@code null} when its start named none.
     */
    public @Nullable String name(final String container) {
        final Path directory = directory(container);
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return null;
        final byte[] bytes = bounded(directory.resolve(NAME), MOST_NAME + 1);
        if (bytes == null || bytes.length > MOST_NAME) return null;
        final String name = text(bytes);
        return name == null || refusal(name) != null ? null : name;
    }

    /**
     * Takes the file from the task's box, at an end that is not a declared one: a run's end, a
     * stop, a removal or a listing that finds the agent ended. A newer file handed since replaces
     * the one kept; a take that finds no file to hand back keeps an earlier handed one; nothing
     * replaces the file taken when the task said it was done.
     *
     * <p>Moved out of the box first, into a directory the agent cannot reach, and only then looked
     * at: a file it swaps for a link or a pipe while the host reads it is never followed and never
     * opened. Moved back afterwards, unless the agent wrote a new one meanwhile.
     *
     * @param container The task.
     * @return What was taken, or {@code null} when its start named no file.
     * @throws IOException Keeping what was taken failed.
     */
    public @Nullable Taken take(final String container) throws IOException {
        final Answer answer = taking(container, false);
        return answer == null ? null : answer.taken();
    }

    /**
     * Takes the file at the end of a run as {@link #take} does, and says when what is there can
     * never be handed back, whatever was kept earlier.
     *
     * @param container The task.
     * @return What a person is told, or {@code null} when there is nothing to say.
     * @throws IOException Keeping what was taken failed.
     */
    public @Nullable String takeAtEnd(final String container) throws IOException {
        final Answer answer = taking(container, false);
        if (answer == null) return null;
        final State found = answer.found() != null ? answer.found() : answer.taken().state();
        final String name = answer.taken().name();
        final boolean fetched = isFetched(container);
        final Path file = fetched ? inTask(name) : box(container).resolve(name);
        if (found != State.TOO_LARGE && found != State.UNREADABLE
                || !fetched && !Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        return "The result of "
                + container
                + " could not be saved: "
                + name
                + (found == State.TOO_LARGE
                        ? " is larger than 1 MiB"
                        : " is not a readable text file")
                + ". "
                + there(container, file)
                + ". The next run can overwrite it.";
    }

    /**
     * Fetches the file of a task that is about to be stopped or removed, and notes that it was not
     * until it was: the note outlives this program, for a removal that comes later.
     *
     * @param container The task, running, its box not on this machine.
     * @return What a person is told of a file that can never be kept, or {@code null}; what was not
     *     fetched is what {@link #unfetched} answers then.
     * @throws IOException Noting it failed.
     */
    public @Nullable String fetchAtEnd(final String container) throws IOException {
        noteUnfetched(directory(container), "the task had ended");
        try {
            return takeAtEnd(container);
        } catch (final IOException | RuntimeException ex) {
            // Noted with its cause.
            return null;
        }
    }

    /**
     * Says why the last fetch of a task's file failed, as long as none succeeded since.
     *
     * @param container The task.
     * @return Why, or {@code null} when nothing is known to be missing; always so for a task whose
     *     box is on this machine.
     */
    public @Nullable String unfetched(final String container) {
        if (!isFetched(container)) return null;
        final Path note = directory(container).resolve(UNFETCHED);
        if (!Files.exists(note, LinkOption.NOFOLLOW_LINKS)) return null;
        final byte[] why = bounded(note, MOST_RECORD);
        return why == null || why.length == 0
                ? "the cause could not be written down, as on a full disk"
                : new String(why, StandardCharsets.UTF_8).replaceAll("\\p{Cntrl}+", " ");
    }

    /**
     * Takes the file as the task declares its end: final for this run, so no later take replaces
     * it; with no file to hand back, the earlier handed one is kept as the final one.
     *
     * @param container The task.
     * @return What was taken, or {@code null} when its start named no file.
     * @throws IOException Keeping what was taken failed.
     */
    public @Nullable Taken takeFinal(final String container) throws IOException {
        final Answer answer = taking(container, true);
        return answer == null ? null : answer.taken();
    }

    /**
     * Takes the file on a reader's request, while the task runs or after it ended, as long as its
     * box is there, and answers what is kept then: the newest file handed back, unless the task
     * declared its end. A take that finds no file to hand back while an earlier one is answered
     * says what it found.
     *
     * @param container The task.
     * @return The answer, as {@link #answer} gives it with what this take found; {@code null} when
     *     its start named no file and nothing of it is kept.
     * @throws IOException Keeping what was taken failed.
     */
    public @Nullable Answer takeNow(final String container) throws IOException {
        if (!named(container)) return null;
        final Answer taken = taking(container, false);
        return taken != null ? taken : answer(container);
    }

    /**
     * Takes the file as a listing does that finds a task's agent ended: a take that is not final,
     * so it takes again unless the file kept is the final one, taken when the task declared its
     * end.
     *
     * @param container The task.
     * @return What was taken, now or before, or {@code null} when its start named no file.
     * @throws IOException Keeping what was taken failed.
     */
    public @Nullable Taken takeOnce(final String container) throws IOException {
        final Kept before = kept(container);
        return before != null && before.last() ? before.taken() : take(container);
    }

    private @Nullable Answer taking(final String container, final boolean last) throws IOException {
        try {
            return takingNoted(container, last);
        } catch (final IOException | RuntimeException ex) {
            if (isFetched(container)) {
                final Throwable cause = ex.getCause();
                final String detail = cause == null ? null : cause.getMessage();
                noteUnfetched(
                        directory(container),
                        ex.getMessage() + (detail == null ? "" : ": " + detail));
            }
            throw ex;
        }
    }

    /**
     * Notes that the file was not fetched, until a fetch succeeds. Where nothing can be written, as
     * on a full disk, the note is a second name of a file that is there, and says no cause.
     */
    private static void noteUnfetched(final Path directory, final String why) throws IOException {
        try {
            staged(directory, UNFETCHED, why.getBytes(StandardCharsets.UTF_8));
        } catch (final IOException ex) {
            final Path note = directory.resolve(UNFETCHED);
            if (!Files.exists(note, LinkOption.NOFOLLOW_LINKS)) {
                Files.createLink(note, directory.resolve(FETCHED));
            }
        }
    }

    private @Nullable Answer takingNoted(final String container, final boolean last)
            throws IOException {
        final Path directory = directory(container);
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return null;
        return locked(
                        directory,
                        () -> {
                            final String name = name(container);
                            final Kept before = kept(container);
                            if (name == null || before != null && before.last()) {
                                Files.deleteIfExists(directory.resolve(UNFETCHED));
                                return java.util.Optional.ofNullable(
                                        before == null ? null : answered(container, before, null));
                            }
                            final Kept handed =
                                    before != null && before.taken().state() == State.HANDED
                                            ? before
                                            : null;
                            final byte[] earlier =
                                    handed == null
                                            ? null
                                            : bounded(directory.resolve(CONTENT), MOST + 1);
                            final boolean replaced = before != null && before.earlier();
                            final Taken now =
                                    isFetched(container)
                                            ? fromTask(container, directory, name)
                                            : fromBox(directory, name);
                            if (now == null) {
                                // Nothing can be fetched any more: what was kept stays.
                                return java.util.Optional.ofNullable(
                                        before == null ? null : answered(container, before, null));
                            }
                            final Kept kept;
                            final State found;
                            if (now.state() != State.HANDED && handed != null && !replaced) {
                                // Nothing usable now: the earlier handed file stays, untouched.
                                kept = new Kept(handed.taken(), handed.takenAt(), last, false);
                                found = now.state();
                            } else if (now.state() != State.HANDED) {
                                Files.deleteIfExists(directory.resolve(CONTENT));
                                kept = new Kept(now, null, last, false);
                                found = null;
                            } else {
                                final byte[] content =
                                        bounded(directory.resolve(CONTENT), MOST + 1);
                                final String at =
                                        handed != null
                                                        && handed.takenAt() != null
                                                        && earlier != null
                                                        && content != null
                                                        && java.util.Arrays.equals(earlier, content)
                                                ? handed.takenAt()
                                                : takenAfter(handed);
                                kept = new Kept(now, at, last, false);
                                found = null;
                            }
                            if (!kept.equals(before)) {
                                try {
                                    staged(
                                            directory,
                                            RECORD,
                                            Json.write(recordOf(kept))
                                                    .getBytes(StandardCharsets.UTF_8));
                                } catch (IOException | RuntimeException ex) {
                                    if (now.state() == State.HANDED) {
                                        restore(directory, earlier, ex);
                                    }
                                    throw ex;
                                }
                            }
                            Files.deleteIfExists(directory.resolve(UNFETCHED));
                            return java.util.Optional.of(answered(container, kept, found));
                        })
                .orElse(null);
    }

    /** What a task hands back could not be kept, and is still where it was. */
    public static final class NotKept extends IOException {

        private static final long serialVersionUID = 1L;

        /** Where the file is, on this machine. */
        private final transient Path file;

        NotKept(final IOException cause, final Path file) {
            super(cause.getMessage(), cause);
            this.file = file;
        }

        /**
         * Returns where the file is.
         *
         * @return Its path on this machine.
         */
        public Path file() {
            return file;
        }

        /**
         * Returns what a person is told who goes into the task and gets a shell alone.
         *
         * @param container The task.
         * @return The sentences.
         */
        public String onlyShell(final String container) {
            return "The result of the last run of "
                    + container
                    + " could not be saved, so this is only a shell: "
                    + getMessage()
                    + ". The file is "
                    + MOUNT
                    + "/"
                    + file.getFileName()
                    + ". Fix that, then leave and attach again.";
        }

        /**
         * Returns what is told of the file where the task comes back without its agent.
         *
         * @param container The task.
         * @return The sentences.
         */
        public String unsaved(final String container) {
            return "The result of the last run of "
                    + container
                    + " could not be saved: "
                    + getMessage()
                    + where(container);
        }

        /**
         * Returns why the task was not started.
         *
         * @param container The task.
         * @return The sentences.
         */
        public String refused(final String container) {
            return "The result of the last run of "
                    + container
                    + " could not be saved, so "
                    + container
                    + " was not started: "
                    + getMessage()
                    + ". Fix that and start again"
                    + where(container);
        }

        private String where(final String container) {
            return ". " + there(container, file).replaceFirst("^It", "The file");
        }
    }

    private static Path inTask(final String name) {
        return Path.of(MOUNT, name);
    }

    private static String there(final String container, final Path file) {
        return file.startsWith(MOUNT)
                ? "It is still there, in the task " + container + ": " + file
                : "It is still there, on the machine " + container + " runs on: " + file;
    }

    /**
     * Takes the file as {@link #take} does before an agent runs in the task again, which may write
     * over it.
     *
     * @param container The task, in which no agent runs.
     * @throws NotKept When a file is there and could not be kept; a failure with none to lose is
     *     none.
     */
    public void keepBeforeAgent(final String container) throws NotKept {
        try {
            take(container);
        } catch (final IOException ex) {
            final String name = name(container);
            if (name != null && isFetched(container)) {
                // Whether one is there is just what could not be told.
                throw new NotKept(ex, inTask(name));
            }
            final Path file = name == null ? null : box(container).resolve(name);
            if (file != null && unkept(container, file)) throw new NotKept(ex, file);
        }
    }

    /** Whether a file could be handed back and is not what is kept already. */
    private boolean unkept(final String container, final Path file) {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return false;
        final byte[] there = bounded(file, MOST + 1);
        if (there == null || there.length > MOST || !readable(there)) return false;
        final Kept before = kept(container);
        return before == null
                || before.taken().state() != State.HANDED
                || !java.util.Arrays.equals(
                        there, bounded(directory(container).resolve(CONTENT), MOST + 1));
    }

    /**
     * Holds the result lock in a task's result folder that must be there: a lock that made its
     * folder made a removed task's result again when the removal came between a look and the lock.
     *
     * @param <T> What it answers.
     * @param directory The task's result folder.
     * @param locked What runs.
     * @return Its answer; empty when the folder is gone.
     * @throws IOException Locking, reading or writing failed.
     */
    private static <T> java.util.Optional<T> locked(
            final Path directory, final FileLocks.Locked<java.util.Optional<T>> locked)
            throws IOException {
        try {
            return FileLocks.holdingInside(directory.resolve(LOCK), locked);
        } catch (NoSuchFileException ex) {
            if (Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) throw ex;
            return java.util.Optional.empty();
        }
    }

    /**
     * Puts back the content kept before a take whose record could not be written, so the content
     * never goes under another take's record; with nothing handed before, there is none.
     */
    private static void restore(
            final Path directory, final byte @Nullable [] earlier, final Exception failure) {
        try {
            if (earlier == null || earlier.length > MOST) {
                Files.deleteIfExists(directory.resolve(CONTENT));
            } else {
                staged(directory, CONTENT, earlier);
            }
        } catch (IOException | RuntimeException ex) {
            failure.addSuppressed(ex);
        }
    }

    private static final java.time.format.DateTimeFormatter TAKEN_AT =
            java.time.format.DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'")
                    .withZone(java.time.ZoneOffset.UTC);

    /**
     * Returns the time of a new take, in milliseconds, and later than the file kept: two different
     * files taken within one millisecond, or under a clock set back, still have times of their own.
     */
    private static String takenAfter(final @Nullable Kept handed) {
        java.time.Instant at =
                java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        final String keptAt = handed == null ? null : handed.takenAt();
        if (keptAt != null) {
            final java.time.Instant kept = java.time.Instant.parse(keptAt);
            if (!at.isAfter(kept)) {
                at = kept.truncatedTo(java.time.temporal.ChronoUnit.MILLIS).plusMillis(1);
            }
        }
        return TAKEN_AT.format(at);
    }

    private static Map<String, Object> recordOf(final Kept kept) {
        final Map<String, Object> record = new LinkedHashMap<>(kept.taken().asMap());
        if (kept.takenAt() != null) record.put("takenAt", kept.takenAt());
        if (kept.last()) record.put("final", true);
        if (kept.earlier()) record.put("earlier", true);
        return record;
    }

    /** Fetches the file out of the running task; {@code null} when it does not run. */
    private @Nullable Taken fromTask(
            final String container, final Path directory, final String name) throws IOException {
        if (fetch == null) return null;
        final Path held = directory.resolve(HELD);
        deleteTree(held);
        try {
            // New each time, and this account's alone before a byte of it is there.
            Files.createFile(
                    held,
                    PosixFilePermissions.asFileAttribute(
                            PosixFilePermissions.fromString("rw-------")));
            final FileRead read;
            try {
                read = fetch.read(container, inTask(name).toString(), MOST + 1L, held);
            } catch (ContainerException | CommandException ex) {
                throw new IOException("it could not be read in the task", ex);
            }
            if (read == null) return null;
            return switch (read.outcome()) {
                case READ -> read(directory, held, name);
                case MISSING -> new Taken(name, State.MISSING, 0);
                case LINKED, NOT_A_FILE -> new Taken(name, State.UNREADABLE, 0);
                case FAILED -> {
                    if (read.exitCode() == REFUSED_TO_AGENT) {
                        yield new Taken(name, State.UNREADABLE, 0);
                    }
                    throw new IOException(
                            "reading it in the task ended with exit code " + read.exitCode());
                }
            };
        } finally {
            deleteTree(held);
        }
    }

    /** The read's exit code for a file there that the agent itself may not open. */
    private static final int REFUSED_TO_AGENT = 1;

    private Taken fromBox(final Path directory, final String name) throws IOException {
        final Path box = directory.resolve(BOX);
        if (!Files.exists(box, LinkOption.NOFOLLOW_LINKS)) return new Taken(name, State.MISSING, 0);
        if (!Files.isDirectory(box, LinkOption.NOFOLLOW_LINKS)) {
            return new Taken(name, State.UNREADABLE, 0);
        }
        final Path file = box.resolve(name);
        final Path held = directory.resolve(HELD);
        deleteTree(held);
        try {
            Files.move(file, held, StandardCopyOption.ATOMIC_MOVE);
        } catch (NoSuchFileException ex) {
            return new Taken(name, State.MISSING, 0);
        } catch (IOException ex) {
            // Not taken, though it may be read: never called unusable. A directory always is.
            if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw ex;
            return new Taken(name, State.UNREADABLE, 0);
        }
        try {
            return read(directory, held, name);
        } finally {
            putBack(held, file);
        }
    }

    /**
     * Puts a taken file back into the box, unless the agent wrote another there meanwhile, which
     * stays: a rename would replace it, a link refuses a name that exists.
     *
     * @param held Where the taken file is.
     * @param file Its place in the box.
     * @throws IOException What is held cannot be deleted.
     */
    public static void putBack(final Path held, final Path file) throws IOException {
        putBack(held, file, Files::createLink);
    }

    /** Makes a hard link: the step a put-back tries first. */
    @FunctionalInterface
    interface Linking {

        /**
         * Links a file under a second name.
         *
         * @param link The new name.
         * @param existing The file.
         * @throws IOException The link was refused.
         */
        void link(Path link, Path existing) throws IOException;
    }

    static void putBack(final Path held, final Path file, final Linking linking)
            throws IOException {
        try {
            if (Files.isDirectory(held, LinkOption.NOFOLLOW_LINKS)) {
                // A directory cannot be linked; moved without replacing, it is refused by a name
                // that exists but for the moment between the look and the rename.
                Files.move(held, file);
                return;
            }
            linking.link(file, held);
        } catch (FileAlreadyExistsException | NoSuchFileException ex) {
            // The agent wrote another meanwhile; or there is nothing to put back.
        } catch (IOException | UnsupportedOperationException ex) {
            // The link refused, as protected_hardlinks refuses the account a link to a file the
            // agent's subordinate id owns: moved back without replacing, so a file the agent wrote
            // meanwhile stays but for the moment between the look and the rename.
            try {
                Files.move(held, file);
            } catch (IOException notMoved) {
                // The agent wrote another meanwhile, or the box is gone: the host keeps what it
                // took.
            }
        }
        deleteTree(held);
    }

    private Taken read(final Path directory, final Path held, final String name)
            throws IOException {
        final BasicFileAttributes attributes;
        try {
            attributes =
                    Files.readAttributes(
                            held, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException ex) {
            return new Taken(name, State.UNREADABLE, 0);
        }
        if (!attributes.isRegularFile()) return new Taken(name, State.UNREADABLE, 0);
        final byte[] bytes;
        try (InputStream input = Files.newInputStream(held, LinkOption.NOFOLLOW_LINKS)) {
            bytes = input.readNBytes(MOST + 1);
        } catch (IOException ex) {
            return new Taken(name, State.UNREADABLE, attributes.size());
        }
        if (bytes.length > MOST || attributes.size() > MOST) {
            return new Taken(name, State.TOO_LARGE, Math.max(attributes.size(), bytes.length));
        }
        if (!readable(bytes)) {
            return new Taken(name, State.UNREADABLE, bytes.length);
        }
        staged(directory, CONTENT, bytes);
        return new Taken(name, State.HANDED, bytes.length);
    }

    /**
     * Returns what was taken from the task.
     *
     * @param container The task.
     * @return It, or {@code null} when nothing was taken since its start.
     */
    public @Nullable Taken taken(final String container) {
        final Kept kept = kept(container);
        return kept == null ? null : kept.taken();
    }

    private @Nullable Kept kept(final String container) {
        final Path directory = directory(container);
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return null;
        final byte[] bytes = bounded(directory.resolve(RECORD), MOST_RECORD + 1);
        if (bytes == null || bytes.length > MOST_RECORD) return null;
        final String text = text(bytes);
        if (text == null) return null;
        try {
            if (Json.parseExact(text) instanceof Map<?, ?> fields
                    && fields.get("name") instanceof String name
                    && refusal(name) == null
                    && fields.get("state") instanceof String word
                    && State.of(word) instanceof State state
                    && org.fuin.porelo.wire.WholeNumbers.whole(fields.get("bytes"))
                            instanceof java.util.OptionalLong size
                    && size.isPresent()
                    && size.getAsLong() >= 0) {
                final String takenAt =
                        fields.get("takenAt") instanceof String at && instant(at) ? at : null;
                return new Kept(
                        new Taken(name, state, size.getAsLong()),
                        takenAt,
                        Boolean.TRUE.equals(fields.get("final")),
                        Boolean.TRUE.equals(fields.get("earlier")));
            }
        } catch (JsonException ex) {
            return null;
        }
        return null;
    }

    private static boolean instant(final String text) {
        try {
            java.time.Instant.parse(text);
            return text.endsWith("Z");
        } catch (java.time.format.DateTimeParseException ex) {
            return false;
        }
    }

    /**
     * Answers a reader: what was taken and, when it was handed back, its text.
     *
     * @param container The task.
     * @return The answer, {@code missing} while nothing was taken; {@code null} when its start
     *     named no file and nothing of it is kept.
     */
    public @Nullable Answer answer(final String container) {
        if (!named(container)) return null;
        final Path directory = directory(container);
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return null;
        try {
            // The record and the content under one lock: read beside a take, a new content would
            // be answered under the old record's size and time.
            return locked(
                            directory,
                            () -> {
                                final Kept kept = kept(container);
                                if (kept == null) {
                                    final String name = name(container);
                                    return java.util.Optional.ofNullable(
                                            name == null
                                                    ? null
                                                    : new Answer(
                                                            new Taken(name, State.MISSING, 0),
                                                            null));
                                }
                                return java.util.Optional.of(answered(container, kept, null));
                            })
                    .orElse(null);
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException("could not read the result of " + container, ex);
        }
    }

    private Answer answered(final String container, final Kept kept, final @Nullable State found) {
        final Taken taken = kept.taken();
        if (taken.state() != State.HANDED) return new Answer(taken, null);
        final byte[] bytes = bounded(directory(container).resolve(CONTENT), MOST + 1);
        final String text = bytes == null || bytes.length > MOST ? null : text(bytes);
        return text == null
                ? new Answer(new Taken(taken.name(), State.UNREADABLE, taken.bytes()), null)
                : new Answer(taken, text, kept.takenAt(), found);
    }

    /**
     * Forgets what was taken, as a task's next start does; the name and the box stay.
     *
     * @param container The task.
     */
    public void clear(final String container) {
        final Path directory = directory(container);
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return;
        try {
            locked(
                    directory,
                    () -> {
                        final Kept kept = isFetched(container) ? kept(container) : null;
                        if (kept != null && kept.taken().state() == State.HANDED) {
                            // The only copy on this machine until this run's own is fetched.
                            staged(
                                    directory,
                                    RECORD,
                                    Json.write(
                                                    recordOf(
                                                            new Kept(
                                                                    kept.taken(),
                                                                    kept.takenAt(),
                                                                    false,
                                                                    true)))
                                            .getBytes(StandardCharsets.UTF_8));
                            return java.util.Optional.of(true);
                        }
                        Files.deleteIfExists(directory.resolve(RECORD));
                        Files.deleteIfExists(directory.resolve(CONTENT));
                        return java.util.Optional.of(true);
                    });
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(
                    "could not clear the result of " + container, ex);
        }
    }

    /**
     * Ends the task's box as its removal does: takes the file once more when none was handed back,
     * and keeps what was taken for a reader, until the next start of the name.
     *
     * @param container The task, being removed.
     * @throws IOException Taking or deleting failed.
     */
    public void ended(final String container) throws IOException {
        final Path directory = directory(container);
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            Files.deleteIfExists(directory);
            return;
        }
        take(container);
        if (taken(container) == null) {
            forget(container);
            return;
        }
        FileLocks.holding(
                directory.resolve(LOCK),
                () -> {
                    deleteTree(directory.resolve(BOX));
                    deleteTree(directory.resolve(HELD));
                    Files.deleteIfExists(directory.resolve(FETCHED));
                    Files.deleteIfExists(directory.resolve(UNFETCHED));
                    Files.deleteIfExists(directory.resolve(NAME));
                    return true;
                });
    }

    /**
     * Forgets everything of the task's result: its box, its name and what was taken.
     *
     * @param container The task.
     * @throws IOException Deleting failed.
     */
    public void forget(final String container) throws IOException {
        deleteTree(directory(container));
    }

    private static void staged(final Path directory, final String name, final byte[] bytes)
            throws IOException {
        final Path staged = directory.resolve(name + ".new");
        try {
            Files.deleteIfExists(staged);
            Files.write(
                    staged,
                    bytes,
                    StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS);
            Files.setPosixFilePermissions(staged, PosixFilePermissions.fromString("rw-------"));
            Files.move(
                    staged,
                    directory.resolve(name),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    private static byte @Nullable [] bounded(final Path file, final int most) {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null;
        try (InputStream input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            return input.readNBytes(most);
        } catch (IOException ex) {
            return null;
        }
    }

    /**
     * Whether bytes are text that can be handed back. Tab, line feed and carriage return only: a
     * control character is no text, and it is written six bytes long on the wire, past what one
     * reply carries.
     */
    private static boolean readable(final byte[] bytes) {
        final String text = text(bytes);
        return text != null
                && text.codePoints()
                        .noneMatch(
                                c ->
                                        Character.isISOControl(c)
                                                && c != '\t'
                                                && c != '\n'
                                                && c != '\r');
    }

    private static @Nullable String text(final byte[] bytes) {
        try {
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException ex) {
            return null;
        }
    }

    private static void deleteTree(final Path root) throws IOException {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return;
        // Walked without following a link, so a link the agent left is removed, never its target.
        try (Stream<Path> tree = Files.walk(root)) {
            for (final Path path : tree.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }
}
