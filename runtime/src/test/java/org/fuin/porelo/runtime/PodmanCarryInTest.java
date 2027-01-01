package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.runtime.container.TaskFiles;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests the steps of root's that put files into a container without mounts: the real scripts run
 * here over a folder that stands for the container's files, started by a script in podman's place.
 */
class PodmanCarryInTest {

    private static final String TASK = "porelo-uc-shell";

    private static final String ID = "a1b2c3";

    private static final Duration LONG = Duration.ofSeconds(60);

    @TempDir Path dir;

    /** Stands for the container's {@code /}. */
    private Path box;

    private Path source;

    @BeforeEach
    void aContainerWithAnEmptyWorkspace() throws IOException {
        box = Files.createDirectory(dir.resolve("box"));
        Files.createDirectory(box.resolve("workspace"));
        Files.createDirectory(box.resolve("run"));
        source = Files.createDirectory(dir.resolve("source"));
    }

    private TaskFiles files(final String path) throws IOException {
        final Path program = dir.resolve("podman");
        Files.writeString(
                program,
                """
                #!/bin/sh
                if [ "$1" = container ]; then echo crun; exit 0; fi
                printf '%%s\\n' "$@" > '%s'
                while [ "$1" != %s ]; do shift; done
                script=$(printf '%%s\\n' "$7" | sed "s|^r=\\$|r='%s'|")
                exec /usr/bin/env -i %s /bin/sh -c "$script" sh "$9" "${10}"
                """
                        .formatted(dir.resolve("asked"), ID, box, path));
        assertThat(program.toFile().setExecutable(true)).isTrue();
        return new Podman(new ProcessCommandRunner(), program.toString())
                .recognizing(Map.of(TASK, ID)::get)
                .files();
    }

    private TaskFiles files() throws IOException {
        return files("PATH=/usr/sbin:/usr/bin:/sbin:/bin");
    }

    private static String mode(final Path file) throws IOException {
        return PosixFilePermissions.toString(
                Files.getPosixFilePermissions(file, LinkOption.NOFOLLOW_LINKS));
    }

    private List<String> held() throws IOException {
        try (Stream<Path> all = Files.walk(box)) {
            return all.map(each -> box.relativize(each).toString()).sorted().toList();
        }
    }

    // Harm: the agent cannot read a file that only this account can, or finds another one.
    @Test
    void aFolderArrivesWholeAndReadableForAnotherUser() throws IOException {
        final String deep = "d".repeat(120);
        Files.createDirectories(source.resolve("one/" + deep));
        Files.writeString(source.resolve("one/" + deep + "/a b"), "deep");
        Files.writeString(source.resolve("one/Grüße"), "x".repeat(100_000));
        Files.writeString(source.resolve("one/run"), "program");
        Files.createSymbolicLink(source.resolve("one/link"), Path.of("../one/run"));
        Files.createSymbolicLink(source.resolve("one/away"), Path.of("/etc/hostname"));
        Files.setPosixFilePermissions(
                source.resolve("one/run"), PosixFilePermissions.fromString("rwx------"));
        Files.setPosixFilePermissions(
                source.resolve("one/Grüße"), PosixFilePermissions.fromString("rw-------"));
        Files.setPosixFilePermissions(source, PosixFilePermissions.fromString("rwx------"));
        Files.setPosixFilePermissions(box, PosixFilePermissions.fromString("r-xr-xr-x"));

        try {
            files().carryIn(TASK, source, "/workspace", false, LONG);
            assertThat(mode(box)).as("the container's own root, as it was").isEqualTo("r-xr-xr-x");
        } finally {
            Files.setPosixFilePermissions(box, PosixFilePermissions.fromString("rwxr-xr-x"));
        }

        final Path there = box.resolve("workspace/one");
        assertThat(there.resolve(deep + "/a b")).hasContent("deep");
        assertThat(there.resolve("Grüße")).hasContent("x".repeat(100_000));
        assertThat(mode(there.resolve("Grüße"))).isEqualTo("rw-r--r--");
        assertThat(mode(there.resolve("run"))).isEqualTo("rwxr-xr-x");
        assertThat(mode(there)).isEqualTo("rwxr-xr-x");
        assertThat(mode(box.resolve("workspace"))).isEqualTo("rwxr-xr-x");
        assertThat(Files.readSymbolicLink(there.resolve("link"))).isEqualTo(Path.of("../one/run"));
        assertThat(Files.readSymbolicLink(there.resolve("away")))
                .isEqualTo(Path.of("/etc/hostname"));
        assertThat(held()).as("nothing is left beside it").noneMatch(e -> e.contains(".carried"));
    }

    // Harm: root starts the agent's own tar, or reads what the task put into its environment.
    @Test
    void theStepRunsAsRootWithAPathOfRootsFoldersAlone() throws IOException {
        files().carryIn(TASK, source, "/run/porelo/given", false, LONG);

        assertThat(Files.readAllLines(dir.resolve("asked")))
                .startsWith("exec", "--user", "root", "--interactive", ID)
                .containsSequence(
                        ID,
                        "/usr/bin/env",
                        "-i",
                        "PATH=/usr/sbin:/usr/bin:/sbin:/bin",
                        "/bin/sh",
                        "-c");
    }

    // Harm: a file removed on this machine, or one of an earlier start, is still read.
    @Test
    void aResumeReplacesAllOfIt() throws IOException {
        Files.writeString(source.resolve("old"), "1");
        files().carryIn(TASK, source, "/workspace", false, LONG);
        Files.delete(source.resolve("old"));
        Files.writeString(source.resolve("new"), "2");

        files().carryIn(TASK, source, "/workspace", true, LONG);

        assertThat(held()).containsExactly("", "run", "workspace", "workspace/new");
    }

    // Harm: what an image holds in its workspace is thrown away without a word.
    @Test
    void filesOfTheImagesOwnAreRefusedAndStay() throws IOException {
        Files.writeString(box.resolve("workspace/image"), "its own");

        assertThatThrownBy(() -> files().carryIn(TASK, source, "/workspace", false, LONG))
                .isInstanceOf(ContainerException.class)
                .hasMessageContaining("the image holds files of its own");

        assertThat(held()).containsExactly("", "run", "workspace", "workspace/image");
    }

    @Test
    void anImageWithoutTarIsNamed() throws IOException {
        final TaskFiles files = files("PATH=" + dir.resolve("none"));

        assertThatThrownBy(() -> files.carryIn(TASK, source, "/workspace", false, LONG))
                .isInstanceOf(ContainerException.class)
                .hasMessageContaining("holds no tar");
    }

    // Harm: a folder above leads where the agent can write, and it puts its own file in place.
    @Test
    void aLinkAboveTheTargetIsRefused() throws IOException {
        final Path elsewhere = Files.createDirectory(box.resolve("elsewhere"));
        Files.createSymbolicLink(box.resolve("run/porelo"), elsewhere);

        assertThatThrownBy(() -> files().carryIn(TASK, source, "/run/porelo/given", false, LONG))
                .isInstanceOf(ContainerException.class)
                .hasMessageContaining("not a folder of the container's root");

        assertThat(elsewhere).isEmptyDirectory();
    }

    // Harm: a half copy passes for the whole one.
    @Test
    void whatCannotBeReadHereIsSaidAndNothingIsPutInPlace() throws IOException {
        new ProcessCommandRunner()
                .runOrFail(
                        org.fuin.porelo.core.process.Command.of(
                                List.of("mkfifo", source.resolve("pipe").toString())));

        assertThatThrownBy(() -> files().carryIn(TASK, source, "/run/porelo/given", false, LONG))
                .isInstanceOf(ContainerException.class)
                .hasMessageContaining("device, a pipe or a socket");
    }

    // Harm: a tar that stands still holds the start for good.
    @Test
    void aStepThatOutlastsItsLimitIsGivenUp() throws IOException {
        final Path program = dir.resolve("podman");
        files();
        Files.writeString(
                program,
                "#!/bin/sh\nif [ \"$1\" = container ]; then echo crun; exit 0; fi\nexec sleep 30\n");
        final TaskFiles files =
                new Podman(new ProcessCommandRunner(), program.toString())
                        .recognizing(Map.of(TASK, ID)::get)
                        .files();

        assertThatThrownBy(
                        () ->
                                files.carryIn(
                                        TASK, source, "/workspace", false, Duration.ofMillis(300)))
                .isInstanceOf(ContainerException.class)
                .hasMessageContaining("longer than");
    }

    // Harm: the agent cannot write its result, or a resume throws one away.
    @Test
    void theFolderOfTheResultIsWritableForTheAgentAndKeepsWhatIsInIt() throws IOException {
        files().openFolder(TASK, "/run/porelo/result", LONG);
        assertThat(mode(box.resolve("run/porelo/result"))).isEqualTo("rwxrwxrwx");
        assertThat(mode(box.resolve("run/porelo"))).isEqualTo("rwxr-xr-x");
        Files.writeString(box.resolve("run/porelo/result/answer"), "kept");

        files().openFolder(TASK, "/run/porelo/result", LONG);

        assertThat(box.resolve("run/porelo/result/answer")).hasContent("kept");
    }
}
