package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.TaskIdentityFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.HelperPid;
import org.fuin.porelo.wire.Sidecar;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

/**
 * Harm where it is wrong: a build's database runs on for days beside a task that cannot reach it
 * any more, or a build loses the containers it is using.
 */
@ExtendWith({OwnPorelo.class, NoPodman.class})
class ContainersKeepingTest {

    private static final String TASK = StartRunPinTest.CONTAINER;

    private static final String ID = "a".repeat(64);

    @TempDir Path dir;

    private final List<String> said = new ArrayList<>();

    private final List<String> cleaned = new ArrayList<>();

    private @Nullable String left;

    private Path pid;

    private ContainersKeeping keeping;

    @BeforeEach
    void aRunningTask() throws IOException {
        final RecordingRuntime runtime = new RecordingRuntime();
        final PoreloContext context =
                StartRunPinTest.context(new FakeCommandRunner(), dir)
                        .withRuntimes(settings -> runtime);
        TaskIdentityFixture.running(context.paths(), TASK, "acme", "t1", ID);
        final RecordingRuntime.Task task = new RecordingRuntime.Task(TASK, ID);
        task.running = true;
        task.since = "2026-11-14T08:00:00Z";
        task.labels.put(Sidecar.PROJECT_LABEL, "acme");
        task.labels.put(Sidecar.CLASS_LABEL, "online");
        task.labels.put(Sidecar.TASK_LABEL, "t1");
        runtime.state().tasks.put(TASK, task);
        pid = context.paths().tasks().containerState(TASK).resolve("containers.pid");
        keeping =
                new ContainersKeeping(
                        context,
                        said::add,
                        container -> {
                            cleaned.add(container);
                            return left;
                        });
    }

    @Test
    void aKilledServersContainersAreEndedOnce() throws IOException {
        Files.writeString(pid, "999999999 1");

        keeping.look(List.of(TASK));
        keeping.look(List.of(TASK));

        assertThat(cleaned).containsExactly(TASK);
        assertThat(said).singleElement().asString().contains(TASK, "was killed");
    }

    @Test
    void whatIsLeftIsTriedAgain() throws IOException {
        Files.writeString(pid, "999999999 1");
        left = "marker";
        keeping.look(List.of(TASK));
        left = null;

        keeping.look(List.of(TASK));

        assertThat(cleaned).hasSize(2);
        assertThat(said).hasSize(1);
    }

    @Test
    void aLaterServersEndIsSeenToo() throws IOException {
        Files.writeString(pid, "999999999 1");
        keeping.look(List.of(TASK));
        Files.writeString(pid, "999999999 2");

        keeping.look(List.of(TASK));

        assertThat(cleaned).hasSize(2);
    }

    @Test
    void aRunningServerAndATaskWithoutOneAreLeftAlone() throws IOException {
        keeping.look(List.of(TASK));
        HelperPid.record(pid);

        keeping.look(List.of(TASK));

        assertThat(cleaned).isEmpty();
    }
}
