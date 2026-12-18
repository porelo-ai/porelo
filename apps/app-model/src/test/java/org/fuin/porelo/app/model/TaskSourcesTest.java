package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.core.project.ProjectException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Where a task's work goes is read back as its start wrote it, or not at all. */
class TaskSourcesTest {

    private static final String SPLIT = "a".repeat(40);

    private static final String COMMIT = "b".repeat(40);

    private static final TaskSources SOURCES =
            new TaskSources(
                    "c".repeat(40),
                    List.of(
                            new TaskSources.Source(
                                    "vendor/lib",
                                    "https://forge.example/acme/lib.git",
                                    "porelo/t",
                                    true,
                                    SPLIT,
                                    COMMIT)));

    @TempDir Path dir;

    @Test
    void whatTheStartSettledIsReadBack() {
        SOURCES.writeTo(dir);

        assertThat(TaskSources.readFrom(dir)).isEqualTo(SOURCES);
    }

    @Test
    void aTaskWithoutSourcesWritesNoFile() {
        TaskSources.NONE.writeTo(dir);

        assertThat(dir.resolve(TaskSources.FILE)).doesNotExist();
        assertThat(TaskSources.readFrom(dir)).isEqualTo(TaskSources.NONE);
    }

    @Test
    void anEarlierTasksSourcesAreNotTheNextOnesOfItsName() {
        SOURCES.writeForGate(dir, "t");
        assertThat(TaskSources.waiting(dir, "t")).isEqualTo(SOURCES);

        TaskSources.NONE.writeForGate(dir, "t");

        assertThat(TaskSources.waiting(dir, "t")).isEqualTo(TaskSources.NONE);
    }

    @Test
    void aRecordThatDoesNotReadRefusesAndNamesNoAddress() throws IOException {
        for (final String broken :
                List.of(
                        "[]",
                        "{\"start\":\"\",\"sources\":[{}]}",
                        "{\"start\":\"\",\"sources\":[{\"directory\":\"../x\",\"address\":\"/srv/marker.git\","
                                + "\"branch\":\"b\",\"pushChecked\":true,\"split\":\""
                                + SPLIT
                                + "\",\"commit\":\""
                                + COMMIT
                                + "\"}]}",
                        "{\"start\":\"\",\"sources\":[{\"directory\":\"x\",\"address\":\"ext::marker\","
                                + "\"branch\":\"b\",\"pushChecked\":true,\"split\":\""
                                + SPLIT
                                + "\",\"commit\":\""
                                + COMMIT
                                + "\"}]}")) {
            Files.writeString(dir.resolve(TaskSources.FILE), broken);

            assertThatThrownBy(() -> TaskSources.readFrom(dir))
                    .as(broken)
                    .isInstanceOf(ProjectException.class)
                    .hasMessageNotContaining("marker");
            assertThat(TaskSources.listed(dir)).isEqualTo(TaskSources.NONE);
        }
    }

    @Test
    void aKeptBuildSourceIsReadBackAndOneWithoutIsWrittenAsBefore() throws IOException {
        final TaskSources.Source plain =
                new TaskSources.Source("lib", "/srv/lib.git", "b", true, SPLIT, COMMIT);
        final TaskSources.Source built =
                new TaskSources.Source(
                        "web",
                        "https://forge.example/web.git",
                        "b",
                        true,
                        SPLIT,
                        COMMIT,
                        new SubtreeSources.Build(
                                "stub-ci", "https://forge.example/", null, "ci-entry", null));
        final TaskSources sources = new TaskSources(COMMIT, List.of(plain, built));

        sources.writeTo(dir);

        assertThat(TaskSources.readFrom(dir)).isEqualTo(sources);
        new TaskSources(COMMIT, List.of(plain)).writeTo(dir);
        assertThat(Files.readString(dir.resolve(TaskSources.FILE))).doesNotContain("build");
    }
}
