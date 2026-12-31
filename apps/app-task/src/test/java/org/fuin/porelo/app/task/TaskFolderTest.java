package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.taskstate.HostDirectories;
import org.fuin.porelo.contracts.daemon.taskfiles.FolderReason;
import org.fuin.porelo.contracts.daemon.taskfiles.TaskFileEntry;
import org.fuin.porelo.core.hardening.ClosedDirectories;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link TaskFolder} and the helper that answers with it.
 *
 * <p>The harm guarded: a listing of a task shows files of the person's machine, or something the
 * task does not have there; or leaves files out without saying so.
 */
@EnabledOnOs(OS.LINUX)
class TaskFolderTest {

    @TempDir Path dir;

    private Path root;

    @BeforeEach
    void aRoot() throws IOException {
        root = Files.createDirectories(dir.resolve("root"));
        Files.createDirectories(root.resolve("work"));
    }

    private static TaskFolder.Question question(
            final String path,
            final boolean hidden,
            final @Nullable String after,
            final String... covered) {
        return new TaskFolder.Question(
                "id", path, hidden, after, List.of(covered), null, Duration.ofMinutes(1));
    }

    private TaskFolder.Answer listed(final String path, final String... covered)
            throws IOException {
        return TaskFolder.list(question(path, false, null, covered), root);
    }

    private static TaskFileEntry entry(final TaskFolder.Answer answer, final String name) {
        return answer.entries().stream()
                .filter(each -> each.name().equals(name))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void whatIsThereIsToldInTheOrderOfTheNames() throws IOException {
        Files.writeString(root.resolve("work/b.txt"), "marker");
        Files.createDirectories(root.resolve("work/A"));
        Files.createSymbolicLink(root.resolve("work/c"), Path.of("b.txt"));
        Files.createSymbolicLink(root.resolve("work/d"), Path.of("nowhere"));
        Files.createFile(root.resolve("work/.hidden"));

        final TaskFolder.Answer answer = listed("/work");

        assertThat(answer.entries())
                .containsExactly(
                        TaskFileEntry.builder()
                                .name("A")
                                .path("/work/A")
                                .folder(true)
                                .link(false)
                                .readable(true)
                                .build(),
                        TaskFileEntry.builder()
                                .name("b.txt")
                                .path("/work/b.txt")
                                .folder(false)
                                .link(false)
                                .readable(true)
                                .bytes(6L)
                                .build(),
                        TaskFileEntry.builder()
                                .name("c")
                                .path("/work/c")
                                .folder(false)
                                .link(true)
                                .readable(true)
                                .bytes(6L)
                                .build(),
                        TaskFileEntry.builder()
                                .name("d")
                                .path("/work/d")
                                .folder(false)
                                .link(true)
                                .readable(false)
                                .build());
        assertThat(answer.after()).isNull();
        assertThat(TaskFolder.list(question("/work", true, null), root).entries())
                .extracting(TaskFileEntry::name)
                .contains(".hidden");
    }

    @Test
    void aLinkToAFolderOfThePersonShowsNeitherItsKindNorItsContent() throws IOException {
        Files.createDirectories(dir.resolve("person"));
        Files.writeString(dir.resolve("person/letter"), "the person's own words");
        Files.createSymbolicLink(root.resolve("work/away"), dir.resolve("person"));
        Files.createSymbolicLink(root.resolve("work/letter"), dir.resolve("person/letter"));

        final TaskFolder.Answer answer = listed("/work");

        for (final String name : List.of("away", "letter")) {
            assertThat(entry(answer, name).folder()).as(name).isFalse();
            assertThat(entry(answer, name).readable()).as(name).isFalse();
            assertThat(entry(answer, name).bytes()).as(name).isNull();
        }
        assertThat(listed("/work/away").refused()).isEqualTo(FolderReason.NOT_THERE);
    }

    @Test
    void whatLiesBelowAMountIsNeverShownAsTheTasks() throws IOException {
        Files.createDirectories(root.resolve("mnt/data"));
        Files.writeString(root.resolve("mnt/data/below"), "marker");
        Files.createSymbolicLink(root.resolve("work/data"), Path.of("/mnt/data"));

        assertThat(listed("/mnt/data", "/mnt/data").refused()).isEqualTo(FolderReason.NO_ACCESS);
        assertThat(listed("/work/data", "/mnt/data").refused()).isEqualTo(FolderReason.NO_ACCESS);
        assertThat(entry(listed("/mnt", "/mnt/data"), "data").readable()).isFalse();
        assertThat(entry(listed("/work", "/mnt/data"), "data").readable()).isFalse();
    }

    @Test
    void whatIsNoFolderIsRefusedByItsReason() throws IOException {
        Files.createFile(root.resolve("work/file"));

        assertThat(listed("/work/file").refused()).isEqualTo(FolderReason.NO_FOLDER);
        assertThat(listed("/nowhere").refused()).isEqualTo(FolderReason.NOT_THERE);
    }

    @Test
    void aNameThatWouldMoveATerminalIsShownReplacedAndCannotBeAskedFor() throws IOException {
        Files.createFile(root.resolve("work/a\u001b[2Jb"));

        final TaskFileEntry entry = listed("/work").entries().getFirst();

        assertThat(entry.name()).isEqualTo("a\uFFFD[2Jb");
        assertThat(entry.path()).isNull();
        assertThat(entry.readable()).isFalse();
    }

    @Test
    void pagesLeaveNothingOutAndRepeatNothingThoughFilesComeAndGo() throws IOException {
        final List<String> made = new ArrayList<>();
        for (int n = 0; n < TaskFolder.PAGE + 500; n++) {
            made.add(String.format("f%05d", n));
            Files.createFile(root.resolve("work").resolve(made.getLast()));
        }

        final TaskFolder.Answer first = listed("/work");
        assertThat(first.entries()).hasSize(TaskFolder.PAGE);
        // Between the pages the agent takes some of the first page away.
        for (int n = 0; n < 100; n++) {
            Files.delete(root.resolve("work").resolve(made.get(n)));
        }
        final TaskFolder.Answer second =
                TaskFolder.list(question("/work", false, first.after()), root);

        final List<String> seen = new ArrayList<>();
        first.entries().forEach(each -> seen.add(each.name()));
        second.entries().forEach(each -> seen.add(each.name()));
        assertThat(seen).containsExactlyElementsOf(made);
        assertThat(second.after()).isNull();
    }

    @Test
    void aPageOfLongNamesEndsBeforeItIsTooLargeForAnAnswer() throws IOException {
        // Each byte is replaced by a character of three, in the name, which makes a page large.
        final String deep = "d".repeat(250);
        Path folder = root.resolve("work");
        String path = "/work";
        for (int n = 0; n < 12; n++) {
            folder = folder.resolve(deep);
            path += "/" + deep;
        }
        Files.createDirectories(folder);
        for (int n = 0; n < TaskFolder.PAGE; n++) {
            Files.createFile(folder.resolve("n".repeat(240) + n));
        }

        final TaskFolder.Answer answer = listed(path);

        assertThat(answer.json().getBytes(StandardCharsets.UTF_8).length)
                .isLessThan(4 * 1024 * 1024);
        assertThat(answer.entries()).isNotEmpty();
        assertThat(answer.after()).as("it says that more follow").isNotNull();
    }

    @Test
    void theHelperAnswersWhatItWasAskedAndSaysWhatItCannot() throws IOException {
        Files.writeString(root.resolve("work/\u00e4.txt"), "marker");
        final RecordingRuntime runtime = new RecordingRuntime();
        runtime.state().roots.put("id", root);
        final StringWriter said = new StringWriter();
        final ByteArrayOutputStream out = new ByteArrayOutputStream();

        final int ended =
                TaskReadFolderCommand.answer(
                        new ByteArrayInputStream(
                                question("/work", false, null)
                                        .json()
                                        .getBytes(StandardCharsets.UTF_8)),
                        out,
                        new PrintWriter(said),
                        runtime.files());

        assertThat(ended).as(said.toString()).isZero();
        assertThat(TaskFolder.Answer.read(out.toString(StandardCharsets.UTF_8)).entries())
                .extracting(TaskFileEntry::path)
                .containsExactly("/work/\u00e4.txt");

        assertThat(
                        TaskReadFolderCommand.answer(
                                new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)),
                                out,
                                new PrintWriter(said),
                                runtime.files()))
                .isEqualTo(1);
        assertThat(said.toString()).contains("cannot be read");
    }

    /** Asks as the daemon does, through the text that goes to the helper. */
    private TaskFolder.Answer exchanged(
            final Path directory, final ClosedDirectories.Identity identity) throws IOException {
        final TaskFolder.Question question =
                new TaskFolder.Question(
                        "id",
                        HostDirectories.MOUNT,
                        false,
                        null,
                        List.of("/porelo/files", HostDirectories.MOUNT),
                        new HostDirectories.Standing(directory, identity),
                        Duration.ofMinutes(1));
        return TaskFolder.list(TaskFolder.Question.read(question.json()), root);
    }

    @Test
    void whatThePersonHadMountedIsListedAndNothingBesideIt() throws IOException {
        Files.createDirectories(root.resolve("porelo/exchange"));
        final Path shared = Files.createDirectories(dir.resolve("shared"));
        Files.writeString(shared.resolve("note"), "shared");
        Files.writeString(dir.resolve("letter"), "the person's own words");
        Files.createSymbolicLink(shared.resolve("out"), Path.of("../letter"));

        final TaskFolder.Answer answer = exchanged(shared, ClosedDirectories.Identity.of(shared));

        assertThat(answer.refused()).isNull();
        assertThat(entry(answer, "note").readable()).isTrue();
        assertThat(entry(answer, "note").bytes()).isEqualTo(6);
        assertThat(entry(answer, "out").readable()).isFalse();
    }

    @Test
    void anotherDirectoryAtItsPathIsNotListed() throws IOException {
        Files.createDirectories(root.resolve("porelo/exchange"));
        final Path shared = Files.createDirectories(dir.resolve("shared"));
        final Path other = Files.createDirectories(dir.resolve("other"));
        Files.writeString(other.resolve("letter"), "the person's own words");

        assertThat(exchanged(other, ClosedDirectories.Identity.of(shared)).refused())
                .isEqualTo("NO_ACCESS");
    }
}
