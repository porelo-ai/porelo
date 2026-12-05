package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Archives cannot disclose agent output without opt-in or replace an existing file. */
class TaskLogArchivingTest {
    @TempDir Path dir;

    @Test
    void machineArchivesArePrivateAndAgentOutputRemainsOptIn() throws Exception {
        final Path log = Files.writeString(dir.resolve("task.log"), "agent output");
        final var service =
                new TaskLogArchiving(
                        dir.resolve("archives"),
                        Clock.fixed(Instant.EPOCH, ZoneOffset.UTC),
                        task -> List.of(log),
                        task -> Map.of("status.txt", "stopped (exit 69)"));
        final var result =
                service.archive(new TaskLogArchiving.Request("porelo-project_work", null, false));
        assertThat(Files.getPosixFilePermissions(result.path().getParent()))
                .as("private machine archive directory")
                .isEqualTo(PosixFilePermissions.fromString("rwx------"));
        assertThat(Files.getPosixFilePermissions(result.path()))
                .as("private archive")
                .isEqualTo(PosixFilePermissions.fromString("rw-------"));
        try (ZipFile zip = new ZipFile(result.path().toFile())) {
            assertThat(zip.getEntry("project_work/task.log"))
                    .as("agent output was not requested")
                    .isNull();
            assertThat(
                            new String(
                                    zip.getInputStream(zip.getEntry("project_work/status.txt"))
                                            .readAllBytes(),
                                    java.nio.charset.StandardCharsets.UTF_8))
                    .as("report refusals remain in the archive")
                    .isEqualTo("stopped (exit 69)");
        }
        final Path explicit = dir.resolve("explicit.zip");
        service.archive(new TaskLogArchiving.Request("porelo-project_work", explicit, true));
        try (ZipFile zip = new ZipFile(explicit.toFile())) {
            assertThat(zip.getEntry("project_work/task.log"))
                    .as("explicit agent-output opt-in")
                    .isNotNull();
        }
        final byte[] before = Files.readAllBytes(explicit);
        assertThatThrownBy(
                        () ->
                                service.archive(
                                        new TaskLogArchiving.Request(
                                                "porelo-project_work", explicit, true)))
                .as("an archive cannot overwrite another file")
                .isInstanceOf(java.nio.file.FileAlreadyExistsException.class);
        assertThat(Files.readAllBytes(explicit))
                .as("existing archive survives")
                .containsExactly(before);
    }
}
