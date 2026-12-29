package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.daemon.common.NoSuchTask;
import org.fuin.porelo.contracts.daemon.taskcontrol.CloseViewAnswer;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests what the daemon answers a window that closes a view; ending one is OpenViewTest's. */
class CloseViewTest {

    private static final String TASK = "porelo-uc-work";

    @TempDir private Path dir;

    private PoreloContext context() throws IOException {
        final XdgPaths xdg =
                new XdgPaths(
                        dir.resolve("config"),
                        dir.resolve("data"),
                        dir.resolve("state"),
                        dir.resolve("run"),
                        dir);
        final RecordingRuntime runtime = new RecordingRuntime();
        final PoreloContext context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                args -> 0)
                        .withRuntimes(settings -> runtime);
        final Path record = context.paths().tasks().taskRecord(TASK);
        final Path state = context.paths().tasks().containerState(TASK);
        Sidecar.recordId(record, "a".repeat(64));
        new Sidecar(Sidecar.VERSION, "uc", "guarded", "/rules", "/porelo", state.toString())
                .writeTo(record.resolve("sidecar.json"));
        Files.createDirectories(state);
        final RecordingRuntime.Task task = new RecordingRuntime.Task(TASK, "a".repeat(64));
        task.running = true;
        runtime.state().tasks.put(TASK, task);
        return context;
    }

    @Test
    void aTaskWithNoOpenViewIsAnsweredThatNoneWasOpen() throws IOException {
        assertThat(TaskLifecycleMethods.closeView(context(), TASK))
                .isEqualTo(new CloseViewAnswer(false));
    }

    // Harm: a name with a directory part ends a process some other file names.
    @Test
    void aNameNoTaskHoldsIsRefused() throws IOException {
        final PoreloContext context = context();

        for (final String name : new String[] {"porelo-uc-other", "../" + TASK, ""}) {
            assertThatThrownBy(() -> TaskLifecycleMethods.closeView(context, name))
                    .isInstanceOf(NoSuchTask.class);
        }
    }
}
