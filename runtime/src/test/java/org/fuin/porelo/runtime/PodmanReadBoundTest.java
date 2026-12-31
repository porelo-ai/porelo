package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.runtime.container.FileRead;
import org.fuin.porelo.runtime.container.TaskFiles;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests that a file read out of a container keeps its bound on this side too: what writes it runs
 * as the agent's own user, so nothing in the container is trusted to stop.
 */
class PodmanReadBoundTest {

    private static final String TASK = "porelo-shop-001";

    private static final String ID = "a1b2c3";

    @TempDir private Path directory;

    private TaskFiles answering(final String answer) {
        final StandInPodman standIn =
                new StandInPodman(directory, ID, List.of("sh) " + answer + ";;"));
        standIn.named();
        return new Podman(new ProcessCommandRunner(), standIn.executable())
                .recognizing(Map.of(TASK, ID)::get)
                .files();
    }

    @AfterEach
    void clearTheStandIn() {
        StandInPodman.cleared();
    }

    @Test
    void moreThanWasAskedForNeverReachesTheDisk() throws Exception {
        final Path target = directory.resolve("target");
        final TaskFiles files = answering("head -c 300000 /dev/zero; exit 0");

        final FileRead read = files.read(TASK, "/workspace/a", 100_000, target);

        assertThat(target).hasSize(100_000);
        assertThat(read.outcome())
                .as("what was cut is no whole file")
                .isEqualTo(FileRead.Outcome.FAILED);
    }

    @Test
    void asMuchAsWasAskedForIsWhole() throws Exception {
        final Path target = directory.resolve("target");
        final TaskFiles files = answering("head -c 100000 /dev/zero; exit 0");

        assertThat(files.read(TASK, "/workspace/a", 100_000, target).outcome())
                .isEqualTo(FileRead.Outcome.READ);
        assertThat(target).hasSize(100_000);
    }

    @Test
    @Timeout(30)
    void aReadThatIsInterruptedEndsPodman() throws Exception {
        final Path pid = directory.resolve("pid");
        final TaskFiles files =
                answering(
                        "echo $$ > '"
                                + pid
                                + ".new'; mv '"
                                + pid
                                + ".new' '"
                                + pid
                                + "'; exec sleep 20");
        final AtomicReference<Throwable> thrown = new AtomicReference<>();
        final Thread reading =
                Thread.ofPlatform()
                        .start(
                                () -> {
                                    try {
                                        files.read(
                                                TASK, "/workspace/a", 10, directory.resolve("t"));
                                    } catch (final Throwable ex) {
                                        thrown.set(ex);
                                    }
                                });
        while (!Files.exists(pid)) {
            Thread.sleep(20);
        }
        final ProcessHandle podman =
                ProcessHandle.of(Long.parseLong(Files.readString(pid).strip())).orElseThrow();

        reading.interrupt();
        reading.join(Duration.ofSeconds(10));

        assertThat(thrown.get()).isInstanceOf(ContainerException.class);
        for (int n = 0; n < 100 && podman.isAlive(); n++) {
            Thread.sleep(50);
        }
        assertThat(podman.isAlive()).isFalse();
    }
}
