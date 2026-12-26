package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.wire.Directories;

/**
 * Keeps what a removed task recorded, before its removal forgets it: its mail record, copied into
 * the mail archive, and its clearance journal, renamed so that no later task reads it.
 *
 * <p>For a removed container only: {@link TaskStopper} calls it under the task's reservation, once
 * the container is gone or, for a task whose start never finished, before anything is forgotten. It
 * takes no lock of its own beyond the mail record's, which the daemon's appends hold too; the
 * reservation is its caller's.
 */
final class TaskRecordArchive {

    private final PoreloContext context;

    /**
     * Constructor.
     *
     * @param context Where the paths come from.
     */
    TaskRecordArchive(PoreloContext context) {
        this.context = context;
    }

    /**
     * Keeps a task's record of its mail in the mail archive, or says that it could not.
     *
     * @param container The task being removed.
     * @throws java.io.UncheckedIOException The record could not be copied; nothing of the task was
     *     forgotten yet, and no part of a copy is left.
     */
    void keepRecord(String container) {
        try {
            archiveRecord(container);
        } catch (final IOException ex) {
            throw new java.io.UncheckedIOException(
                    "Could not copy the mail record of "
                            + container
                            + " into "
                            + context.paths().messaging().archive()
                            + " ("
                            + ex.getMessage()
                            + "); the task is not removed, and removing it again tries the copy"
                            + " once more",
                    ex);
        }
    }

    /**
     * Keeps a removed task's record of its mail - the hash-chained log and what the transports
     * marked - in the mail archive, before its mailbox goes with it.
     *
     * <p>Outside the mailboxes: a retired name is taken while anything of its mailbox is left, and
     * a record kept in it held the name of a task removed with signed, recorded mail. Copied under
     * the record's own lock, so a line the daemon appends meanwhile is in the copy whole or not at
     * all. Owner-only from the moment each directory is made. A copy that fails is removed again.
     *
     * @param container The removed task.
     * @throws IOException The record could not be copied.
     */
    private void archiveRecord(String container) throws IOException {
        final Mailbox mailbox = new Mailbox(context.paths().messaging().mailbox(container));
        final Path record = mailbox.record();
        if (!Files.isDirectory(record, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try {
            FileLocks.holdingInside(
                    record.resolve(".record.lock"),
                    () -> {
                        copyRecord(container, record);
                        return Boolean.TRUE;
                    });
        } catch (final java.nio.file.NoSuchFileException ex) {
            if (Files.isDirectory(record, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                throw ex;
            }
            // Its record went meanwhile: nothing is left to keep.
        }
    }

    private static final java.util.Set<java.nio.file.attribute.PosixFilePermission> OWNER_DIR =
            java.nio.file.attribute.PosixFilePermissions.fromString("rwx------");

    private void copyRecord(String container, Path record) throws IOException {
        final List<Path> files;
        try (java.util.stream.Stream<Path> tree = Files.walk(record)) {
            files =
                    tree.filter(
                                    path ->
                                            Files.isRegularFile(
                                                            path,
                                                            java.nio.file.LinkOption.NOFOLLOW_LINKS)
                                                    && !path.getFileName()
                                                            .toString()
                                                            .endsWith(".lock"))
                            .toList();
        }
        if (files.isEmpty()) {
            return;
        }
        final Path archive = context.paths().messaging().archive();
        Directories.create(archive.getParent());
        ownerOnly(archive);
        // Stamped, so a name started again and removed again keeps both.
        final String stamp =
                java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmssSSS'Z'")
                        .withZone(java.time.ZoneOffset.UTC)
                        .format(java.time.Instant.now());
        final Path into = archive.resolve(container + "-" + stamp);
        Files.createDirectory(
                into, java.nio.file.attribute.PosixFilePermissions.asFileAttribute(OWNER_DIR));
        try {
            Files.setPosixFilePermissions(into, OWNER_DIR);
            for (final Path file : files) {
                final Path target = into.resolve(record.relativize(file).toString());
                makeOwnerOnly(
                        into, java.util.Objects.requireNonNull(target.getParent(), "a parent"));
                Files.copy(file, target, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);
                Files.setPosixFilePermissions(
                        target,
                        java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
            }
        } catch (final IOException | RuntimeException ex) {
            // No half of a copy is left: a removal tried again makes a whole one.
            deleteTree(into);
            throw ex;
        }
    }

    /** Makes the directories from {@code into} down to {@code directory}, each owner-only. */
    private static void makeOwnerOnly(Path into, Path directory) throws IOException {
        Path at = into;
        for (final Path name : into.relativize(directory)) {
            at = at.resolve(name);
            if (!Files.isDirectory(at, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                Files.createDirectory(
                        at,
                        java.nio.file.attribute.PosixFilePermissions.asFileAttribute(OWNER_DIR));
                Files.setPosixFilePermissions(at, OWNER_DIR);
            }
        }
    }

    /** Makes the mail archive owner-only, from its making on: the names in it are the tasks'. */
    private static void ownerOnly(Path archive) throws IOException {
        try {
            Files.createDirectory(
                    archive,
                    java.nio.file.attribute.PosixFilePermissions.asFileAttribute(OWNER_DIR));
        } catch (final java.nio.file.FileAlreadyExistsException there) {
            if (!Files.isDirectory(archive, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException(archive + " is a link or not a directory", there);
            }
        }
        Files.setPosixFilePermissions(archive, OWNER_DIR);
    }

    static void deleteTree(Path directory) {
        try (java.util.stream.Stream<Path> paths = Files.walk(directory)) {
            paths.sorted(java.util.Comparator.reverseOrder())
                    .forEach(
                            path -> {
                                try {
                                    Files.deleteIfExists(path);
                                } catch (java.io.IOException ex) {
                                    // Best effort: what is left is a directory the runtime clears
                                    // at logout.
                                }
                            });
        } catch (java.io.IOException ex) {
            // Same.
        }
    }

    /**
     * Keeps a removed task's clearance journal, under a name no later task will read.
     *
     * <p>A container name no longer carries a timestamp, so the next task of the same project and
     * name gets the same one - and a watcher reads its journal back so that a resumed task is not
     * asked twice. Left in place, the journal handed every decision of a removed task to a new one:
     * measured, when a grant from an earlier run left an address open that the new task never asked
     * for. Renamed rather than deleted, because it is an audit record.
     *
     * @param container The removed task's container.
     */
    void closeJournal(String container) {
        final Path journal = context.paths().tasks().clearanceJournal(container);
        if (!Files.isRegularFile(journal)) {
            return;
        }
        try {
            Files.move(
                    journal,
                    journal.resolveSibling(
                            container + ".removed-" + System.currentTimeMillis() + ".jsonl"));
        } catch (java.io.IOException ex) {
            // Kept where it is: the next task of this name then starts with its decisions, which is
            // what happened before this existed - worse, but nothing is lost.
        }
    }
}
