package org.fuin.porelo.runtime.container;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.runtime.ContainerException;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What every {@link TaskFiles} does with the same task's files: written against the interface
 * alone, so each implementation runs it over its own way of holding them.
 */
public abstract class TaskFilesContract {

    /** The task Porelo recorded. */
    protected static final String TASK = "porelo-p-real";

    /** A name shaped like a task that Porelo has no record of. */
    protected static final String UNRECORDED = "porelo-p-fake";

    /** What a path in the task's container is. */
    public sealed interface There {}

    /**
     * A regular file.
     *
     * @param content What it holds.
     */
    public record Regular(String content) implements There {}

    /** A link, or a path a link leads through. */
    public record Linked() implements There {}

    /** Something there that is no regular file, such as a directory. */
    public record NotAFile() implements There {}

    /**
     * A file as a write left it in the task's container.
     *
     * @param content What it holds.
     * @param mode Its mode.
     * @param owner The user that wrote it.
     */
    public record Written(String content, String mode, String owner) {}

    /**
     * Returns the files of a machine holding {@link #TASK} with these paths in its container; any
     * other path is not there.
     *
     * @param paths By absolute path.
     * @return The files.
     */
    protected abstract TaskFiles given(Map<String, There> paths);

    /**
     * Returns a file as the writes since {@link #given} left it, written whole in a directory made
     * first.
     *
     * @param path Its absolute path.
     * @return The file, or {@code null} when it was not written so.
     */
    protected abstract @Nullable Written written(String path);

    /**
     * Tells whether anything at all reached a container since {@link #given}.
     *
     * @return {@code true} when something did.
     */
    protected abstract boolean reached();

    @TempDir protected Path directory;

    private FileRead read(final TaskFiles files, final String path, final long most) {
        return files.read(TASK, path, most, directory.resolve("read"));
    }

    @Test
    void readsARegularFileIntoTheTarget() {
        final FileRead read =
                read(
                        given(Map.of("/workspace/notes.md", new Regular("marker\n"))),
                        "/workspace/notes.md",
                        1025);

        assertThat(read.outcome()).isEqualTo(FileRead.Outcome.READ);
        assertThat(directory.resolve("read")).content().isEqualTo("marker\n");
    }

    @Test
    void readsAtMostTheBytesAskedFor() {
        read(
                given(Map.of("/workspace/notes.md", new Regular("marker\n"))),
                "/workspace/notes.md",
                3);

        assertThat(directory.resolve("read")).content().isEqualTo("mar");
    }

    @Test
    void refusesAMissingFileALinkAndWhatIsNoRegularFileEachByItsOwnOutcome() {
        final TaskFiles files =
                given(Map.of("/workspace/link", new Linked(), "/workspace/dir", new NotAFile()));

        assertThat(read(files, "/workspace/gone", 10).outcome())
                .isEqualTo(FileRead.Outcome.MISSING);
        assertThat(read(files, "/workspace/link", 10).outcome()).isEqualTo(FileRead.Outcome.LINKED);
        assertThat(read(files, "/workspace/dir", 10).outcome())
                .isEqualTo(FileRead.Outcome.NOT_A_FILE);
    }

    @Test
    void writesAFileAsTheAgentInADirectoryMadeFirstWithTheModeAsked() throws IOException {
        final Path content = Files.writeString(directory.resolve("content"), "marker\n");

        final String failure =
                given(Map.of()).write(TASK, "/home/agent/.config/example/settings", content, "600");

        assertThat(failure).isNull();
        assertThat(written("/home/agent/.config/example/settings"))
                .isEqualTo(new Written("marker\n", "600", "agent"));
    }

    @Test
    void aTaskNamePoreloHasNoRecordOfIsActedOnByNothing() throws IOException {
        final TaskFiles files = given(Map.of("/workspace/notes.md", new Regular("marker\n")));
        final Path content = Files.writeString(directory.resolve("content"), "marker\n");

        assertThatThrownBy(
                        () ->
                                files.read(
                                        UNRECORDED,
                                        "/workspace/notes.md",
                                        10,
                                        directory.resolve("read")))
                .isInstanceOf(ContainerException.class)
                .hasMessageContaining(UNRECORDED);
        assertThatThrownBy(() -> files.write(UNRECORDED, "/workspace/a", content, "644"))
                .isInstanceOf(ContainerException.class);
        assertThatThrownBy(() -> files.copyOut(UNRECORDED, "/workspace", directory.resolve("copy")))
                .isInstanceOf(ContainerException.class);
        assertThat(reached()).isFalse();
    }
}
