package org.fuin.porelo.app.project;

import static org.assertj.core.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.base.BackupRecords;
import org.junit.jupiter.api.Test;

/** An unrecorded backup cannot be removed and a failed removal stays recorded. */
class BackupDeletingTest {
    private final Path bundle = Path.of("/backup.bundle");
    private final List<String> effects = new ArrayList<>();

    private BackupDeleting service(boolean fail) {
        return new BackupDeleting(
                project -> List.of(project, project + ".other"),
                key ->
                        key.endsWith(".other")
                                ? List.of(
                                        new BackupRecords.Backup(Instant.EPOCH, bundle, 3, true, 4))
                                : List.of(),
                file -> {
                    effects.add("delete");
                    if (fail) throw new IOException("denied");
                    return true;
                },
                (key, file) -> effects.add("forget:" + key));
    }

    @Test
    void unknownAndPreviewedBackupsLeaveTheFileAndRecordsAlone() {
        assertThat(
                        service(false)
                                .delete(
                                        new BackupDeleting.Request(
                                                "project", Path.of("/unknown"), false))
                                .outcome())
                .as("unrecorded file is refused")
                .isEqualTo(BackupDeleting.Outcome.NO_SUCH_BACKUP);
        final var preview =
                service(false).delete(new BackupDeleting.Request("project", bundle, true));
        assertThat(preview.outcome()).as("dry run").isEqualTo(BackupDeleting.Outcome.PREVIEWED);
        assertThat(preview.refs()).as("recorded refs are retained").isEqualTo(3);
        assertThat(effects).as("neither call writes").isEmpty();
    }

    @Test
    void deletionFindsTheRepositoryKeyAndForgetsOnlyAfterRemovingTheFile() {
        assertThat(
                        service(false)
                                .delete(new BackupDeleting.Request("project", bundle, false))
                                .outcome())
                .as("deletion")
                .isEqualTo(BackupDeleting.Outcome.DELETED);
        assertThat(effects)
                .as("the matching repository record follows file removal")
                .containsExactly("delete", "forget:project.other");
    }

    @Test
    void aBundleRecordedUnderTheSecondKeyIsFoundWhileTheFirstKeyHoldsOtherRecords() {
        final Path other = Path.of("/other.bundle");
        final var service =
                new BackupDeleting(
                        project -> List.of(project, project + ".second"),
                        key ->
                                key.endsWith(".second")
                                        ? List.of(
                                                new BackupRecords.Backup(
                                                        Instant.EPOCH, bundle, 3, true, 4))
                                        : List.of(
                                                new BackupRecords.Backup(
                                                        Instant.EPOCH, other, 1, true, 2)),
                        file -> {
                            effects.add("delete:" + file);
                            return true;
                        },
                        (key, file) -> effects.add("forget:" + key + ":" + file));
        final var result = service.delete(new BackupDeleting.Request("project", bundle, false));
        assertThat(result.outcome())
                .as("the first key's other record does not end the search")
                .isEqualTo(BackupDeleting.Outcome.DELETED);
        assertThat(result.refs()).as("the second key's record").isEqualTo(3);
        assertThat(effects)
                .as("only the second key forgets the bundle")
                .containsExactly("delete:" + bundle, "forget:project.second:" + bundle);
    }

    @Test
    void failureLeavesTheRecordFindable() {
        final var result =
                service(true).delete(new BackupDeleting.Request("project", bundle, false));
        assertThat(result.outcome()).as("failed removal").isEqualTo(BackupDeleting.Outcome.FAILED);
        assertThat(result.failure())
                .as("transport can redact the original file failure")
                .isInstanceOf(IOException.class);
        assertThat(effects)
                .as("record is not forgotten after a failed delete")
                .containsExactly("delete");
    }
}
