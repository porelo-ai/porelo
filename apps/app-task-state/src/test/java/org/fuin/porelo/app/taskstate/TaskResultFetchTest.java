package org.fuin.porelo.app.taskstate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.ContainerException;
import org.fuin.porelo.runtime.container.FileRead;
import org.fuin.porelo.runtime.container.FileRead.Outcome;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** What is made of a result that is fetched out of its task, whose box is not on this machine. */
class TaskResultFetchTest {

    private static final String TASK = "porelo-uc-work";

    @TempDir Path dir;

    /** What the next read answers, {@code null} for a task that does not run. */
    private @Nullable FileRead ends = new FileRead(Outcome.READ, 0);

    private String content = "{\"idea\":1}";

    private boolean unreachable;

    private TaskResult result;

    @BeforeEach
    void aTaskWhoseBoxIsInIt() throws IOException {
        final PoreloPaths paths =
                new PoreloPaths(
                        new XdgPaths(
                                dir.resolve("config"),
                                dir.resolve("data"),
                                dir.resolve("state"),
                                dir.resolve("run"),
                                dir),
                        dir.resolve("bin"));
        result =
                new TaskResult(
                        paths,
                        (container, path, most, target) -> {
                            assertThat(path).isEqualTo("/run/porelo/result/idea.json");
                            assertThat(target).as("a new file each time").isEmptyFile();
                            if (unreachable) {
                                throw new ContainerException("it took too long");
                            }
                            if (ends != null && ends.outcome() == Outcome.READ) {
                                Files.writeString(
                                        target,
                                        content.substring(
                                                0, (int) Math.min(most, content.length())));
                            }
                            return ends;
                        });
        result.prepare(TASK, "idea.json");
        result.fetched(TASK);
    }

    // Harm: a link, a pipe or half a file of the agent's passes for its result.
    @ParameterizedTest
    @CsvSource({
        "READ, 0, HANDED",
        "MISSING, 3, MISSING",
        "LINKED, 4, UNREADABLE",
        "NOT_A_FILE, 5, UNREADABLE",
        "FAILED, 1, UNREADABLE"
    })
    void eachEndOfTheReadIsAStateOfTheResult(
            final Outcome outcome, final int exit, final TaskResult.State state)
            throws IOException {
        ends = new FileRead(outcome, exit);

        assertThat(result.take(TASK)).extracting(TaskResult.Taken::state).isEqualTo(state);
    }

    // Harm: a size is told that nobody read, or a cut file is handed back as whole.
    @Test
    void aFileThatIsTooLargeIsSaidToBeMoreThanTheBound() throws IOException {
        content = "a".repeat(3 * TaskResult.MOST);

        assertThat(result.take(TASK))
                .isEqualTo(
                        new TaskResult.Taken(
                                "idea.json", TaskResult.State.TOO_LARGE, TaskResult.MOST + 1L));
        assertThat(result.takeAtEnd(TASK))
                .contains("is larger than 1 MiB", "in the task " + TASK)
                .contains("/run/porelo/result/idea.json");
    }

    // Harm: the runtime fails once, and the result somebody already had is gone.
    @ParameterizedTest
    @CsvSource({"false, 125", "false, -1", "true, 0"})
    void aFetchThatFailsIsSaidAndKeepsWhatWasKept(final boolean thrown, final int exit)
            throws IOException {
        result.take(TASK);
        unreachable = thrown;
        ends = new FileRead(Outcome.FAILED, exit);

        assertThatThrownBy(() -> result.take(TASK)).isInstanceOf(IOException.class);

        assertThat(result.answer(TASK))
                .extracting(TaskResult.Answer::content)
                .isEqualTo("{\"idea\":1}");
    }

    // Harm: a look at a stopped or removed task makes its kept result a missing one.
    @Test
    void aTaskThatDoesNotRunKeepsWhatWasKept() throws IOException {
        result.take(TASK);
        ends = null;

        assertThat(result.take(TASK))
                .extracting(TaskResult.Taken::state)
                .isEqualTo(TaskResult.State.HANDED);
        result.ended(TASK);

        assertThat(result.answer(TASK))
                .extracting(TaskResult.Answer::content)
                .isEqualTo("{\"idea\":1}");
    }

    // Harm: an agent writes over a result that could not be fetched.
    @Test
    void noAgentRunsAgainWhileTheResultCannotBeFetched() {
        unreachable = true;

        assertThatThrownBy(() -> result.keepBeforeAgent(TASK))
                .isInstanceOfSatisfying(
                        TaskResult.NotKept.class,
                        kept ->
                                assertThat(kept.refused(TASK))
                                        .contains("The file is still there, in the task " + TASK));
    }
}
