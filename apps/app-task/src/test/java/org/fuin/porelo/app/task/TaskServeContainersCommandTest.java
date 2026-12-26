package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.containers.ContainerCleanup;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/** What the helper for a build's containers refuses before it answers anybody. */
class TaskServeContainersCommandTest {

    @TempDir private Path dir;

    private final StringWriter err = new StringWriter();

    private final TaskServeContainersCommand command = new TaskServeContainersCommand();

    private StepWorld world;

    private Path state;

    @BeforeEach
    void aTaskIsMade() throws IOException {
        world = new StepWorld(dir, new FakeCommandRunner());
        state = world.context.paths().tasks().containerState(StepWorld.CONTAINER);
        Files.createDirectories(state);
        Files.writeString(state.resolve(Sidecar.RECORDED_ID), "a".repeat(64));
    }

    private int run(final String mark) {
        command.setContext(world.context);
        return new CommandLine(command)
                .setErr(new PrintWriter(err, true))
                .execute(
                        StepWorld.CONTAINER,
                        "--port=1",
                        "--run=" + mark,
                        "--pid-file=" + state.resolve("containers.pid"));
    }

    @Test
    void aMarkThatIsNoneIsWrongUse() {
        assertThat(run(" ")).isEqualTo(64);
        assertThat(err.toString()).contains("is no run's mark");
    }

    @Test
    void itsLogEndsAtABound() {
        // Harm: a program in the task that connects and leaves again fills this host's disk.
        for (int i = 0; i < TaskServeContainersCommand.MOST_LINES + 10; i++) {
            run(" ");
        }

        assertThat(err.toString().lines().count())
                .isEqualTo(TaskServeContainersCommand.MOST_LINES + 1);
        assertThat(err.toString()).endsWith("not written any more" + System.lineSeparator());
    }

    @Test
    void aNetworkThatIsLeftAloneIsNamedInItsLog() {
        // Harm: the log says that something is left, and not what.
        assertThatThrownBy(
                        () ->
                                TaskServeContainersCommand.requireNothing(
                                        new ContainerCleanup.Left(
                                                List.of(),
                                                List.of(),
                                                List.of("beside-1"),
                                                List.of("in use"))))
                .isInstanceOf(IOException.class)
                .hasMessage("what a build of the task started is left: networks beside-1; in use");
    }

    @Test
    void aTaskWithoutSettledImagesIsServedNothing() {
        // Harm: a helper started by a wrong caller starts containers no project named.
        assertThat(run("2026-12-26T10:00:00Z")).isEqualTo(70);
        assertThat(err.toString()).contains("cannot be served");
        assertThat(state.resolve("containers.pid")).doesNotExist();
    }

    // Harm: the task's stop fails, or what a link names is deleted with its records.
    @Test
    void theRecordsGoWithTheFoldersInThemAndNoLinkIsFollowed(@TempDir final Path home)
            throws IOException {
        final Path kept = Files.createDirectory(home.resolve("kept"));
        Files.writeString(kept.resolve("marker"), "marker");
        final Path records = Files.createDirectory(home.resolve("records"));
        Files.writeString(records.resolve("one.json"), "{}");
        Files.createDirectory(records.resolve("waiting-0123456789abcdef"));
        Files.writeString(records.resolve("waiting-0123456789abcdef/go"), "");
        Files.createSymbolicLink(records.resolve("link"), kept);

        TaskServeContainersCommand.delete(records);

        assertThat(records).doesNotExist();
        assertThat(kept.resolve("marker")).hasContent("marker");
    }
}
