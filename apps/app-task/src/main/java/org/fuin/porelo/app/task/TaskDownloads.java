package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.account.PoreloBinary;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.HandIns;
import org.fuin.porelo.app.model.TakeOuts;
import org.fuin.porelo.app.taskstate.HostDirectories;
import org.fuin.porelo.containers.ArchivedFile;
import org.fuin.porelo.contracts.daemon.taskfiles.FileKind;
import org.fuin.porelo.contracts.daemon.taskfiles.FolderReason;
import org.fuin.porelo.contracts.daemon.taskfiles.TaskFileEntry;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.ProgramLog;
import org.fuin.porelo.runtime.ContainerException;
import org.fuin.porelo.runtime.container.FileRead;
import org.fuin.porelo.runtime.container.TaskFiles;
import org.fuin.porelo.runtime.container.TaskView;
import org.fuin.porelo.supervisor.Deadlines;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * Takes files out of a task, running or stopped, for the person: one file at a time from a copy
 * made once, in parts, and one folder at a time to choose from. A stopped task stays stopped.
 *
 * <p>What comes out is the agent's. Its content is never unpacked or opened here, and no name of it
 * becomes a path of this machine. Whether the person was reminded is asked by who calls this.
 */
public final class TaskDownloads {

    /** The most bytes of one part. */
    public static final int PART = 2 * 1024 * 1024;

    /** How long a copy may take in all, and how long nothing of it may come. */
    private static final Duration COPYING = Duration.ofMinutes(10);

    private static final Duration IDLE = Duration.ofSeconds(30);

    /**
     * How long a folder is read; the program that reads it has a little longer, to let go of it.
     */
    private static final Duration LISTING = Duration.ofSeconds(20);

    private static final Duration LETTING_GO = Duration.ofSeconds(20);

    private static final Duration LOOK = Duration.ofMillis(100);

    private final Parts parts;

    private final TakenCopies copies;

    /**
     * What it works with.
     *
     * @param files The files in the containers.
     * @param run Tells the id of a task's container.
     * @param limit Tells the most bytes one file out of a task may have.
     * @param record Where it is written down who took which file.
     * @param kept Where the copies are, in Porelo's own state.
     * @param locks Where the locks of the listings are.
     * @param clock Says when a copy was used last.
     * @param limits The factors the time limits follow.
     * @param reader The program that reads a folder, with its arguments.
     */
    public record Parts(
            Supplier<TaskFiles> files,
            Function<String, String> run,
            Limit limit,
            Record record,
            Path kept,
            Path locks,
            Clock clock,
            Supplier<LimitFactors> limits,
            Supplier<List<String>> reader,
            Mounted mounted) {

        /**
         * Takes them from the machine.
         *
         * @param context The machine.
         * @return They.
         */
        public static Parts of(final PoreloContext context) {
            final TakeOuts takeOuts = TakeOuts.of(context);
            return new Parts(
                    context::files,
                    task -> HandIns.runOf(context.paths().tasks(), task),
                    takeOuts::limit,
                    takeOuts::taken,
                    context.paths().xdg().state().resolve("take-outs"),
                    context.paths().xdg().runtime().resolve("folder-listings"),
                    Clock.systemUTC(),
                    context::limits,
                    () -> List.of(PoreloBinary.path(), "task", TaskReadFolderCommand.NAME),
                    id -> HostDirectories.standing(context.paths().tasks(), id));
        }
    }

    /** Tells which directory of this machine a person had mounted into a task. */
    @FunctionalInterface
    public interface Mounted {

        /**
         * Tells it.
         *
         * @param id The container's id.
         * @return The directory, or {@code null} for none and for one that cannot be told.
         */
        HostDirectories.@Nullable Standing of(String id);
    }

    /** Tells the most bytes one file out of a task may have. */
    @FunctionalInterface
    public interface Limit {

        /**
         * Tells it.
         *
         * @param task The task.
         * @return The bytes.
         * @throws IOException When the task's limit cannot be read.
         */
        long of(String task) throws IOException;
    }

    /** Writes down who takes which file. */
    @FunctionalInterface
    public interface Record {

        /**
         * Writes a line.
         *
         * @param task The task.
         * @param run The container id of its run.
         * @param path The file's path in the task.
         * @param bytes Its size.
         * @param sha256 Its content's hash, hex.
         * @param by The account that takes it.
         * @throws IOException When it cannot be written.
         */
        void taken(String task, String run, String path, long bytes, String sha256, String by)
                throws IOException;
    }

    /** Why nothing is taken out or listed. */
    public enum Why {
        /** Nothing is at the path. */
        NO_SUCH_PATH,
        /** What is there is no plain file; {@link Refused#word} is the contract's kind. */
        NOT_A_PLAIN_FILE,
        /** The file is larger than the task's limit. */
        TOO_LARGE,
        /** The part begins outside the file. */
        OFFSET,
        /** The copy named is not there any more, or another file's. */
        COPY_GONE,
        /** The folder is not read; {@link Refused#word} is the contract's reason. */
        FOLDER,
        /** It could not be done; {@link Refused#getMessage} says why, for a person. */
        FAILED
    }

    /** Something is not taken out or listed. */
    public static final class Refused extends Exception {

        private static final long serialVersionUID = 1L;

        private final Why why;

        private final String word;

        private final long bytes;

        private final long limit;

        private Refused(
                final Why why,
                final String word,
                final long bytes,
                final long limit,
                final String message,
                final @Nullable Throwable cause) {
            super(message, cause);
            this.why = why;
            this.word = word;
            this.bytes = bytes;
            this.limit = limit;
        }

        private static Refused of(final Why why, final String word) {
            return new Refused(why, word, 0, 0, why.name(), null);
        }

        private static Refused tooLarge(final long bytes, final long limit) {
            return new Refused(Why.TOO_LARGE, "", bytes, limit, Why.TOO_LARGE.name(), null);
        }

        private static Refused failed(final String words, final @Nullable Throwable cause) {
            return new Refused(Why.FAILED, "", 0, 0, TaskPathText.shown(words), cause);
        }

        /**
         * Returns why.
         *
         * @return The reason.
         */
        public Why why() {
            return why;
        }

        /**
         * Returns the contract's word for a kind of file or for why a folder is not read.
         *
         * @return It, or an empty text.
         */
        public String word() {
            return word;
        }

        /**
         * Returns how large a file is that is too large.
         *
         * @return The bytes.
         */
        public long bytes() {
            return bytes;
        }

        /**
         * Returns the most bytes the file may have.
         *
         * @return The limit.
         */
        public long limit() {
            return limit;
        }
    }

    /**
     * A part of a file.
     *
     * @param copy The copy it is read from.
     * @param bytes The whole file's size.
     * @param sha256 The whole file's hash, lower-case hex.
     * @param offset Where the part begins.
     * @param content The part.
     */
    public record Part(String copy, long bytes, String sha256, long offset, byte[] content) {}

    /**
     * What is in a folder.
     *
     * @param entries The entries.
     * @param after The name to go on after, for {@link #folder} alone, or {@code null} at the end.
     */
    public record Listed(List<TaskFileEntry> entries, @Nullable String after) {

        /** Copies the list. */
        public Listed {
            entries = List.copyOf(entries);
        }
    }

    /**
     * Constructor.
     *
     * @param parts What it works with.
     */
    public TaskDownloads(final Parts parts) {
        this.parts = parts;
        this.copies = new TakenCopies(parts.kept(), parts.clock(), parts.limits());
    }

    /** A whole file out of a task, as it was copied. */
    public final class Whole {

        private final String task;

        private final String path;

        private final Part first;

        private Whole(final String task, final String path, final Part first) {
            this.task = task;
            this.path = path;
            this.first = first;
        }

        /**
         * Writes its content.
         *
         * @param out Takes it.
         * @throws IOException When it cannot be read or written.
         */
        public void to(final OutputStream out) throws IOException {
            Part part = first;
            long written = 0;
            while (true) {
                out.write(part.content());
                written += part.content().length;
                if (written >= first.bytes()) {
                    return;
                }
                part = carried(task, path, first.copy(), written);
            }
        }

        /**
         * Returns its size.
         *
         * @return The bytes.
         */
        public long bytes() {
            return first.bytes();
        }

        /**
         * Returns its hash.
         *
         * @return Lower-case hex.
         */
        public String sha256() {
            return first.sha256();
        }
    }

    /**
     * Does something with a whole file.
     *
     * @param <T> What it answers.
     */
    @FunctionalInterface
    public interface Use<T> {

        /**
         * Does it.
         *
         * @param file The file, there only until this returns.
         * @return The answer.
         * @throws IOException When it fails.
         */
        T with(Whole file) throws IOException;
    }

    /**
     * Copies a file out of a task and does something with the whole of it.
     *
     * @param <T> What it answers.
     * @param task The task.
     * @param running Whether it runs.
     * @param path The file, as {@link TaskPathText#asked} gave it.
     * @param by The account that takes it.
     * @param use What is done with it.
     * @return The use's answer.
     * @throws Refused When it is not taken out.
     * @throws IOException When the copy cannot be kept, or the use failed.
     */
    public <T> T whole(
            final String task,
            final boolean running,
            final String path,
            final String by,
            final Use<T> use)
            throws Refused, IOException {
        return copying(
                task,
                running,
                path,
                by,
                copy -> {
                    try {
                        return use.with(
                                new Whole(task, path, carried(task, path, copy.handle(), 0)));
                    } finally {
                        done(copy.handle());
                    }
                });
    }

    /**
     * Copies a file out of a task and returns its first part.
     *
     * @param task The task.
     * @param running Whether it runs.
     * @param path The file, as {@link TaskPathText#asked} gave it.
     * @param by The account that takes it.
     * @return The part, which names the copy.
     * @throws Refused When it is not taken out.
     * @throws IOException When the copy cannot be kept.
     */
    public Part first(final String task, final boolean running, final String path, final String by)
            throws Refused, IOException {
        final TakenCopies.Copy made = copying(task, running, path, by, copy -> copy);
        return next(task, path, made.handle(), 0);
    }

    /** Makes a copy, writes down who takes it, and does something with it. */
    private <T> T copying(
            final String task,
            final boolean running,
            final String path,
            final String by,
            final TakenCopies.Use<T> use)
            throws Refused, IOException {
        final long most;
        try {
            most = parts.limit().of(task);
        } catch (final IOException ex) {
            throw Refused.failed(
                    "the file cannot be taken out: how large it may be cannot be read: "
                            + ex.getMessage(),
                    ex);
        }
        final String run = parts.run().apply(task);
        try {
            return copies.using(
                    owner(task, run),
                    path,
                    file -> {
                        try {
                            final ArchivedFile read = copied(task, running, path, most, file);
                            written(task, run, path, read, by);
                            return read;
                        } catch (final Refused ex) {
                            throw new Carried(ex);
                        }
                    },
                    use);
        } catch (final Carried ex) {
            throw ex.refused;
        }
    }

    /** Before any of it is given: a file nobody wrote down is not taken out. */
    private void written(
            final String task,
            final String run,
            final String path,
            final ArchivedFile file,
            final String by)
            throws Refused {
        try {
            parts.record().taken(task, run, path, file.bytes(), file.sha256(), by);
        } catch (final IOException ex) {
            throw Refused.failed(
                    "the file cannot be taken out: who takes it cannot be written down: "
                            + ex.getMessage(),
                    ex);
        }
    }

    /** What a copy belongs to: the task and its run, since a later task can have the same name. */
    private static String owner(final String task, final String run) {
        return task + " " + run;
    }

    /** A part, for one who can only throw what reading and writing throws. */
    private Part carried(final String task, final String path, final String copy, final long offset)
            throws IOException {
        try {
            return next(task, path, copy, offset);
        } catch (final Refused ex) {
            throw new Carried(ex);
        }
    }

    /** Carries a refusal through what makes the copy, which removes it then. */
    private static final class Carried extends IOException {

        private static final long serialVersionUID = 1L;

        private final transient Refused refused;

        Carried(final Refused refused) {
            super(refused);
            this.refused = refused;
        }
    }

    /**
     * Returns a part of a copy.
     *
     * @param task The task.
     * @param path The path the copy was made by.
     * @param copy The copy.
     * @param offset Where the part begins.
     * @return The part; empty at the file's end.
     * @throws Refused When there is no such copy of that task and path, or no such place in it.
     * @throws IOException When it cannot be read.
     */
    public Part next(final String task, final String path, final String copy, final long offset)
            throws Refused, IOException {
        try {
            final TakenCopies.Part part =
                    copies.part(copy, owner(task, parts.run().apply(task)), path, offset, PART);
            return new Part(
                    copy, part.copy().bytes(), part.copy().sha256(), offset, part.content());
        } catch (final TakenCopies.Gone ex) {
            throw Refused.of(Why.COPY_GONE, "");
        } catch (final TakenCopies.Outside ex) {
            throw Refused.of(Why.OFFSET, "");
        }
    }

    /**
     * Removes a copy that was taken whole.
     *
     * @param copy The copy.
     */
    public void done(final String copy) {
        quietly(() -> copies.done(copy));
    }

    /** Removes the copies nobody asked for in ten minutes. */
    public void sweep() {
        quietly(copies::sweep);
    }

    /** Removes the copies an earlier process left; one that is used at this moment stays. */
    public void clear() {
        quietly(copies::clear);
    }

    /** Removes copies. */
    @FunctionalInterface
    private interface Removing {
        void run() throws IOException;
    }

    /** What is left is tried again at the next sweep, and nobody waits for it. */
    private static void quietly(final Removing removing) {
        try {
            removing.run();
        } catch (final IOException ex) {
            ProgramLog.failed(
                    "porelo: a copy of a file taken out of a task could not be removed: " + ex,
                    "a copy of a file taken out of a task could not be removed",
                    ex);
        }
    }

    private ArchivedFile copied(
            final String task,
            final boolean running,
            final String path,
            final long most,
            final Path file)
            throws Refused, IOException {
        try {
            return !running || parts.files().get().archivesWhileRunning(task)
                    ? archived(task, path, most, file)
                    : readInside(task, path, most, file);
        } catch (final ArchivedFile.TooLarge ex) {
            throw Refused.tooLarge(ex.bytes(), most);
        } catch (final ArchivedFile.OtherName ex) {
            // The runtime may find another file for a name with a '*' in it.
            throw Refused.of(Why.NO_SUCH_PATH, "");
        } catch (final ArchivedFile.NotPlain ex) {
            throw Refused.of(
                    Why.NOT_A_PLAIN_FILE,
                    switch (ex.kind()) {
                        case FOLDER -> FileKind.FOLDER;
                        case PIPE -> FileKind.PIPE;
                        case DEVICE -> FileKind.DEVICE;
                        case OTHER -> FileKind.OTHER;
                    });
        } catch (final CommandException ex) {
            throw refusal(ex);
        } catch (final ContainerException ex) {
            throw Refused.failed(
                    "the file cannot be taken out: " + String.valueOf(ex.getMessage()), ex);
        }
    }

    /** What the runtime said, as a refusal. */
    private static Refused refusal(final CommandException ex) {
        final String said = ex.standardError().strip();
        if (ex.getResult() != null) {
            if (said.contains("could not be found") || said.contains("no such file or directory")) {
                return Refused.of(Why.NO_SUCH_PATH, "");
            }
            if (said.contains("sockets not supported")) {
                return Refused.of(Why.NOT_A_PLAIN_FILE, FileKind.SOCKET);
            }
        }
        final String why =
                ex.timedOut()
                        ? "it took too long"
                        : ex.cancelled()
                                ? "nothing of it came for too long"
                                : ex.getResult() == null
                                        ? String.valueOf(
                                                ex.getCause() == null
                                                        ? ex.getMessage()
                                                        : ex.getCause().getMessage())
                                        : "the container runtime refused it, or the file changed"
                                                + " while it was read";
        return Refused.failed(
                "the file cannot be taken out: " + why + (said.isEmpty() ? "" : ": " + said), ex);
    }

    private ArchivedFile archived(
            final String task, final String path, final long most, final Path file)
            throws IOException {
        final LimitFactors limits = parts.limits().get();
        final Stall stall = new Stall(Thread.currentThread());
        try (OutputStream out = Files.newOutputStream(file);
                Deadlines watching = new Deadlines(LOOK);
                Deadlines.Deadline idle = watching.watch(limits.machines(IDLE), stall::end)) {
            return parts.files()
                    .get()
                    .archive(
                            task,
                            path,
                            limits.machines(COPYING),
                            in ->
                                    ArchivedFile.read(
                                            new Moving(in, idle, limits.machines(IDLE)),
                                            path.indexOf('*') < 0
                                                    ? null
                                                    : path.substring(path.lastIndexOf('/') + 1),
                                            most,
                                            out));
        } finally {
            stall.over();
        }
    }

    /** Ends a wait by interrupting who waits, and never once the wait is over. */
    private static final class Stall {

        private final Thread waiting;

        private boolean ended;

        private boolean over;

        Stall(final Thread waiting) {
            this.waiting = waiting;
        }

        synchronized void end() {
            if (!over) {
                ended = true;
                waiting.interrupt();
            }
        }

        synchronized void over() {
            over = true;
            if (ended) {
                // This one's own interruption, which nobody else is to hear.
                Thread.interrupted();
            }
        }
    }

    /** Puts the deadline off with every byte that comes. */
    private static final class Moving extends InputStream {

        private final InputStream in;

        private final Deadlines.Deadline deadline;

        private final Duration idle;

        Moving(final InputStream in, final Deadlines.Deadline deadline, final Duration idle) {
            this.in = in;
            this.deadline = deadline;
            this.idle = idle;
        }

        @Override
        public int read() throws IOException {
            final int read = in.read();
            deadline.in(idle);
            return read;
        }

        @Override
        public int read(final byte[] buffer, final int offset, final int length)
                throws IOException {
            final int read = in.read(buffer, offset, length);
            deadline.in(idle);
            return read;
        }
    }

    /** Reads a file by a program in the container, where the runtime cannot reach it otherwise. */
    private ArchivedFile readInside(
            final String task, final String path, final long most, final Path file)
            throws Refused, IOException {
        final FileRead read =
                parts.files()
                        .get()
                        .read(task, path, most == Long.MAX_VALUE ? most : most + 1, file);
        switch (read.outcome()) {
            case READ -> {}
            case MISSING -> throw Refused.of(Why.NO_SUCH_PATH, "");
            case NOT_A_FILE -> throw Refused.of(Why.NOT_A_PLAIN_FILE, FileKind.OTHER);
            case LINKED, FAILED ->
                    throw Refused.failed(
                            "the file cannot be taken out while the task runs: under gVisor only a"
                                    + " file the agent can read, by a path without a link, comes"
                                    + " out of a running task; stop the task first",
                            null);
        }
        final long bytes = Files.size(file);
        if (bytes > most) {
            throw Refused.tooLarge(bytes, most);
        }
        return ArchivedFile.of(file);
    }

    /**
     * Lists a folder of a task.
     *
     * @param task The task.
     * @param path The folder, as {@link TaskPathText#asked} gave it.
     * @param hidden Whether names that begin with a dot are listed.
     * @param after Where to go on, as {@link Listed#after} said, or {@code null} to begin.
     * @return What is in it.
     * @throws Refused When it is not listed.
     * @throws IOException When the lock of the listing fails.
     */
    public Listed folder(
            final String task,
            final String path,
            final boolean hidden,
            final @Nullable String after)
            throws Refused, IOException {
        final LimitFactors limits = parts.limits().get();
        final CommandResult result;
        try {
            final TaskView view = parts.files().get().view(task);
            final TaskFolder.Question question =
                    new TaskFolder.Question(
                            view.id(),
                            path,
                            hidden,
                            after,
                            view.covered(),
                            parts.mounted().of(view.id()),
                            limits.machines(LISTING));
            // One look at a container's files at a time, whichever process of Porelo looks.
            result =
                    FileLocks.holdingWithin(
                                    parts.locks().resolve(task + ".lock"),
                                    limits.machines(LISTING.plus(LETTING_GO)),
                                    limits,
                                    () ->
                                            parts.files()
                                                    .get()
                                                    .beside(
                                                            parts.reader().get(),
                                                            question.json(),
                                                            limits.machines(
                                                                    LISTING.plus(LETTING_GO))))
                            .orElseThrow(
                                    () ->
                                            Refused.failed(
                                                    "the folder cannot be read: another listing of"
                                                            + " this task does not end",
                                                    null));
        } catch (final CommandException | ContainerException ex) {
            throw Refused.failed("the folder cannot be read: " + ex.getMessage(), ex);
        }
        final String said = result.standardError().strip();
        if (!result.successful()) {
            throw Refused.failed(
                    "the folder cannot be read" + (said.isEmpty() ? "" : ": " + said), null);
        }
        if (!said.isEmpty()) {
            ProgramLog.line(
                    "porelo: after a listing of " + task + ": " + TaskPathText.shown(said),
                    "a listing of a task's folder left something undone");
        }
        final TaskFolder.Answer answer = TaskFolder.Answer.read(result.standardOutput());
        final String refused = answer.refused();
        if (refused != null) {
            throw Refused.of(Why.FOLDER, refused.isEmpty() ? FolderReason.NO_ACCESS : refused);
        }
        return new Listed(answer.entries(), answer.after());
    }
}
