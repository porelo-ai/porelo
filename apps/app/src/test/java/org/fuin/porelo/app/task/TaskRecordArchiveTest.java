package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.messaging.MessageRecord;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What a removed task's records become: an owner-only copy of its mail, a journal nobody reads. */
class TaskRecordArchiveTest {

    private static final String CONTAINER = "porelo-web-x";

    @TempDir Path dir;

    private PoreloContext context() {
        return new PoreloContext(
                new FakeCommandRunner(),
                new PoreloPaths(
                        new XdgPaths(
                                dir.resolve("config"),
                                dir.resolve("data"),
                                dir.resolve("state"),
                                dir.resolve("run"),
                                dir),
                        dir.resolve("bin")),
                arguments -> 0);
    }

    private static Mailbox recorded(PoreloContext context) throws Exception {
        final Mailbox mailbox = new Mailbox(context.paths().messaging().mailbox(CONTAINER));
        mailbox.create();
        new MessageRecord(mailbox).append(MessageRecord.TAKEN, "m-1.json", "m-1", "signed");
        return mailbox;
    }

    private static List<Path> archived(PoreloContext context) throws Exception {
        final Path archive = context.paths().messaging().archive();
        if (!Files.isDirectory(archive, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        try (var found = Files.list(archive)) {
            return found.toList();
        }
    }

    private static String modes(Path path) throws Exception {
        return PosixFilePermissions.toString(
                Files.getPosixFilePermissions(path, java.nio.file.LinkOption.NOFOLLOW_LINKS));
    }

    @Test
    void theRecordIsCopiedOwnerOnlyUnderAStampedNameWithoutItsLocks() throws Exception {
        final PoreloContext context = context();
        final Mailbox mailbox = recorded(context);
        final String recorded = Files.readString(mailbox.record().resolve(MessageRecord.FILE));
        Files.writeString(mailbox.record().resolve("other.lock"), "");

        new TaskRecordArchive(context).keepRecord(CONTAINER);

        final Path kept = archived(context).getFirst();
        assertThat(archived(context)).hasSize(1);
        assertThat(kept.getFileName().toString())
                .as("stamped, so a name removed twice keeps both")
                .matches(CONTAINER + "-\\d{8}T\\d{9}Z");
        assertThat(kept.resolve(MessageRecord.FILE)).hasContent(recorded);
        try (var copied = Files.walk(kept)) {
            assertThat(copied.map(path -> path.getFileName().toString()))
                    .as("a lock is no record")
                    .noneMatch(name -> name.endsWith(".lock"));
        }
        assertThat(modes(context.paths().messaging().archive())).isEqualTo("rwx------");
        assertThat(modes(kept)).isEqualTo("rwx------");
        assertThat(modes(kept.resolve(MessageRecord.FILE))).isEqualTo("rw-------");
        assertThat(mailbox.record()).as("the record itself is left to the removal").isDirectory();
    }

    @Test
    void aTaskWithoutARecordMakesNoArchive() {
        final PoreloContext context = context();

        new TaskRecordArchive(context).keepRecord(CONTAINER);

        assertThat(context.paths().messaging().archive()).doesNotExist();
    }

    @Test
    void anArchiveThatIsALinkIsRefusedAndNothingIsCopiedThrough() throws Exception {
        final PoreloContext context = context();
        recorded(context);
        final Path archive = context.paths().messaging().archive();
        final Path elsewhere = Files.createDirectories(dir.resolve("elsewhere"));
        Files.createDirectories(archive.getParent());
        Files.createSymbolicLink(archive, elsewhere);

        assertThatThrownBy(() -> new TaskRecordArchive(context).keepRecord(CONTAINER))
                .isInstanceOf(java.io.UncheckedIOException.class)
                .hasMessage(
                        "Could not copy the mail record of "
                                + CONTAINER
                                + " into "
                                + archive
                                + " ("
                                + archive
                                + " is a link or not a directory); the task is not removed, and"
                                + " removing it again tries the copy once more");
        try (var through = Files.list(elsewhere)) {
            assertThat(through).as("nothing reached the link's target").isEmpty();
        }
    }

    @Test
    void aCopyThatFailsLeavesNoHalfOfItself() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(
                "root".equals(System.getProperty("user.name")), "root reads an unreadable file");
        final PoreloContext context = context();
        final Mailbox mailbox = recorded(context);
        final Path unreadable = mailbox.record().resolve("zz-unreadable");
        Files.writeString(unreadable, "kept\n");
        Files.setPosixFilePermissions(unreadable, PosixFilePermissions.fromString("---------"));

        assertThatThrownBy(() -> new TaskRecordArchive(context).keepRecord(CONTAINER))
                .hasMessageStartingWith("Could not copy the mail record of " + CONTAINER);

        assertThat(archived(context)).isEmpty();
    }

    @Test
    void aRemovedTasksJournalIsRenamedSoNoLaterTaskReadsIt() throws Exception {
        final PoreloContext context = context();
        final Path journal = context.paths().tasks().clearanceJournal(CONTAINER);
        Files.createDirectories(journal.getParent());
        Files.writeString(journal, "{\"granted\":\"marker\"}\n");

        new TaskRecordArchive(context).closeJournal(CONTAINER);

        assertThat(journal).doesNotExist();
        try (var beside = Files.list(journal.getParent())) {
            assertThat(beside.toList())
                    .singleElement()
                    .satisfies(
                            kept -> {
                                assertThat(kept.getFileName().toString())
                                        .matches(
                                                java.util.regex.Pattern.quote(CONTAINER)
                                                        + "\\.removed-\\d+\\.jsonl");
                                assertThat(kept).hasContent("{\"granted\":\"marker\"}\n");
                            });
        }
    }

    @Test
    void noJournalIsNothingToRename() {
        final PoreloContext context = context();

        new TaskRecordArchive(context).closeJournal(CONTAINER);

        assertThat(context.paths().tasks().clearanceJournal(CONTAINER).getParent()).doesNotExist();
    }

    @Test
    void aTreeIsDeletedAndAMissingOneIsNoFailure() throws Exception {
        final Path tree = Files.createDirectories(dir.resolve("tree/inner"));
        Files.writeString(tree.resolve("file"), "marker");

        TaskRecordArchive.deleteTree(dir.resolve("tree"));
        TaskRecordArchive.deleteTree(dir.resolve("missing"));

        assertThat(dir.resolve("tree")).doesNotExist();
    }
}
