package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.runtime.container.TaskFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests what {@link PodmanFiles} asks podman for when a file is taken out of a task or its files
 * are looked at from this machine, over a script in podman's place that writes down its arguments.
 */
class PodmanArchiveTest {

    private static final String TASK = "porelo-uc-shell";

    private static final String ID = "a1b2c3";

    private static final Duration LONG = Duration.ofSeconds(30);

    @TempDir Path dir;

    /** Podman's place, where one word of the arguments chooses what is done. */
    private TaskFiles podman(final String cases) throws IOException {
        final Path program = dir.resolve("podman");
        Files.writeString(
                program,
                """
                #!/bin/sh
                for each in "$@"; do printf '%%s\\n' "$each"; done >> '%s'
                printf -- '--\\n' >> '%s'
                case " $* " in
                %s
                esac
                exit 0
                """
                        .formatted(dir.resolve("asked"), dir.resolve("asked"), cases));
        assertThat(program.toFile().setExecutable(true)).isTrue();
        return new Podman(new ProcessCommandRunner(), program.toString())
                .recognizing(Map.of(TASK, ID)::get)
                .files();
    }

    /** What podman was asked, one line per call. */
    private List<String> asked() throws IOException {
        final List<String> calls = new ArrayList<>();
        for (final String call : Files.readString(dir.resolve("asked")).split("--\n")) {
            calls.add(call.strip().replace('\n', ' '));
        }
        return calls;
    }

    // Harm: podman reads the path as a pattern, and another file than the one asked for comes out.
    @Test
    void aPathIsAskedForAsItselfAndNotAsAPattern() throws IOException {
        final String read =
                podman("*' cp '*) printf marker;;")
                        .archive(
                                TASK,
                                "/workspace/a [id]*?\\.ts",
                                LONG,
                                in -> new String(in.readAllBytes(), StandardCharsets.UTF_8));

        assertThat(read).isEqualTo("marker");
        assertThat(asked())
                .as("the recorded container, never one that took its name")
                .last()
                .asString()
                .as("podman finds a '*' by '?' alone, and every other one by its own")
                .endsWith("cp " + ID + ":/workspace/a \\[id]?\\?\\\\.ts -");
    }

    // Harm: a '*' in a folder's name leads into another folder, whose file comes out as the one
    // asked for; the archive names the file alone.
    @Test
    void aPathThroughAFolderWithAStarInItsNameIsRefusedAndPodmanIsNotAsked() throws IOException {
        final TaskFiles files = podman("*' cp '*) printf marker;;");

        assertThatThrownBy(
                        () -> files.archive(TASK, "/workspace/a*/x", LONG, in -> in.readAllBytes()))
                .isInstanceOf(ContainerException.class)
                .hasMessageContaining("'*'")
                .hasMessageContaining("folder");
        assertThat(dir.resolve("asked")).doesNotExist();
    }

    // Harm: a copy podman broke off is taken for the whole file.
    @Test
    void anArchivePodmanCallsBrokenIsNoAnswer() throws IOException {
        final TaskFiles files =
                podman("*' cp '*) printf marker; echo 'the file changed' >&2; exit 125;;");

        assertThatThrownBy(() -> files.archive(TASK, "/x", LONG, in -> in.readAllBytes()))
                .isInstanceOfSatisfying(
                        CommandException.class,
                        ex -> assertThat(ex.standardError()).contains("the file changed"));
    }

    // Harm: a podman that never ends holds the daemon's call for ever.
    @Test
    void anArchiveThatDoesNotComeEndsAtItsLimit() throws IOException {
        final TaskFiles files = podman("*' cp '*) exec sleep 60;;");
        final long begun = System.nanoTime();

        assertThatThrownBy(() -> files.archive(TASK, "/x", Duration.ofSeconds(1), in -> in.read()))
                .isInstanceOf(CommandException.class);
        assertThat(Duration.ofNanos(System.nanoTime() - begun)).isLessThan(LONG);
    }

    // Harm: a person sees what lies below a volume and takes it for what the task has there.
    @Test
    void everyPlaceSomethingIsMountedAtIsNamed() throws IOException {
        final TaskFiles files =
                podman("*' inspect '*) printf '\"/porelo/exchange\"\\n\"/a\\\\nb\"\\n';;");

        assertThat(files.view(TASK).id()).isEqualTo(ID);
        assertThat(files.view(TASK).covered())
                .contains("/porelo/exchange", "/a\nb", "/proc", "/etc/resolv.conf");
    }

    // Harm: the container's files stay mounted after a look that failed.
    @Test
    void theFilesAreLetGoAfterALookThatFailed() throws IOException {
        final TaskFiles files = podman("*' mount '*) echo /some/root;;");

        assertThatThrownBy(
                        () ->
                                files.mounted(
                                        ID,
                                        root -> {
                                            assertThat(root).isEqualTo(Path.of("/some/root"));
                                            throw new IOException("marker");
                                        },
                                        left -> {}))
                .isInstanceOf(IOException.class)
                .hasMessage("marker");
        assertThat(asked()).last().asString().endsWith("unmount " + ID);
    }

    // Harm: files that stayed mounted are never told.
    @Test
    void filesThatCannotBeLetGoAreTold() throws IOException {
        final List<String> told = new ArrayList<>();

        podman("*' mount '*) echo /some/root;; *' unmount '*) echo busy >&2; exit 1;;")
                .mounted(ID, root -> "", told::add);

        assertThat(told).containsExactly("busy");
    }
}
