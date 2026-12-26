package org.fuin.porelo.app;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.Map;
import java.util.regex.Pattern;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.contracts.base.Json;
import org.jspecify.annotations.Nullable;

/**
 * What keeping the work records is, apart from the command line that asks for it: the lock their
 * writers hold, which of two records of one task is the later, and the staged write that puts one
 * into place whole.
 */
final class Keeping {

    /** The work records' lock, which porelod and a command line hold while they write one. */
    private static final String WORK_LOCK = ".lock";

    /** The name a work record is given when its task is removed. */
    private static final Pattern REMOVED_WORK = Pattern.compile("\\.removed-\\d+\\.json$");

    /** The name an event log is given when its task is removed; a new task may take the old one. */
    private static final Pattern REMOVED_LOG = Pattern.compile("\\.removed-\\d+\\.jsonl$");

    /** Only a log's complete lines are copied, so its end is read back this much at a time. */
    private static final int BACKWARD = 64 * 1024;

    /** What became of one record. */
    enum Outcome {
        NOTHING_COMPLETE,
        NOT_COPIED,
        COPIED,
        UNCHANGED,
        LONGER_LEFT,
        NEWER_LEFT,
        DIVERGED
    }

    /** What the service needs of the machine, replaced by a test. */
    interface Parts {

        /**
         * Runs something while the lock file is held.
         *
         * @param <T> What it answers.
         * @param lock The lock file.
         * @param locked What runs.
         * @return Its answer.
         * @throws IOException Locking, reading or writing failed.
         */
        <T> T holding(Path lock, FileLocks.Locked<T> locked) throws IOException;

        /**
         * Moves a staged file over its destination in one step.
         *
         * @param staged The finished file.
         * @param to Where it goes.
         * @throws IOException When it cannot be moved.
         */
        void place(Path staged, Path to) throws IOException;
    }

    /** The task's identity and its record's own update time, absent in legacy records. */
    record WorkRecord(String identity, @Nullable Instant updatedAt) {}

    private final Parts parts;

    Keeping(final Parts parts) {
        this.parts = parts;
    }

    /**
     * Wires the service to the machine's file locks and moves.
     *
     * @return The service.
     */
    static Keeping of() {
        return new Keeping(
                new Parts() {
                    @Override
                    public <T> T holding(final Path lock, final FileLocks.Locked<T> locked)
                            throws IOException {
                        return FileLocks.holding(lock, locked);
                    }

                    @Override
                    public void place(final Path staged, final Path to) throws IOException {
                        Files.move(
                                staged,
                                to,
                                StandardCopyOption.ATOMIC_MOVE,
                                StandardCopyOption.REPLACE_EXISTING);
                    }
                });
    }

    /**
     * Holds the machine's work records' lock while they are read or written, when they are there.
     *
     * @param machine The directory of the work records.
     * @param locked What runs.
     * @throws IOException Locking, reading or writing failed.
     */
    void lockedIfThere(final Path machine, final FileLocks.Locked<Boolean> locked)
            throws IOException {
        if (Files.isDirectory(machine, LinkOption.NOFOLLOW_LINKS)) {
            parts.holding(machine.resolve(WORK_LOCK), locked);
        } else {
            locked.run();
        }
    }

    /**
     * Copies one work record over another. A work record is rewritten whole as its task goes on, so
     * no prefix says which is newer: two of the same task (the same {@code task} and {@code
     * startedAt}) are ordered by {@code updatedAt}. One without an update time is older than one
     * with it; between two without it the machine's copy wins. Called only under {@link
     * #lockedIfThere}, so no writer changes the destination meanwhile.
     *
     * @param from The record, never followed if a link.
     * @param to Where it goes.
     * @param replacesLegacy Whether the source replaces a legacy copy when both lack an update
     *     time.
     * @return What became of it.
     * @throws IOException If the destination cannot be read or written, or the source is no work
     *     record.
     */
    Outcome copyWork(final Path from, final Path to, final boolean replacesLegacy)
            throws IOException {
        if (!Files.isRegularFile(from, LinkOption.NOFOLLOW_LINKS)) {
            return Outcome.NOT_COPIED;
        }
        final byte[] record;
        try {
            record = readWhole(from);
        } catch (IOException ex) {
            return Outcome.NOT_COPIED;
        }
        final WorkRecord source = workRecord(record);
        if (Files.exists(to, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(to, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException(to + " is not a plain file");
            }
            final byte[] existing = readWhole(to);
            if (Arrays.equals(record, existing)) {
                return Outcome.UNCHANGED;
            }
            final WorkRecord target = workRecord(existing);
            if (!source.identity().equals(target.identity())) {
                return Outcome.DIVERGED;
            }
            if (!replaces(source, target, replacesLegacy)) {
                return Outcome.NEWER_LEFT;
            }
        }
        final Path staged = staging(to);
        try {
            Files.write(staged, record, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
            parts.place(staged, to);
            return Outcome.COPIED;
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    /**
     * Copies one event log over another unless that would lose lines. A broker may be appending to
     * the source, so it is staged first: what is compared is what is then put into place.
     *
     * @param from The log, never followed if a link.
     * @param to Where it goes.
     * @return What became of it.
     * @throws IOException If either cannot be read or written.
     */
    Outcome copyLog(final Path from, final Path to) throws IOException {
        final Path staged = staging(to);
        try {
            final long length = stage(from, staged);
            if (length == 0) {
                return Outcome.NOTHING_COMPLETE;
            }
            if (Files.exists(to, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isRegularFile(to, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException(to + " is not a plain file");
                }
                final long existing = Files.size(to);
                final long differs = Files.mismatch(staged, to);
                if (differs == -1) {
                    return Outcome.UNCHANGED;
                }
                if (differs < Math.min(length, existing)) {
                    return Outcome.DIVERGED;
                }
                if (existing > length) {
                    return Outcome.LONGER_LEFT;
                }
            }
            parts.place(staged, to);
            return Outcome.COPIED;
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    /**
     * Drops the copy kept under a task's live name once the removed task's work record holds its
     * later update: left there, a restore would give the task twice, and a new task of that name
     * would differ from it at every keep and never be kept. Legacy records are retired by identity
     * alone. Called only under {@link #lockedIfThere}.
     *
     * @param kept The directory of the kept work records.
     * @param removedName The removed task's record name.
     * @throws IOException With the path that could not be retired, when it cannot be.
     */
    void retireWork(final Path kept, final String removedName) throws IOException {
        final Path whole = kept.resolve(removedName);
        final Path old = kept.resolve(REMOVED_WORK.matcher(removedName).replaceFirst(".json"));
        try {
            if (Files.isRegularFile(whole, LinkOption.NOFOLLOW_LINKS)
                    && Files.isRegularFile(old, LinkOption.NOFOLLOW_LINKS)) {
                final WorkRecord removed = workRecord(readWhole(whole));
                final WorkRecord live = workRecord(readWhole(old));
                if (removed.identity().equals(live.identity()) && replaces(removed, live, true)) {
                    Files.delete(old);
                }
            }
        } catch (IOException ex) {
            throw new IOException("cannot retire " + old + ": " + ex.getMessage(), ex);
        }
    }

    /**
     * Drops the copy kept under a task's live name once its removed event log holds all of it: left
     * there, a restore would give the same requests twice, and a new task of that name would differ
     * from it at every keep and never be kept.
     *
     * @param kept The directory of the kept event logs.
     * @param removedName The removed task's log name.
     * @throws IOException With the path that could not be retired, when it cannot be.
     */
    void retireLog(final Path kept, final String removedName) throws IOException {
        final Path whole = kept.resolve(removedName);
        final Path old = kept.resolve(REMOVED_LOG.matcher(removedName).replaceFirst(".jsonl"));
        try {
            if (Files.isRegularFile(whole, LinkOption.NOFOLLOW_LINKS)
                    && Files.isRegularFile(old, LinkOption.NOFOLLOW_LINKS)) {
                final long differs = Files.mismatch(old, whole);
                if (differs == -1 || differs == Files.size(old)) {
                    Files.delete(old);
                }
            }
        } catch (IOException ex) {
            throw new IOException("cannot retire " + old + ": " + ex.getMessage(), ex);
        }
    }

    /**
     * Says whether a work record is a removed task's.
     *
     * @param path The record.
     * @return Whether its name is a removed one's.
     */
    static boolean isRemovedWork(final Path path) {
        return REMOVED_WORK.matcher(String.valueOf(path.getFileName())).find();
    }

    /**
     * Says whether an event log is a removed task's.
     *
     * @param path The log.
     * @return Whether its name is a removed one's.
     */
    static boolean isRemovedLog(final Path path) {
        return REMOVED_LOG.matcher(String.valueOf(path.getFileName())).find();
    }

    private static Path staging(final Path to) throws IOException {
        return Files.createTempFile(
                to.getParent(),
                ".keep-",
                ".tmp",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
    }

    private static long stage(final Path from, final Path staged) throws IOException {
        try (FileChannel source =
                        FileChannel.open(from, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
                FileChannel target = FileChannel.open(staged, StandardOpenOption.WRITE)) {
            final long length = completeLength(source);
            long done = 0;
            while (done < length) {
                final long moved = source.transferTo(done, length - done, target);
                if (moved <= 0) {
                    throw new IOException(from + " ended before the length it had");
                }
                done += moved;
            }
            return length;
        }
    }

    /** Returns where a log's last complete line ends, without reading all of a long log. */
    private static long completeLength(final FileChannel log) throws IOException {
        long end = log.size();
        final ByteBuffer buffer = ByteBuffer.allocate(BACKWARD);
        while (end > 0) {
            final long start = Math.max(0, end - BACKWARD);
            buffer.clear();
            buffer.limit((int) (end - start));
            long at = start;
            while (buffer.hasRemaining()) {
                final int read = log.read(buffer, at);
                if (read < 0) {
                    throw new IOException("the record ended before the length it had");
                }
                at += read;
            }
            for (int i = buffer.position() - 1; i >= 0; i--) {
                if (buffer.get(i) == '\n') {
                    return start + i + 1;
                }
            }
            end = start;
        }
        return 0;
    }

    /**
     * Says whether one record of a task replaces another of it.
     *
     * @param source The record that would be written.
     * @param target The record that is there.
     * @param replacesLegacy Whether the source wins when both lack an update time.
     * @return Whether the source is the later.
     */
    private static boolean replaces(
            final WorkRecord source, final WorkRecord target, final boolean replacesLegacy) {
        final Instant from = source.updatedAt();
        final Instant to = target.updatedAt();
        if (from == null) {
            return to == null && replacesLegacy;
        }
        return to == null || from.isAfter(to);
    }

    /**
     * Reads a work record's identity and update time.
     *
     * @param record The record's bytes.
     * @return Its identity and update time.
     * @throws IOException When the bytes are no work record.
     */
    private static WorkRecord workRecord(final byte[] record) throws IOException {
        final Object document;
        try {
            document = Json.parseExact(new String(record, StandardCharsets.UTF_8));
        } catch (RuntimeException ex) {
            throw new IOException("it is no work record", ex);
        }
        if (document instanceof Map<?, ?> fields
                && fields.get("task") instanceof String task
                && fields.get("startedAt") instanceof String startedAt) {
            if (!fields.containsKey("updatedAt")) {
                return new WorkRecord(task + "\n" + startedAt, null);
            }
            if (fields.get("updatedAt") instanceof String updatedAt) {
                try {
                    return new WorkRecord(task + "\n" + startedAt, Instant.parse(updatedAt));
                } catch (DateTimeParseException ex) {
                    throw new IOException("its updatedAt is no instant", ex);
                }
            }
            throw new IOException("its updatedAt is no instant");
        }
        throw new IOException("it is no work record");
    }

    /**
     * Reads a file whole, never following a link.
     *
     * @param file The file.
     * @return Its bytes.
     * @throws IOException When it cannot be read.
     */
    private static byte[] readWhole(final Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            return in.readAllBytes();
        }
    }
}
