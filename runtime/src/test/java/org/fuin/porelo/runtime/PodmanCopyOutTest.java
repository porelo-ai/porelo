package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.fuin.porelo.core.archive.Archive;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.runtime.container.TaskFiles;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests what is taken of an archive that a task sends where podman reaches no file of its running
 * container, over a script in podman's place. The task chooses every byte of it.
 */
class PodmanCopyOutTest {

    private static final String TASK = "porelo-uc-shell";

    private static final String ID = "a1b2c3";

    private static final String SOURCE = "/home/agent/.example/.";

    /** What a program of the task's says, which no message may hold. */
    private static final String SAID = "said-by-the-task";

    @TempDir Path dir;

    /** Where the target and what is made beside it lie. */
    private Path copies;

    private Path target;

    @BeforeEach
    void aTargetThatHoldsSomething() throws IOException {
        copies = Files.createDirectory(dir.resolve("copies"));
        target = Files.createDirectory(copies.resolve("target"));
        Files.writeString(target.resolve("earlier"), "kept");
    }

    /** Podman's place for a gVisor container, whose exec does what the shell text says. */
    private TaskFiles files(final String exec, final LimitFactors limits) throws IOException {
        final Path program = dir.resolve("podman");
        Files.writeString(
                program,
                """
                #!/bin/sh
                if [ "$1" = container ]; then echo '%s'; exit 0; fi
                printf '%%s\\n' "$@" > '%s'
                while [ "$1" != %s ]; do shift; done
                shift
                %s
                """
                        .formatted(GvisorContainer.PROGRAM, dir.resolve("asked"), ID, exec));
        assertThat(program.toFile().setExecutable(true)).isTrue();
        return new Podman(new ProcessCommandRunner(), program.toString())
                .recognizing(Map.of(TASK, ID)::get)
                .limitedBy(limits)
                .files();
    }

    private TaskFiles files(final String exec) throws IOException {
        return files(exec, LimitFactors.DEFAULT);
    }

    /** A task that sends these bytes, whatever is asked of it, and ends with this code. */
    private TaskFiles sending(final byte[] archive, final int code) throws IOException {
        final Path sent = Files.write(dir.resolve("sent"), archive);
        return files("cat '" + sent + "'; echo " + SAID + " >&2; exit " + code);
    }

    /** What lies below the folder of the copies, which a refusal must not change. */
    private List<String> held() throws IOException {
        try (Stream<Path> all = Files.walk(copies)) {
            return all.map(each -> copies.relativize(each).toString()).sorted().toList();
        }
    }

    private static String mode(final Path file) throws IOException {
        return PosixFilePermissions.toString(Files.getPosixFilePermissions(file));
    }

    private static Archive whole() {
        return new Archive().entry('5', "./", "", 0700, new byte[0]);
    }

    static Stream<Arguments> refused() {
        final Archive many = whole();
        for (int i = 0; i < UnpackedCopy.MOST_ENTRIES; i++) {
            many.file("./" + i, "");
        }
        final Archive deep = whole();
        for (int i = 1; i <= UnpackedCopy.MOST_LEVELS + 1; i++) {
            deep.folder("./" + "d/".repeat(i));
        }
        final String most = Long.toString(UnpackedCopy.MOST_BYTES + 1);
        return Stream.of(
                Arguments.of("'..'", whole().file("../marker", "x")),
                Arguments.of("'..'", whole().folder("./d").file("./d/../../marker", "x")),
                Arguments.of("absolute", whole().file("/tmp/marker", "x")),
                // The name that counts is the one of the extension, not the harmless one after it.
                Arguments.of("'..'", whole().extension("path", "../marker").file("./a", "x")),
                Arguments.of(
                        "absolute",
                        whole().entry('L', "long", "", 0, Archive.latin("/tmp/marker\0"))
                                .file("./a", "x")),
                Arguments.of("empty name", whole().folder("./d").file("./d//marker", "x")),
                Arguments.of("a link", whole().entry('2', "./marker", "/etc", 0777, new byte[0])),
                Arguments.of("a link", whole().entry('1', "./marker", "./a", 0644, new byte[0])),
                Arguments.of("a device", whole().entry('3', "./marker", "", 0644, new byte[0])),
                Arguments.of("a pipe", whole().entry('6', "./marker", "", 0644, new byte[0])),
                Arguments.of("a kind", whole().entry('S', "./marker", "", 0644, new byte[0])),
                Arguments.of(
                        "extension",
                        whole().extension("GNU.sparse.major", "1").file("./marker", "x")),
                Arguments.of("twice", whole().file("./marker", "x").file("./marker", "y")),
                Arguments.of("twice", whole().file("./marker", "x").folder("./marker")),
                Arguments.of("no folder", whole().file("./marker", "x").file("./marker/a", "y")),
                Arguments.of("no UTF-8", whole().file("./marker\u00ff", "x")),
                Arguments.of("more than 10000 files", many),
                Arguments.of("deeper than 32", deep),
                Arguments.of(
                        "longer than 1024",
                        whole().extension("path", "./" + "marker/".repeat(200) + "a")
                                .file("./a", "x")),
                Arguments.of(
                        "larger than 16384",
                        whole().extension("comment", "x".repeat(17_000)).file("./marker", "x")),
                Arguments.of(
                        "more than 67108864 bytes",
                        whole().extension("size", most).file("./marker", "x")),
                Arguments.of("something else", new Archive().file("marker", "x")),
                Arguments.of("empty", new Archive()),
                Arguments.of("something follows", whole().raw(new byte[1024]).file("marker", "x")));
    }

    // Harm: a task writes outside the folder of the copy, or fills this machine.
    @ParameterizedTest(name = "{index} {0}")
    @MethodSource
    void refused(final String why, final Archive archive) throws IOException {
        final List<String> before = held();

        assertThatThrownBy(() -> sending(archive.ended(), 0).copyOut(TASK, SOURCE, target))
                .isInstanceOf(CopyRefused.class)
                .hasMessageContaining(why)
                .hasMessageContaining(SOURCE)
                .hasMessageNotContaining("marker")
                .hasNoCause();

        assertThat(held())
                .as("the target is as it was, and nothing lies beside it")
                .isEqualTo(before);
        assertThat(target.resolve("earlier")).hasContent("kept");
    }

    // Harm: a folder the agent alone may read is open to everybody here, or a file runs as its
    // owner.
    @Test
    void aFolderComesOutWithItsNamesContentsAndRightsAlone() throws IOException {
        final Path inside = Files.createDirectories(dir.resolve("box/home/agent/.example"));
        Files.writeString(Files.createDirectory(inside.resolve("keys")).resolve("a b"), "one");
        Files.writeString(inside.resolve("run"), "two");
        Files.setPosixFilePermissions(
                inside.resolve("keys/a b"), PosixFilePermissions.fromString("r--r-----"));
        Files.setPosixFilePermissions(
                inside.resolve("keys"), PosixFilePermissions.fromString("rwxr-x---"));
        Files.setPosixFilePermissions(inside, PosixFilePermissions.fromString("rwx------"));
        Files.setAttribute(inside.resolve("run"), "unix:mode", 0104755);
        final TaskFiles files =
                files(
                        "exec sh -c \"$3\" sh '"
                                + dir
                                + "/box'\"$5\" '"
                                + dir
                                + "/box'\"$6\" \"$7\"");

        files.copyOut(TASK, "/home/agent/.example", copies.resolve("new"));

        final Path copied = copies.resolve("new");
        assertThat(mode(copied)).isEqualTo("rwx------");
        assertThat(mode(copied.resolve("keys"))).isEqualTo("rwxr-x---");
        assertThat(copied.resolve("keys/a b")).hasContent("one");
        assertThat(mode(copied.resolve("keys/a b"))).isEqualTo("r--r-----");
        assertThat(copied.resolve("run")).hasContent("two");
        assertThat((int) Files.getAttribute(copied.resolve("run"), "unix:mode") & 07777)
                .as("the rights alone, without setuid")
                .isEqualTo(0755);
    }

    // Harm: a copy with a secret in it cannot be removed again, or not be read.
    @Test
    void whatComesOutCanBeReadAndRemovedByItsOwnerWhateverItsMode() throws IOException {
        sending(
                        whole().entry('5', "./shut", "", 0, new byte[0])
                                .entry('0', "./shut/file", "", 0, Archive.latin("x"))
                                .ended(),
                        0)
                .copyOut(TASK, SOURCE, target);

        assertThat(mode(target.resolve("shut"))).isEqualTo("rwx------");
        assertThat(mode(target.resolve("shut/file"))).isEqualTo("r--------");
    }

    // Harm: a second look at a sign-in folder loses what the first one brought, or stops at it.
    @Test
    void aSecondCopyGoesIntoWhatIsThere() throws IOException {
        sending(whole().folder("./d").file("./d/a", "1").file("./d/b", "1").ended(), 0)
                .copyOut(TASK, SOURCE, target);
        sending(whole().folder("./d").file("./d/a", "2").ended(), 0).copyOut(TASK, SOURCE, target);

        assertThat(target.resolve("d/a")).hasContent("2");
        assertThat(target.resolve("d/b")).hasContent("1");
        assertThat(target.resolve("earlier")).hasContent("kept");
        assertThat(held())
                .containsExactly(
                        "", "target", "target/d", "target/d/a", "target/d/b", "target/earlier");
    }

    // Harm: through a link below the target a task's file overwrites any file of the person's.
    @Test
    void noLinkBelowTheTargetIsFollowed() throws IOException {
        final Path outside = Files.createDirectory(dir.resolve("outside"));
        final Path file = Files.writeString(outside.resolve("file"), "the person's");
        Files.createSymbolicLink(target.resolve("a"), file);
        sending(whole().file("./a", "the task's").ended(), 0).copyOut(TASK, SOURCE, target);

        assertThat(file).hasContent("the person's");
        assertThat(target.resolve("a")).isRegularFile().hasContent("the task's");
        assertThat(Files.isSymbolicLink(target.resolve("a"))).isFalse();

        Files.createSymbolicLink(target.resolve("d"), outside);
        final List<String> before = held();
        final TaskFiles files =
                sending(whole().file("./b", "x").folder("./d").file("./d/new", "x").ended(), 0);
        assertThatThrownBy(() -> files.copyOut(TASK, SOURCE, target))
                .isInstanceOf(ContainerException.class);
        assertThat(outside.resolve("new")).doesNotExist();
        assertThat(held()).as("nothing of the copy is in place").isEqualTo(before);
    }

    // Harm: the sign-in goes on for ever as if its credential were only not there yet.
    @Test
    void anImageWithoutTarIsNamedAsWhatIsMissing() throws IOException {
        final TaskFiles files =
                files("PATH='" + dir + "/none'; export PATH; exec /bin/sh -c \"$3\" sh / / ''");

        assertThatThrownBy(() -> files.copyOut(TASK, SOURCE, target))
                .isInstanceOf(CopyRefused.class)
                .hasMessageContaining("holds no tar")
                .hasMessageContaining(SOURCE);
    }

    // Harm: half a folder is taken for the whole, what the task wrote, a credential among it,
    // stands in a message, or a file that is only not there yet ends the look for it.
    @Test
    void aProgramThatFailsPutsNothingInPlaceAndMayBeAskedAgain() throws IOException {
        final List<String> before = held();
        final byte[] archive = whole().file("./token", SAID).ended();
        for (final byte[] sent : List.of(archive, new byte[0], new byte[700])) {
            final Throwable thrown =
                    catchThrowable(() -> sending(sent, 1).copyOut(TASK, SOURCE, target));

            assertThat(thrown)
                    .isInstanceOf(ContainerException.class)
                    .isNotInstanceOf(CopyRefused.class)
                    .hasMessageContaining("exit code 1")
                    .hasMessageNotContaining(SAID)
                    .hasNoCause();
            assertThat(held()).isEqualTo(before);
        }
    }

    // Harm: an archive cut short is taken for the whole folder.
    @Test
    void anArchiveThatEndsEarlyIsRefusedThoughTheProgramEndedWell() throws IOException {
        final byte[] cut = whole().file("./token", "x").open();

        assertThatThrownBy(() -> sending(cut, 0).copyOut(TASK, SOURCE, target))
                .isInstanceOf(CopyRefused.class)
                .hasMessageContaining("ends early");
    }

    // Harm: a task that sends nothing, or keeps its program running, holds the sign-in for ever.
    @ParameterizedTest
    @ValueSource(strings = {"exec sleep 60", "cat SENT; exec sleep 60 >/dev/null"})
    void aCopyThatDoesNotEndIsGivenUpAtOneLimit(final String program) throws IOException {
        final Path sent = Files.write(dir.resolve("sent"), whole().file("./a", "x").ended());
        final TaskFiles files =
                files(program.replace("SENT", sent.toString()), LimitFactors.parse("machines=0.1"));
        final List<String> before = held();
        final long begun = System.nanoTime();

        assertThatThrownBy(() -> files.copyOut(TASK, SOURCE, target))
                .isInstanceOf(ContainerException.class)
                .isNotInstanceOf(CopyRefused.class)
                .hasMessageContaining("within 6 seconds");
        assertThat(Duration.ofNanos(System.nanoTime() - begun)).isLessThan(Duration.ofSeconds(30));
        assertThat(held()).isEqualTo(before);
    }

    // Harm: root in the task runs a program of the agent's, found by the task's own path.
    @Test
    void rootReadsWithProgramsOfRootsFoldersAlone() throws IOException {
        sending(whole().ended(), 0).copyOutAsRoot(TASK, "/etc/example/.", target);

        assertThat(Files.readAllLines(dir.resolve("asked")))
                .startsWith("exec", "--user", "root")
                .containsSubsequence(
                        ID,
                        "/usr/bin/env",
                        "-i",
                        "PATH=/usr/sbin:/usr/bin:/sbin:/bin",
                        "/bin/sh",
                        "-c",
                        "/etc/example/.");

        sending(whole().ended(), 0).copyOut(TASK, SOURCE, target);

        assertThat(Files.readAllLines(dir.resolve("asked")))
                .startsWith("exec", "--user", "agent", ID, "sh", "-c");
    }
}
