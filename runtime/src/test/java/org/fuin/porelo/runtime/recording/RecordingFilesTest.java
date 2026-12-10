package org.fuin.porelo.runtime.recording;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.runtime.ContainerException;
import org.fuin.porelo.runtime.container.FileRead;
import org.fuin.porelo.runtime.container.TaskFiles;
import org.fuin.porelo.runtime.container.TaskFilesContract;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** Runs the {@link TaskFiles} contract against the recording runtime, in memory. */
class RecordingFilesTest extends TaskFilesContract {

    private final RecordingRuntime runtime = new RecordingRuntime();

    @Override
    protected TaskFiles given(final Map<String, There> paths) {
        final RecordingRuntime.Task task = new RecordingRuntime.Task(TASK, "a1b2c3");
        paths.forEach(
                (path, there) -> {
                    switch (there) {
                        case Regular regular -> task.files.put(path, regular.content());
                        case Linked _ -> task.links.add(path);
                        case NotAFile _ -> task.directories.add(path);
                    }
                });
        runtime.state().tasks.put(TASK, task);
        return runtime.files();
    }

    @Override
    protected @Nullable Written written(final String path) {
        final RecordingRuntime.Task task = runtime.state().tasks.get(TASK);
        final String content = task.files.get(path);
        final String mode = task.modes.get(path);
        final String owner = task.owners.get(path);
        if (content == null
                || mode == null
                || owner == null
                || !task.directories.contains(path.substring(0, path.lastIndexOf('/')))) {
            return null;
        }
        return new Written(content, mode, owner);
    }

    @Override
    protected boolean reached() {
        return runtime.state().asked.stream()
                .anyMatch(
                        line ->
                                runtime.state()
                                        .tasks
                                        .containsKey(line.substring(line.indexOf(' ') + 1)));
    }

    @Test
    void recordsEachCallByItsMethodAndTheContainerItNamed() throws IOException {
        final TaskFiles files = given(Map.of("/workspace/notes.md", new Regular("marker\n")));
        final Path content = Files.writeString(directory.resolve("content"), "marker\n");

        files.read(TASK, "/workspace/notes.md", 10, directory.resolve("read"));
        files.write(TASK, "/workspace/other.md", content, "644");
        files.copyOut(TASK, "/workspace/notes.md", directory.resolve("copy"));

        assertThat(runtime.state().asked)
                .containsExactly("read " + TASK, "write " + TASK, "copyOut " + TASK);
    }

    @Test
    void aPathBelowALinkLeadsThroughIt() {
        final TaskFiles files = given(Map.of("/workspace/link", new Linked()));

        assertThat(files.read(TASK, "/workspace/link/notes.md", 10, directory.resolve("read")))
                .isEqualTo(new FileRead(FileRead.Outcome.LINKED, 4));
    }

    @Test
    void copiesAFileOrADirectoryOut() throws IOException {
        final TaskFiles files =
                given(
                        Map.of(
                                "/home/agent/.example/settings", new Regular("one\n"),
                                "/home/agent/.example/keys/marker", new Regular("two\n")));

        files.copyOut(TASK, "/home/agent/.example", directory.resolve("copy"));
        files.copyOut(TASK, "/home/agent/.example/settings", directory.resolve("settings"));

        assertThat(directory.resolve("copy/settings")).content().isEqualTo("one\n");
        assertThat(directory.resolve("copy/keys/marker")).content().isEqualTo("two\n");
        assertThat(directory.resolve("settings")).content().isEqualTo("one\n");
    }

    @Test
    void copyingOutWhatIsNotThereFails() {
        final TaskFiles files = given(Map.of());

        assertThatThrownBy(() -> files.copyOut(TASK, "/workspace/gone", directory.resolve("copy")))
                .isInstanceOf(ContainerException.class)
                .hasMessageContaining("/workspace/gone");
    }

    @Test
    void aWriteBelowARegularFileSaysWhichStepFailed() throws IOException {
        final TaskFiles files = given(Map.of("/workspace/notes.md", new Regular("marker\n")));
        final Path content = Files.writeString(directory.resolve("content"), "marker\n");

        assertThat(files.write(TASK, "/workspace/notes.md/inner", content, "644"))
                .isEqualTo(
                        "Could not create the directory for /workspace/notes.md/inner in " + TASK);
        assertThat(runtime.state().tasks.get(TASK).files).containsOnlyKeys("/workspace/notes.md");
    }

    @Test
    void aLoginContainerIsWrittenAsPodmanPassesItsNameThrough() throws IOException {
        final TaskFiles files = given(Map.of());
        final RecordingRuntime.Task login =
                new RecordingRuntime.Task("porelo-login-1700000000000", "b0b0b0");
        runtime.state().logins.put(login.name, login);
        final Path content = Files.writeString(directory.resolve("content"), "marker\n");

        assertThat(files.write(login.name, "/home/agent/marker", content, "600")).isNull();
        assertThat(login.files).containsEntry("/home/agent/marker", "marker\n");
    }
}
