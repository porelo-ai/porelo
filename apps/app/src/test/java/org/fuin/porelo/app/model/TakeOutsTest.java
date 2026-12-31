package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.kernel.TaskPaths;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.Limits;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link TakeOuts}.
 *
 * <p>The harm guarded: a file larger than the project allows leaves a task, and nobody can tell
 * afterwards who took which file.
 */
class TakeOutsTest {

    private static final String TASK = "porelo-demo-shell-1";

    private static final String SHA = "a".repeat(64);

    @TempDir Path dir;

    private final List<String> events = new ArrayList<>();

    private TaskPaths paths;

    private TakeOuts takeOuts;

    @BeforeEach
    void aMachine() {
        paths =
                new PoreloPaths(
                                new XdgPaths(
                                        dir.resolve("config"),
                                        dir.resolve("data"),
                                        dir.resolve("state"),
                                        dir.resolve("run"),
                                        dir),
                                dir.resolve("bin"))
                        .tasks();
        takeOuts =
                new TakeOuts(
                        () -> paths,
                        Clock.fixed(Instant.parse("2030-01-01T00:00:00Z"), ZoneOffset.UTC),
                        (container, detail) -> events.add(container + ": " + detail));
    }

    private static void limit(final Path state, final String text) throws IOException {
        Files.createDirectories(state);
        Files.writeString(state.resolve(TaskRunner.TAKE_OUT_LIMIT_FILE), text);
    }

    @Test
    void theLimitIsTheOneTheTaskWasMadeWithAlsoAfterAReboot() throws IOException {
        limit(paths.taskRecord(TASK), "5\n");
        assertThat(takeOuts.limit(TASK)).as("only the saved copy is left").isEqualTo(5);

        limit(paths.containerState(TASK), "7");
        assertThat(takeOuts.limit(TASK)).isEqualTo(7);
    }

    @Test
    void aTaskMadeBeforeThereWasALimitHasTheDefault() throws IOException {
        Files.createDirectories(paths.containerState(TASK));

        assertThat(takeOuts.limit(TASK)).isEqualTo(Limits.DEFAULT_TAKE_OUT);
    }

    @Test
    void aLimitThatIsThereAndCannotBeReadIsNoDefault() throws IOException {
        for (final String broken : List.of("", "lots", "0", "-1", "99999999999999999999")) {
            limit(paths.containerState(TASK), broken);
            // The saved copy does not stand in for it either.
            limit(paths.taskRecord(TASK), "7");

            assertThatThrownBy(() -> takeOuts.limit(TASK))
                    .as("a limit of '%s'", broken)
                    .isInstanceOf(IOException.class);
        }

        Files.delete(paths.containerState(TASK).resolve(TaskRunner.TAKE_OUT_LIMIT_FILE));
        Files.createDirectory(paths.containerState(TASK).resolve(TaskRunner.TAKE_OUT_LIMIT_FILE));
        assertThatThrownBy(() -> takeOuts.limit(TASK))
                .as("something else in its place")
                .isInstanceOf(IOException.class);
    }

    @Test
    void theLimitIsSavedBeforeWhatMakesATaskOneThatComesBack() {
        // A save that breaks off leaves a task without its limit otherwise, which then has the
        // default instead of a smaller one.
        assertThat(TaskState.DURABLE)
                .containsSubsequence(
                        TaskRunner.TAKE_OUT_LIMIT_FILE,
                        org.fuin.porelo.wire.Sidecar.RECORDED_ID,
                        "task.json");
    }

    @Test
    void whoTookWhichFileIsWrittenDownForTheAccountAloneAndForEveryRun() throws IOException {
        takeOuts.taken(TASK, "r1", "/workspace/a\u202eb.pdf", 6, SHA, "someone");
        takeOuts.taken(TASK, "r2", "/workspace/two", 7, SHA, "other");

        assertThat(takeOuts.record(TASK))
                .containsExactly(
                        new TakeOuts.TakenFile(
                                "/workspace/a\u202eb.pdf",
                                6,
                                SHA,
                                "2030-01-01T00:00:00Z",
                                "someone",
                                "r1"),
                        new TakeOuts.TakenFile(
                                "/workspace/two", 7, SHA, "2030-01-01T00:00:00Z", "other", "r2"));
        assertThat(events)
                .as("the event log says it too")
                .hasSize(2)
                .first()
                .asString()
                .startsWith(TASK + ": ")
                .contains("/workspace/a\\u202eb.pdf", SHA, "someone")
                .as("a name of the agent's moves no terminal that shows the log")
                .doesNotContain("\u202e");
        final Path record = paths.takenFiles(TASK);
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(record)))
                .isEqualTo("rw-------");
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(record.getParent())))
                .isEqualTo("rwx------");
    }

    @Test
    void aRecordIsForgottenWithItsNameAlone() throws IOException {
        takeOuts.taken(TASK, "r1", "/a", 1, SHA, "someone");
        takeOuts.taken("porelo-demo-other", "r2", "/b", 1, SHA, "someone");
        assertThat(takeOuts.recorded(TASK)).isTrue();

        assertThat(takeOuts.forget(TASK)).isTrue();

        assertThat(takeOuts.recorded(TASK)).isFalse();
        assertThat(takeOuts.record(TASK)).isEmpty();
        assertThat(takeOuts.record("porelo-demo-other")).hasSize(1);
    }
}
