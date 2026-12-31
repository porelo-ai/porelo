package org.fuin.porelo.core.hardening;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link RootedFiles}.
 *
 * <p>The harm guarded: a link an agent placed in its container is followed on this machine, and a
 * file or folder of the person's is shown as the task's.
 */
@EnabledOnOs(OS.LINUX)
class RootedFilesTest {

    @TempDir Path dir;

    private Path root;

    @BeforeEach
    void aTreeBesideAFileOfThePerson() throws IOException {
        root = Files.createDirectories(dir.resolve("root"));
        Files.createDirectories(root.resolve("work/inner"));
        Files.writeString(root.resolve("work/report.txt"), "marker");
        Files.createDirectories(dir.resolve("person"));
        Files.writeString(dir.resolve("person/letter"), "the person's own words");
    }

    private RootedFiles.Place found(final String path) throws IOException {
        try (RootedFiles files = RootedFiles.in(root)) {
            return files.find(path, each -> false);
        }
    }

    @Test
    void anAbsoluteLinkIsFollowedFromTheRootOfTheTree() throws IOException {
        Files.createSymbolicLink(root.resolve("work/link"), Path.of("/work/report.txt"));
        Files.createSymbolicLink(root.resolve("work/out"), dir.resolve("person/letter"));

        assertThat(found("/work/link"))
                .isEqualTo(new RootedFiles.Place("/work/report.txt", RootedFiles.Kind.FILE, 6));
        assertThatThrownBy(() -> found("/work/out"))
                .as("the person's file by its path of this machine")
                .isInstanceOf(RootedFiles.NotThere.class);
    }

    @Test
    void aLinkUpwardsEndsAtTheRootOfTheTree() throws IOException {
        Files.createSymbolicLink(
                root.resolve("work/up"), Path.of("../../../../../../../../../../.."));
        Files.createSymbolicLink(root.resolve("work/person"), Path.of("../../person/letter"));

        assertThat(found("/work/up"))
                .isEqualTo(new RootedFiles.Place("/", RootedFiles.Kind.FOLDER, 0));
        assertThatThrownBy(() -> found("/work/person")).isInstanceOf(RootedFiles.NotThere.class);
        assertThatThrownBy(() -> found("/../person/letter"))
                .isInstanceOf(RootedFiles.NotThere.class);
    }

    @Test
    void aLinkInTheMiddleOfAPathStaysInTheTreeToo() throws IOException {
        Files.createSymbolicLink(root.resolve("work/away"), dir.resolve("person"));
        Files.createSymbolicLink(root.resolve("near"), Path.of("work"));

        assertThatThrownBy(() -> found("/work/away/letter"))
                .isInstanceOf(RootedFiles.NotThere.class);
        assertThat(found("/near/inner/../report.txt").path()).isEqualTo("/work/report.txt");
    }

    @Test
    void theLookItselfNeverFollowsALinkThatCameMeanwhile() throws IOException {
        // As when the agent puts a link where a folder was found a moment before.
        Files.createSymbolicLink(root.resolve("work/away"), dir.resolve("person"));

        try (RootedFiles files = RootedFiles.in(root)) {
            assertThatThrownBy(() -> files.names("/work/away", name -> {}))
                    .isInstanceOf(RootedFiles.NotThere.class);
            assertThatThrownBy(() -> files.link("/work/away/letter"))
                    .isInstanceOf(RootedFiles.NotThere.class);
            assertThat(files.link("/work/away")).isTrue();
        }
    }

    @Test
    void linksInARingEnd() throws IOException {
        Files.createSymbolicLink(root.resolve("a"), Path.of("b"));
        Files.createSymbolicLink(root.resolve("b"), Path.of("a"));

        assertThatThrownBy(() -> found("/a")).isInstanceOf(RootedFiles.NotThere.class);
    }

    @Test
    @Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aPipeIsToldWithoutWaitingForItsWriter() throws Exception {
        final Process made =
                new ProcessBuilder("mkfifo", root.resolve("work/pipe").toString()).start();
        assertThat(made.waitFor(10, TimeUnit.SECONDS)).isTrue();
        assertThat(made.exitValue()).as("mkfifo").isZero();

        assertThat(found("/work/pipe").kind()).isEqualTo(RootedFiles.Kind.OTHER);
    }

    @Test
    void nothingBelowAClosedPlaceIsLookedAt() throws IOException {
        Files.createSymbolicLink(root.resolve("around"), Path.of("work/inner/../report.txt"));
        Files.createSymbolicLink(root.resolve("into"), Path.of("/work/report.txt"));

        try (RootedFiles files = RootedFiles.in(root)) {
            assertThat(files.find("/work", "/work"::equals).path()).isEqualTo("/work");
            assertThatThrownBy(() -> files.find("/work/report.txt", "/work"::equals))
                    .isInstanceOf(RootedFiles.NoAccess.class);
            assertThatThrownBy(() -> files.find("/into", "/work"::equals))
                    .isInstanceOf(RootedFiles.NoAccess.class);
        }
    }

    @Test
    void everyNameIsReadByItsBytes() throws IOException {
        final List<String> made = new ArrayList<>(List.of("inner", "report.txt"));
        Files.createFile(root.resolve("work/a\nb"));
        made.add("a\nb");
        Files.createFile(root.resolve("work/.hidden"));
        made.add(".hidden");
        for (int n = 0; n < 3000; n++) {
            // More than one answer of the kernel holds.
            final String name = "a file with a longer name " + n;
            Files.createFile(root.resolve("work").resolve(name));
            made.add(name);
        }

        final List<String> read = new ArrayList<>();
        try (RootedFiles files = RootedFiles.in(root)) {
            files.names(
                    "/work",
                    name ->
                            read.add(
                                    new String(
                                            name.getBytes(StandardCharsets.ISO_8859_1),
                                            StandardCharsets.UTF_8)));
        }

        assertThat(read).containsExactlyInAnyOrderElementsOf(made);
    }

    @Test
    void aMountedFolderIsPartOfTheTreeAndLeadsNowhereElse() throws IOException {
        final Path shared = Files.createDirectories(dir.resolve("shared/inner")).getParent();
        Files.writeString(shared.resolve("inner/note"), "shared");
        Files.createSymbolicLink(shared.resolve("into-the-tree"), Path.of("/work/report.txt"));
        Files.createSymbolicLink(shared.resolve("up"), Path.of("../report.txt"));
        Files.createSymbolicLink(shared.resolve("out"), Path.of("../person/letter"));
        Files.createSymbolicLink(shared.resolve("whole"), dir.resolve("person/letter"));
        Files.createSymbolicLink(root.resolve("work/there"), Path.of("exchange/inner/note"));
        Files.createDirectories(root.resolve("work/exchange"));

        try (RootedFiles files = RootedFiles.in(root)) {
            files.mount("/work/exchange", shared, ClosedDirectories.Identity.of(shared));

            assertThat(files.find("/work/there", each -> false))
                    .isEqualTo(
                            new RootedFiles.Place(
                                    "/work/exchange/inner/note", RootedFiles.Kind.FILE, 6));
            assertThat(files.find("/work/exchange/into-the-tree", each -> false).path())
                    .isEqualTo("/work/report.txt");
            assertThat(files.find("/work/exchange/up", each -> false).path())
                    .isEqualTo("/work/report.txt");
            for (final String out : java.util.List.of("out", "whole")) {
                assertThatThrownBy(() -> files.find("/work/exchange/" + out, each -> false))
                        .as(out)
                        .isInstanceOf(RootedFiles.NotThere.class);
            }
            final java.util.List<String> names = new java.util.ArrayList<>();
            files.names("/work/exchange", names::add);
            assertThat(names)
                    .containsExactlyInAnyOrder("inner", "into-the-tree", "up", "out", "whole");
        }
    }

    @Test
    void anotherFolderThanTheOneMeantIsNotMounted() throws IOException {
        final Path shared = Files.createDirectories(dir.resolve("shared"));
        final ClosedDirectories.Identity meant = ClosedDirectories.Identity.of(shared);
        final Path person = dir.resolve("person");
        final Path link = Files.createSymbolicLink(dir.resolve("link"), shared);

        try (RootedFiles files = RootedFiles.in(root)) {
            assertThatThrownBy(() -> files.mount("/work", person, meant))
                    .isInstanceOf(RootedFiles.NotThere.class);
            assertThatThrownBy(() -> files.mount("/work", link, meant))
                    .isInstanceOf(RootedFiles.NotThere.class);
            assertThat(files.find("/work/report.txt", each -> false).bytes()).isEqualTo(6);
        }
    }
}
