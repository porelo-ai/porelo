package org.fuin.porelo.app.model;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.cli.TerminalText;
import org.fuin.porelo.app.kernel.TaskPaths;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.project.Limits;
import org.fuin.porelo.wire.Directories;

/**
 * What a person took out of a task: how large one file may be, and who took which one.
 *
 * <p>Every file is a line in the state directory - who, when, which run, the path, the size and the
 * sha256, never the content - and the record outlives the task, as that of the hand-ins does. It
 * records what Porelo did: a {@code podman cp} by hand is not in it.
 */
public final class TakeOuts {

    private final Supplier<TaskPaths> paths;

    private final Clock clock;

    /** Records the file's hash in the account's event log. */
    private final BiConsumer<String, String> events;

    /**
     * One file taken out, as the record holds it.
     *
     * @param path Its path in the task, as it was asked for.
     * @param bytes Its size.
     * @param sha256 Its content's hash, hex.
     * @param at When it was taken, UTC.
     * @param by The account that took it.
     * @param run The container id of the task it came from.
     */
    public record TakenFile(
            String path, long bytes, String sha256, String at, String by, String run) {}

    /**
     * Constructor.
     *
     * @param paths Where a task's state and the record are.
     * @param clock The time a record line carries.
     * @param events Takes a task's name and what to log of it.
     */
    public TakeOuts(
            final Supplier<TaskPaths> paths,
            final Clock clock,
            final BiConsumer<String, String> events) {
        this.paths = paths;
        this.clock = clock;
        this.events = events;
    }

    /**
     * Returns the ordinary one, which also writes to the account's event log.
     *
     * @param context The machine.
     * @return Take-outs for it.
     */
    public static TakeOuts of(final PoreloContext context) {
        return new TakeOuts(
                () -> context.paths().tasks(),
                Clock.systemUTC(),
                (container, detail) ->
                        EventLog.record(context, EventLog.TAKE_OUT, "", container, detail));
    }

    /**
     * Returns how many bytes one file taken out of a task may have, fixed when the task was made.
     *
     * @param container The task.
     * @return The limit; the default for a task made before there was one.
     * @throws IOException When the task has a limit that cannot be read: a guess could let a larger
     *     file out than the project allows.
     */
    public long limit(final String container) throws IOException {
        return limit(paths.get(), container);
    }

    /**
     * Returns how many bytes one file taken out of a task may have.
     *
     * @param paths Where tasks keep their state.
     * @param container The task.
     * @return The limit, as {@link #limit(String)} tells it.
     * @throws IOException When the task has a limit that cannot be read.
     */
    static long limit(final TaskPaths paths, final String container) throws IOException {
        for (final Path state :
                List.of(paths.containerState(container), paths.taskRecord(container))) {
            final Path file = state.resolve(TaskRunner.TAKE_OUT_LIMIT_FILE);
            final long limit;
            try {
                limit = Long.parseLong(Files.readString(file, StandardCharsets.UTF_8).strip());
            } catch (final NoSuchFileException ex) {
                continue;
            } catch (final NumberFormatException | CharacterCodingException ex) {
                throw new IOException(file + " holds no size", ex);
            }
            if (limit < 1) {
                throw new IOException(file + " holds " + limit + ", which is no size");
            }
            return limit;
        }
        return Limits.DEFAULT_TAKE_OUT;
    }

    /**
     * Writes down that a file is taken out.
     *
     * @param container The task.
     * @param run The container id of its run.
     * @param path The file's path in the task.
     * @param bytes Its size.
     * @param sha256 Its content's hash, hex.
     * @param by The account that takes it.
     * @throws IOException When it cannot be written.
     */
    public void taken(
            final String container,
            final String run,
            final String path,
            final long bytes,
            final String sha256,
            final String by)
            throws IOException {
        final Path record = recordOf(container);
        final Map<String, Object> line = new LinkedHashMap<>();
        line.put("path", path);
        line.put("bytes", bytes);
        line.put("sha256", sha256);
        line.put("at", clock.instant().truncatedTo(ChronoUnit.SECONDS).toString());
        line.put("by", by);
        line.put("run", run);
        Directories.create(
                record.getParent(),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        // The daemon and a command may write at the same time.
        FileLocks.holding(
                record.resolveSibling("." + record.getFileName() + ".lock"),
                () -> {
                    if (!Files.exists(record, LinkOption.NOFOLLOW_LINKS)) {
                        Files.createFile(
                                record,
                                PosixFilePermissions.asFileAttribute(
                                        PosixFilePermissions.fromString("rw-------")));
                    }
                    return Files.writeString(
                            record,
                            Json.write(line) + "\n",
                            StandardCharsets.UTF_8,
                            StandardOpenOption.APPEND);
                });
        // Escaped, since 'porelo events' prints it as it stands and the agent may have named it.
        events.accept(
                container,
                "taken out " + TerminalText.line(path) + " sha256 " + sha256 + " by " + by);
    }

    /**
     * Returns every file taken out of a task, of every run, oldest first.
     *
     * @param container The task's name.
     * @return The record, empty when nothing was taken.
     * @throws IOException When it cannot be read.
     */
    public List<TakenFile> record(final String container) throws IOException {
        final Path record = recordOf(container);
        if (!Files.isRegularFile(record)) {
            return List.of();
        }
        final List<TakenFile> files = new ArrayList<>();
        for (final String line : Files.readAllLines(record, StandardCharsets.UTF_8)) {
            if (!line.isBlank() && Json.parse(line) instanceof Map<?, ?> map) {
                files.add(
                        new TakenFile(
                                String.valueOf(map.get("path")),
                                map.get("bytes") instanceof Number bytes ? bytes.longValue() : 0,
                                String.valueOf(map.get("sha256")),
                                String.valueOf(map.get("at")),
                                String.valueOf(map.get("by")),
                                String.valueOf(map.get("run"))));
            }
        }
        return files;
    }

    /**
     * Tells whether a task name has a record.
     *
     * @param container The task's name.
     * @return Whether one is kept.
     */
    public boolean recorded(final String container) {
        return Files.exists(recordOf(container), LinkOption.NOFOLLOW_LINKS);
    }

    /**
     * Forgets a task name's record, as clearing its project does; the event log keeps each file.
     *
     * @param container The task's name.
     * @return Whether there was a record.
     * @throws IOException When it cannot be deleted.
     */
    public boolean forget(final String container) throws IOException {
        return Files.deleteIfExists(recordOf(container));
    }

    private Path recordOf(final String container) {
        return paths.get().takenFiles(container);
    }
}
