package org.fuin.porelo.runtime.container;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import org.fuin.porelo.runtime.ContainerException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What every runtime with {@link TaskRestarts} does with a stopped task: written against the
 * interfaces alone, so each implementation runs it over its own way of holding containers.
 */
public abstract class TaskRestartsContract {

    /** The task Porelo recorded. */
    protected static final String TASK = "porelo-p-real";

    /** A name shaped like a task that Porelo has no record of. */
    protected static final String UNRECORDED = "porelo-p-fake";

    /** A file outside the task's workspace, where its agent keeps what is not its work tree. */
    private static final String OUTSIDE = "/home/agent/kept.txt";

    /**
     * Returns a runtime holding {@link #TASK} running, with nothing written in it yet.
     *
     * @return The runtime.
     */
    protected abstract ContainerRuntime given();

    /**
     * Writes a file in the running {@link #TASK} as its agent does, not through Porelo.
     *
     * @param path Its absolute path.
     * @param content What it holds.
     */
    protected abstract void agentWrites(String path, String content);

    /**
     * Tells whether anything at all reached a container since {@link #given}.
     *
     * @return {@code true} when something did.
     */
    protected abstract boolean reached();

    @TempDir protected Path directory;

    @Test
    void aStoppedTaskStartsAgainAsTheSameContainerWithItsFiles() {
        final ContainerRuntime runtime = given();
        final String id = runtime.containers().idOf(TASK).orElseThrow();
        agentWrites(OUTSIDE, "marker\n");
        assertThat(runtime.containers().stop(TASK)).as("stopped").isTrue();
        assertThat(runtime.containers().runs(TASK)).as("stopped").isEqualTo(RunAnswer.ENDED);

        final TaskRestarts restarts = runtime.restarts().orElseThrow();
        restarts.startAgain(TASK);

        assertThat(runtime.containers().runs(TASK)).as("it runs again").isEqualTo(RunAnswer.RUNS);
        assertThat(runtime.containers().idOf(TASK)).as("as the same container").contains(id);
        runtime.files().copyOut(TASK, OUTSIDE, directory.resolve("kept"));
        assertThat(directory.resolve("kept"))
                .as("with the file it wrote outside its workspace")
                .content()
                .isEqualTo("marker\n");
    }

    @Test
    void copiesAFileOutOfAStoppedTaskAndLeavesItStopped() {
        final ContainerRuntime runtime = given();
        agentWrites(OUTSIDE, "marker\n");
        runtime.containers().stop(TASK);

        runtime.restarts().orElseThrow().copyOut(TASK, OUTSIDE, directory.resolve("kept"));

        assertThat(directory.resolve("kept")).content().isEqualTo("marker\n");
        assertThat(runtime.containers().runs(TASK)).as("still stopped").isEqualTo(RunAnswer.ENDED);
    }

    @Test
    void aTaskNamePoreloHasNoRecordOfIsActedOnByNothing() {
        final TaskRestarts restarts = given().restarts().orElseThrow();

        assertThatThrownBy(() -> restarts.startAgain(UNRECORDED))
                .isInstanceOf(ContainerException.class);
        assertThatThrownBy(() -> restarts.copyOut(UNRECORDED, OUTSIDE, directory.resolve("kept")))
                .isInstanceOf(ContainerException.class);
        assertThat(reached()).isFalse();
    }
}
