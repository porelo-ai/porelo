package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Pins that the limit a task's start gave its runs is kept apart and read back at a resume. */
class RunLimitRecordedTest {

    @Test
    void theLimitIsKeptInEveryStateThatThereIsAndReadFromTheFirstThatReads(@TempDir Path dir)
            throws Exception {
        final Path runtime = Files.createDirectories(dir.resolve("runtime"));
        final Path durable = Files.createDirectories(dir.resolve("durable"));
        final Path absent = dir.resolve("absent");

        RunLimit.recordMinutes(List.of(runtime, durable, absent), 90);

        assertThat(absent).as("no directory is made for it").doesNotExist();
        assertThat(RunLimit.recordedMinutes(List.of(runtime, durable))).isEqualTo(90);
        Files.delete(runtime.resolve(RunLimit.RECORDED));
        assertThat(RunLimit.recordedMinutes(List.of(runtime, durable)))
                .as("after a reboot only the saved copy is left")
                .isEqualTo(90);
        Files.delete(durable.resolve(RunLimit.RECORDED));
        assertThat(RunLimit.recordedMinutes(List.of(runtime, durable))).isNull();
    }

    @Test
    void aNoteThatIsNoLimitIsNone(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve(RunLimit.RECORDED), "0");

        assertThat(RunLimit.recordedMinutes(List.of(dir))).isNull();
        Files.writeString(dir.resolve(RunLimit.RECORDED), "soon");
        assertThat(RunLimit.recordedMinutes(List.of(dir))).isNull();
    }

    @Test
    void theLimitIsAmongTheDurableFilesATaskKeepsThroughAReboot() {
        assertThat(TaskState.DURABLE).contains(RunLimit.RECORDED);
    }
}
