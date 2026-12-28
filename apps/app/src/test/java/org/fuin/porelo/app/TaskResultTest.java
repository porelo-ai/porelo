package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.app.taskstate.TaskResult;
import org.fuin.porelo.core.config.XdgPaths;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The one file a task hands back: taken from its box at its end, bounded, never through a link, and
 * kept on the host for its reader until the next start of the name.
 */
class TaskResultTest {
    private static final String TASK = "porelo-uc-work";
    private static final String ID = "c0ffee".repeat(10) + "abcd";
    private static final String NAME = "idea.json";
    private final StoppingCommandRunner runner = new StoppingCommandRunner();
    @TempDir Path dir;

    private PoreloContext context() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), args -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                .withEnforcement(org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of)
                .recognizingTasks();
    }

    /** A stand-in task, stopped or running, started with {@link #NAME} to hand back. */
    private TaskResult task(final PoreloContext context, final boolean running) throws IOException {
        return task(context, running ? "Up 4 minutes" : "Exited (0) 1 minute ago");
    }

    /** A stand-in task in the runtime's own words for its state, started with {@link #NAME}. */
    private TaskResult task(final PoreloContext context, final String status) throws IOException {
        TaskIdentityFixture.record(context.paths(), TASK, "uc", "work", ID);
        listedAs(status);
        runner.answering("{{.Id}}", ID);
        final Path state = Files.createDirectories(context.paths().tasks().containerState(TASK));
        org.fuin.porelo.wire.Sidecar.recordId(state, ID);
        final TaskResult result = new TaskResult(context.paths());
        result.prepare(TASK, NAME);
        return result;
    }

    private void listedAs(final String status) {
        runner.answering(
                "ps",
                TASK
                        + "\t"
                        + status
                        + "\t1788500000\t1788509999\tuc\tguarded\t\t\t"
                        + ID
                        + "\twork\n");
    }

    private Path written(final TaskResult result, final byte[] content) throws IOException {
        return Files.write(result.box(TASK).resolve(NAME), content);
    }

    @Test
    void aFileWrittenIntoTheBoxIsHandedBackWhole() throws IOException {
        // The window reads this text on another machine; a cut or changed byte is lost work.
        final TaskResult result = task(context(), true);
        final String idea = "{\"idea\": \"Grüße 😀\"}\n\ttabbed\r\n";
        final Path file = written(result, idea.getBytes(StandardCharsets.UTF_8));

        assertThat(result.take(TASK))
                .as("taken whole, with what was read")
                .isEqualTo(
                        new TaskResult.Taken(
                                NAME,
                                TaskResult.State.HANDED,
                                idea.getBytes(StandardCharsets.UTF_8).length));
        assertThat(result.answer(TASK))
                .as("the reader is answered its text")
                .usingRecursiveComparison()
                .ignoringFields("takenAt")
                .isEqualTo(
                        new TaskResult.Answer(
                                new TaskResult.Taken(
                                        NAME,
                                        TaskResult.State.HANDED,
                                        idea.getBytes(StandardCharsets.UTF_8).length),
                                idea));
        assertThat(file).as("the agent's own file stays in its box").hasContent(idea);
    }

    @Test
    void aRecordedSizeThatIsAFractionIsNoRecordRatherThanCutToAWholeNumber() throws IOException {
        final TaskResult result = task(context(), true);
        written(result, "four".getBytes(StandardCharsets.UTF_8));
        assertThat(result.take(TASK)).isNotNull();
        final Path record;
        try (java.util.stream.Stream<Path> files = Files.walk(dir)) {
            record =
                    files.filter(each -> each.getFileName().toString().equals("taken.json"))
                            .findFirst()
                            .orElseThrow();
        }
        Files.writeString(
                record, "{\"name\": \"" + NAME + "\", \"state\": \"handed\", \"bytes\": 4.5}");

        assertThat(result.taken(TASK))
                .as("a size of 4.5 bytes is no size; never taken as 4")
                .isNull();
    }

    @Test
    void aFileOfExactlyTheBoundIsHandedBackAndOneByteMoreIsTooLargeWithItsSize()
            throws IOException {
        // An unbounded read lets one task fill the host's disk and every reply of the daemon.
        final TaskResult result = task(context(), true);
        written(result, "a".repeat(TaskResult.MOST).getBytes(StandardCharsets.UTF_8));
        assertThat(result.take(TASK).state())
                .as("1 MiB is still handed back")
                .isEqualTo(TaskResult.State.HANDED);

        result.clear(TASK);
        written(result, "a".repeat(3 * TaskResult.MOST + 7).getBytes(StandardCharsets.UTF_8));
        assertThat(result.take(TASK))
                .as("too large, with the size its attributes give")
                .isEqualTo(
                        new TaskResult.Taken(
                                NAME, TaskResult.State.TOO_LARGE, 3L * TaskResult.MOST + 7));
        assertThat(result.answer(TASK).content()).as("no part of it is kept").isNull();
        assertThat(context().paths().tasks().result(TASK).resolve("taken"))
                .as("nothing of it is kept on the host")
                .doesNotExist();
    }

    @Test
    void aLinkIsUnreadableAndWhatItPointsAtIsNeverRead() throws IOException {
        // A link in the box would hand a host file the agent cannot see to whoever reads results.
        final TaskResult result = task(context(), true);
        final Path secret = Files.writeString(dir.resolve("secret"), "the host's own words");
        final Path link = Files.createSymbolicLink(result.box(TASK).resolve(NAME), secret);

        assertThat(result.take(TASK))
                .as("a link is not a file handed back")
                .isEqualTo(new TaskResult.Taken(NAME, TaskResult.State.UNREADABLE, 0));
        assertThat(result.answer(TASK).content()).as("nothing is answered").isNull();
        try (Stream<Path> kept = Files.walk(context().paths().tasks().result(TASK))) {
            assertThat(
                            kept.filter(
                                            path ->
                                                    Files.isRegularFile(
                                                            path,
                                                            java.nio.file.LinkOption
                                                                    .NOFOLLOW_LINKS))
                                    .map(TaskResultTest::read)
                                    .filter(text -> text.contains("the host's own words")))
                    .as("the target's content is nowhere in what the host keeps")
                    .isEmpty();
        }
        assertThat(Files.isSymbolicLink(link)).as("the link is put back as it was").isTrue();
        assertThat(secret).as("its target is untouched").hasContent("the host's own words");
    }

    @Test
    void textThatIsNotUtf8OrHoldsAControlCharacterIsUnreadable() throws IOException {
        // A reply the window cannot decode, or one six times its size on the wire, answers nothing.
        final TaskResult result = task(context(), true);
        written(result, new byte[] {'o', 'k', (byte) 0xC3, (byte) 0x28});
        assertThat(result.take(TASK))
                .isEqualTo(new TaskResult.Taken(NAME, TaskResult.State.UNREADABLE, 4));
        written(result, "nul\0here".getBytes(StandardCharsets.UTF_8));
        assertThat(result.take(TASK))
                .isEqualTo(new TaskResult.Taken(NAME, TaskResult.State.UNREADABLE, 8));
    }

    @Test
    void noFileIsMissingAndOneWrittenLaterIsTakenAtTheNextEnd() throws IOException {
        // Saying missing for a file that exists, or never looking again, loses the task's answer.
        final TaskResult result = task(context(), true);
        assertThat(result.answer(TASK))
                .as("nothing was taken yet")
                .usingRecursiveComparison()
                .ignoringFields("takenAt")
                .isEqualTo(
                        new TaskResult.Answer(
                                new TaskResult.Taken(NAME, TaskResult.State.MISSING, 0), null));
        assertThat(result.take(TASK))
                .isEqualTo(new TaskResult.Taken(NAME, TaskResult.State.MISSING, 0));
        written(result, "late".getBytes(StandardCharsets.UTF_8));
        assertThat(result.take(TASK).state()).isEqualTo(TaskResult.State.HANDED);
    }

    @Test
    void aFileHandedBackIsKeptWhenALaterEndFindsItGoneOrChanged() throws IOException {
        // The end a task declared is what it handed back; a later end must not overwrite it.
        final TaskResult result = task(context(), true);
        final Path file = written(result, "first".getBytes(StandardCharsets.UTF_8));
        result.takeFinal(TASK);
        Files.delete(file);
        assertThat(result.take(TASK).state()).isEqualTo(TaskResult.State.HANDED);
        written(result, "second".getBytes(StandardCharsets.UTF_8));
        result.take(TASK);
        assertThat(result.answer(TASK).content()).isEqualTo("first");
    }

    @Test
    void aStoppedTaskIsListedWithWhatItHandedBack() throws IOException {
        // A window learns of the end from the listing; a result taken only on request is missed.
        final PoreloContext context = context();
        final TaskResult result = task(context, false);
        written(result, "done".getBytes(StandardCharsets.UTF_8));

        final Map<?, ?> listed =
                (Map<?, ?>)
                        new TaskInventory(TaskInventory.Parts.of(context))
                                .tasks()
                                .getFirst()
                                .asMap()
                                .get("result");

        assertThat(listed)
                .as("the listing took it and says so")
                .isEqualTo(Map.of("name", NAME, "state", "handed", "bytes", 4L));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Created", "Initialized", ""})
    void aTaskNotKnownToHaveRunIsListedWithoutTakingAndItsEndHandsTheFile(final String status)
            throws IOException {
        // A created container is not running, yet nothing ran in it: a "missing" taken then is read
        // as final and the file its agent writes half a second later is dropped.
        final PoreloContext context = context();
        final TaskResult result = task(context, status);

        new TaskInventory(TaskInventory.Parts.of(context)).tasks();

        assertThat(result.taken(TASK))
                .as("a listing takes nothing before the runtime says the task ran: %s", status)
                .isNull();

        written(result, "done".getBytes(StandardCharsets.UTF_8));
        listedAs("Exited (0) 1 second ago");
        final Map<?, ?> listed =
                (Map<?, ?>)
                        new TaskInventory(TaskInventory.Parts.of(context))
                                .tasks()
                                .getFirst()
                                .asMap()
                                .get("result");

        assertThat(listed)
                .as("its end hands the file")
                .isEqualTo(Map.of("name", NAME, "state", "handed", "bytes", 4L));
    }

    @Test
    void repeatedListingsOfATaskThatWroteNothingLeaveItsKeptMissingAlone() throws IOException {
        // Rewriting each missing result on every listing makes an idle task keep writing to disk.
        final PoreloContext context = context();
        final TaskResult result = task(context, false);
        new TaskInventory(TaskInventory.Parts.of(context)).tasks();
        final Path record = context.paths().tasks().result(TASK).resolve("taken.json");
        Files.setLastModifiedTime(record, FileTime.fromMillis(1_000));
        final FileTime before = Files.getLastModifiedTime(record);

        new TaskInventory(TaskInventory.Parts.of(context)).tasks();
        new TaskInventory(TaskInventory.Parts.of(context)).tasks();

        assertThat(result.taken(TASK))
                .as("missing stays provisional without changing the answer")
                .isEqualTo(new TaskResult.Taken(NAME, TaskResult.State.MISSING, 0));
        assertThat(Files.getLastModifiedTime(record))
                .as("an equal result is never rewritten")
                .isEqualTo(before);
    }

    @Test
    void twoRetakesOfAKeptMissingKeepTheSameWholeResult() throws Exception {
        // Two readers must neither lose the late result nor replace it with a racing missing.
        final TaskResult result = task(context(), false);
        result.takeOnce(TASK);
        written(result, "late".getBytes(StandardCharsets.UTF_8));
        final CountDownLatch ready = new CountDownLatch(2);
        final CountDownLatch start = new CountDownLatch(1);
        final java.util.concurrent.Callable<TaskResult.Taken> retake =
                () -> {
                    ready.countDown();
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("the retakes were not released");
                    }
                    return result.takeOnce(TASK);
                };
        try (final var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            final var first = executor.submit(retake);
            final var second = executor.submit(retake);
            try {
                assertThat(ready.await(5, TimeUnit.SECONDS))
                        .as("both retakes are ready together")
                        .isTrue();
            } finally {
                start.countDown();
            }
            final TaskResult.Taken expected =
                    new TaskResult.Taken(NAME, TaskResult.State.HANDED, 4);
            assertThat(first.get(5, TimeUnit.SECONDS))
                    .as("the first reader gets the whole result")
                    .isEqualTo(expected);
            assertThat(second.get(5, TimeUnit.SECONDS))
                    .as("the second reader gets the same result")
                    .isEqualTo(expected);
        }
        assertThat(result.answer(TASK))
                .as("the kept answer retains the complete content")
                .usingRecursiveComparison()
                .ignoringFields("takenAt")
                .isEqualTo(
                        new TaskResult.Answer(
                                new TaskResult.Taken(NAME, TaskResult.State.HANDED, 4), "late"));
    }

    @Test
    void aListingTakesAgainUnlessTheKeptFileIsFinal() throws IOException {
        // A listing's take is not final: only the file taken at Done is the task's last answer.
        final TaskResult result = task(context(), false);
        assertThat(result.takeOnce(TASK))
                .isEqualTo(new TaskResult.Taken(NAME, TaskResult.State.MISSING, 0));
        final Path file = written(result, "late".getBytes(StandardCharsets.UTF_8));

        assertThat(result.takeOnce(TASK))
                .as("the kept missing is taken again")
                .isEqualTo(new TaskResult.Taken(NAME, TaskResult.State.HANDED, 4));

        Files.writeString(file, "changed");
        assertThat(result.takeOnce(TASK))
                .as("a kept handed that is not final is taken again")
                .isEqualTo(new TaskResult.Taken(NAME, TaskResult.State.HANDED, 7));

        result.takeFinal(TASK);
        Files.writeString(file, "after the end");
        assertThat(result.takeOnce(TASK))
                .as("a final one is never taken again")
                .isEqualTo(new TaskResult.Taken(NAME, TaskResult.State.HANDED, 7));
        assertThat(result.answer(TASK).content()).isEqualTo("changed");
    }

    @Test
    void itIsStillAnsweredAfterTheContainerAndTheTaskAreRemoved() throws IOException {
        // The window reads the result after the task's end, which may have removed everything.
        final PoreloContext context = context();
        final TaskResult result = task(context, false);
        written(result, "kept".getBytes(StandardCharsets.UTF_8));

        new TaskControl(context).remove(TASK, false, true);

        assertThat(context.paths().tasks().taskRecord(TASK))
                .as("the task's record went with it")
                .doesNotExist();
        assertThat(result.box(TASK)).as("its box went with it").doesNotExist();
        assertThat(new TaskResult(context.paths()).answer(TASK))
                .as("taken at the removal and answered after it")
                .usingRecursiveComparison()
                .ignoringFields("takenAt")
                .isEqualTo(
                        new TaskResult.Answer(
                                new TaskResult.Taken(NAME, TaskResult.State.HANDED, 4), "kept"));
    }

    @Test
    void theNextStartForgetsWhatWasTakenAndKeepsTheName() throws IOException {
        // An answer left from the run before reads as this run's, which handed nothing yet.
        final PoreloContext context = context();
        final TaskResult result = task(context, false);
        final Path file = written(result, "old".getBytes(StandardCharsets.UTF_8));
        result.take(TASK);
        runner.answering("{{.State.Pid}}", ProcessHandle.current().pid() + " a1b2c3d4e5f6");
        LegacyTaskFixture.resolverAndProxy(context, TASK);

        assertThat(new TaskControl(context).resume(TASK).outcome())
                .isEqualTo(TaskControl.Outcome.RESUMED);

        assertThat(result.taken(TASK)).as("what was taken is forgotten").isNull();
        assertThat(result.name(TASK)).as("a task brought back keeps its name").isEqualTo(NAME);
        assertThat(file).as("the agent's own file is its own").hasContent("old");
    }

    static Stream<String> refusedNames() {
        return Stream.of(
                "",
                ".",
                "..",
                "dir/idea.json",
                "/idea.json",
                "line\nbreak",
                "nul\0here",
                "escape\u001bhere",
                "x".repeat(TaskResult.MOST_NAME + 1),
                "€".repeat(86));
    }

    @ParameterizedTest
    @MethodSource("refusedNames")
    void aNameThatIsNoSingleFilesIsRefused(final String name) {
        // A directory part or a dot-dot would take a file from outside the box.
        assertThat(TaskResult.refusal(name)).as("refused: %s", name).isNotNull();
    }

    @Test
    void aSingleFilesNameIsTaken() {
        assertThat(TaskResult.refusal(NAME)).isNull();
        assertThat(TaskResult.refusal("x".repeat(TaskResult.MOST_NAME))).isNull();
        assertThat(TaskResult.refusal("..idea")).isNull();
    }

    private static String read(final Path file) {
        try {
            return Files.readString(file, StandardCharsets.ISO_8859_1);
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    @Test
    void aFileTheAgentWroteWhileTheOldOneWasTakenStays() throws IOException {
        // A rename back would replace the new file with the one just taken.
        final Path held = Files.writeString(dir.resolve("held"), "taken");
        final Path file = Files.writeString(dir.resolve("idea.json"), "written meanwhile");

        TaskResult.putBack(held, file);

        assertThat(file).hasContent("written meanwhile");
        assertThat(held).doesNotExist();
    }

    @Test
    void aTakenFileGoesBackWhereNothingWasWritten() throws IOException {
        final Path held = Files.writeString(dir.resolve("held"), "taken");
        final Path file = dir.resolve("idea.json");

        TaskResult.putBack(held, file);

        assertThat(file).hasContent("taken");
        assertThat(held).doesNotExist();
    }

    private TaskResult.Answer now(final TaskResult result) throws IOException {
        final TaskResult.Answer answer = result.takeNow(TASK);
        assertThat(answer).as("an answer to a take on request").isNotNull();
        return answer;
    }

    @Test
    void aRunningTasksNewestFileIsTakenOnRequestEachTimeWithItsOwnTime() throws IOException {
        // A caller reads a lasting task's work while it runs; a newer file replaces the older one.
        final TaskResult result = task(context(), true);
        written(result, "first".getBytes(StandardCharsets.UTF_8));
        final TaskResult.Answer first = now(result);
        written(result, "second".getBytes(StandardCharsets.UTF_8));
        final TaskResult.Answer second = now(result);

        assertThat(first.content()).isEqualTo("first");
        assertThat(first.takenAt()).matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z");
        assertThat(second.content()).isEqualTo("second");
        assertThat(second.takenAt())
                .as("a different file taken within the same second has a time of its own")
                .isNotEqualTo(first.takenAt());
        assertThat(java.time.Instant.parse(second.takenAt()))
                .as("and a later one")
                .isAfter(java.time.Instant.parse(first.takenAt()));
        assertThat(second.found()).as("the take's own file is answered").isNull();
        assertThat(result.answer(TASK).content())
                .as("answered without a take after it")
                .isEqualTo("second");
    }

    @Test
    void aFileOfTheSameSizeWithOtherBytesReplacesTheKeptOne() throws IOException {
        // Compared by the content: a size alone would keep the older file of four bytes.
        final TaskResult result = task(context(), true);
        written(result, "aaaa".getBytes(StandardCharsets.UTF_8));
        now(result);
        written(result, "bbbb".getBytes(StandardCharsets.UTF_8));

        assertThat(now(result).content()).isEqualTo("bbbb");
    }

    @Test
    void twoTakesOfTheSameBytesLeaveTheKeptRecordAndItsTimeAlone() throws IOException {
        // A caller polling with now sees no new result while the agent wrote nothing new.
        final PoreloContext context = context();
        final TaskResult result = task(context, true);
        written(result, "same".getBytes(StandardCharsets.UTF_8));
        final TaskResult.Answer first = now(result);
        final Path record = context.paths().tasks().result(TASK).resolve("taken.json");
        final FileTime old = FileTime.fromMillis(0);
        Files.setLastModifiedTime(record, old);

        final TaskResult.Answer second = now(result);

        assertThat(second.takenAt()).isEqualTo(first.takenAt());
        assertThat(Files.getLastModifiedTime(record))
                .as("the record is not written")
                .isEqualTo(old);
    }

    @Test
    void aTakeOnRequestThatFindsNoFileAnswersTheEarlierOneAndWhatItFound() throws IOException {
        final TaskResult result = task(context(), true);
        final Path file = written(result, "kept".getBytes(StandardCharsets.UTF_8));
        final TaskResult.Answer kept = now(result);
        Files.delete(file);

        final TaskResult.Answer missing = now(result);
        assertThat(missing.content()).isEqualTo("kept");
        assertThat(missing.takenAt()).isEqualTo(kept.takenAt());
        assertThat(missing.found()).isEqualTo(TaskResult.State.MISSING);

        Files.write(file, new byte[TaskResult.MOST + 1]);
        final TaskResult.Answer large = now(result);
        assertThat(large.content()).isEqualTo("kept");
        assertThat(large.found()).isEqualTo(TaskResult.State.TOO_LARGE);
        assertThat(result.answer(TASK).found()).as("a finding is never kept").isNull();
    }

    @Test
    void aLinkSwappedInAfterAHandedFileIsUnreadableAndItsTargetNeverAppears() throws IOException {
        final TaskResult result = task(context(), true);
        final Path file = written(result, "kept".getBytes(StandardCharsets.UTF_8));
        now(result);
        Files.delete(file);
        final Path secret = Files.writeString(dir.resolve("host-file"), "not the agent's");
        Files.createSymbolicLink(file, secret);

        final TaskResult.Answer answer = now(result);

        assertThat(answer.content()).isEqualTo("kept");
        assertThat(answer.found()).isEqualTo(TaskResult.State.UNREADABLE);
        assertThat(answer.toString()).doesNotContain("not the agent's");
    }

    @Test
    void theFileHandedAtTheDeclaredEndStaysFinalEvenWithTheSameBytes() throws IOException {
        final TaskResult result = task(context(), true);
        final Path file = written(result, "done".getBytes(StandardCharsets.UTF_8));
        final String at = now(result).takenAt();
        result.takeFinal(TASK);
        Files.writeString(file, "after the end");

        final TaskResult.Answer answer = now(result);
        assertThat(answer.content()).isEqualTo("done");
        assertThat(answer.takenAt()).as("the same bytes keep their time").isEqualTo(at);
        result.take(TASK);
        assertThat(result.answer(TASK).content()).as("a stop keeps it too").isEqualTo("done");
    }

    @Test
    void aDeclaredEndAfterALiveTakeOfOtherBytesTakesTheNewerFileAsFinal() throws IOException {
        final TaskResult result = task(context(), true);
        final Path file = written(result, "draft".getBytes(StandardCharsets.UTF_8));
        now(result);
        Files.writeString(file, "final");
        result.takeFinal(TASK);
        Files.writeString(file, "later");

        assertThat(now(result).content()).isEqualTo("final");
    }

    @Test
    void aDeclaredEndThatFindsNoFileKeepsTheEarlierOneAsFinal() throws IOException {
        final TaskResult result = task(context(), true);
        final Path file = written(result, "draft".getBytes(StandardCharsets.UTF_8));
        now(result);
        Files.delete(file);
        result.takeFinal(TASK);
        Files.writeString(file, "later");

        assertThat(now(result).content()).isEqualTo("draft");
    }

    @Test
    void aStopAfterALiveTakeTakesTheNewerFile() throws IOException {
        final TaskResult result = task(context(), true);
        final Path file = written(result, "live".getBytes(StandardCharsets.UTF_8));
        now(result);
        Files.writeString(file, "at the stop");

        result.take(TASK);

        assertThat(result.answer(TASK).content()).isEqualTo("at the stop");
    }

    @Test
    void afterRemovalATakeOnRequestTakesNothingAndAnswersTheKeptFile() throws IOException {
        final TaskResult result = task(context(), true);
        written(result, "kept".getBytes(StandardCharsets.UTF_8));
        now(result);
        result.ended(TASK);

        final TaskResult.Answer answer = now(result);
        assertThat(answer.content()).isEqualTo("kept");
        assertThat(answer.found()).isNull();
        assertThat(result.box(TASK)).doesNotExist();
    }

    @Test
    void aTakeOnRequestOfANameWithADirectoryPartMakesNothing() throws IOException {
        final TaskResult result = new TaskResult(context().paths());
        assertThat(result.takeNow("../" + TASK)).isNull();
        assertThat(result.takeNow(TASK)).as("no task of that name").isNull();
        assertThat(context().paths().tasks().result(TASK)).doesNotExist();
    }

    @Test
    void twoTakesOnRequestAtOnceEachAnswerAWholeFile() throws Exception {
        final TaskResult result = task(context(), true);
        written(result, "one".getBytes(StandardCharsets.UTF_8));
        final var pool = Executors.newFixedThreadPool(2);
        try {
            final var a = pool.submit(() -> result.takeNow(TASK));
            final var b = pool.submit(() -> result.takeNow(TASK));
            final TaskResult.Answer first = a.get(30, TimeUnit.SECONDS);
            final TaskResult.Answer second = b.get(30, TimeUnit.SECONDS);
            assertThat(first.content()).isEqualTo("one");
            assertThat(second.content()).isEqualTo("one");
            assertThat(second.takenAt())
                    .as("the same file taken twice keeps one time")
                    .isNotNull()
                    .isEqualTo(first.takenAt());
        } finally {
            pool.shutdownNow();
        }
        assertThat(result.box(TASK).resolve(NAME)).as("put back into the box").hasContent("one");
    }

    /** Waits until a thread blocks, on the result lock here, or has ended. */
    private static void blockedOrEnded(final Thread thread) {
        final long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (thread.getState() != Thread.State.WAITING
                && thread.getState() != Thread.State.TERMINATED) {
            assertThat(System.nanoTime() - until).as("the thread blocks or ends").isNegative();
            Thread.onSpinWait();
        }
    }

    @Test
    void aTakeOnRequestRacingARemovalMakesNoResultFolderAgain() throws Exception {
        // A take waiting on the lock while the result is forgotten would make the folder again.
        final PoreloContext context = context();
        final TaskResult result = task(context, true);
        written(result, "kept".getBytes(StandardCharsets.UTF_8));
        final Path directory = context.paths().tasks().result(TASK);
        final java.util.concurrent.FutureTask<TaskResult.Answer> take =
                new java.util.concurrent.FutureTask<>(() -> result.takeNow(TASK));

        FileLocks.holding(
                directory.resolve("result.lock"),
                () -> {
                    blockedOrEnded(Thread.ofPlatform().start(take));
                    result.forget(TASK);
                    return true;
                });

        assertThat(take.get(30, TimeUnit.SECONDS)).as("nothing taken, nothing kept").isNull();
        assertThat(directory).as("the removed folder is not made again").doesNotExist();
    }

    @Test
    void aClearRacingARemovalMakesNoResultFolderAgain() throws Exception {
        final PoreloContext context = context();
        final TaskResult result = task(context, true);
        final Path directory = context.paths().tasks().result(TASK);
        final java.util.concurrent.FutureTask<Boolean> clear =
                new java.util.concurrent.FutureTask<>(
                        () -> {
                            result.clear(TASK);
                            return true;
                        });

        FileLocks.holding(
                directory.resolve("result.lock"),
                () -> {
                    blockedOrEnded(Thread.ofPlatform().start(clear));
                    result.forget(TASK);
                    return true;
                });

        assertThat(clear.get(30, TimeUnit.SECONDS)).isTrue();
        assertThat(directory).as("the removed folder is not made again").doesNotExist();
    }

    @Test
    void anAnswerReadsTheRecordAndTheContentUnderTheLock() throws Exception {
        // Read beside a take, a new content would be answered under the old record's size and time.
        final PoreloContext context = context();
        final TaskResult result = task(context, true);
        written(result, "first".getBytes(StandardCharsets.UTF_8));
        final TaskResult.Answer before = now(result);
        final Path directory = context.paths().tasks().result(TASK);
        final java.util.concurrent.FutureTask<TaskResult.Answer> reading =
                new java.util.concurrent.FutureTask<>(() -> result.answer(TASK));

        FileLocks.holding(
                directory.resolve("result.lock"),
                () -> {
                    // A take halfway: its content written, its record not yet.
                    Files.writeString(directory.resolve("taken"), "half of a take");
                    blockedOrEnded(Thread.ofPlatform().start(reading));
                    Files.writeString(directory.resolve("taken"), "first");
                    return true;
                });

        assertThat(reading.get(30, TimeUnit.SECONDS))
                .as("the record and the content of one take")
                .usingRecursiveComparison()
                .isEqualTo(before);
    }

    @Test
    void aRecordThatCannotBeWrittenLeavesTheEarlierContentUnderItsRecord() throws IOException {
        // The new content under the old record answers it with the old size and time.
        final PoreloContext context = context();
        final TaskResult result = task(context, true);
        final Path file = written(result, "first".getBytes(StandardCharsets.UTF_8));
        final TaskResult.Answer before = now(result);
        final Path directory = context.paths().tasks().result(TASK);
        final Path blocker =
                Files.writeString(
                        Files.createDirectory(directory.resolve("taken.json.new"))
                                .resolve("in-the-way"),
                        "x");
        Files.writeString(file, "second");

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> result.takeNow(TASK))
                .as("the failed record write is said")
                .isInstanceOf(IOException.class);
        Files.delete(blocker);
        Files.delete(blocker.getParent());

        assertThat(result.answer(TASK))
                .as("the earlier content under its own record")
                .usingRecursiveComparison()
                .isEqualTo(before);
    }

    @Test
    void aFirstRecordThatCannotBeWrittenKeepsNoContent() throws IOException {
        final PoreloContext context = context();
        final TaskResult result = task(context, true);
        written(result, "first".getBytes(StandardCharsets.UTF_8));
        final Path directory = context.paths().tasks().result(TASK);
        final Path blocker =
                Files.writeString(
                        Files.createDirectory(directory.resolve("taken.json.new"))
                                .resolve("in-the-way"),
                        "x");

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> result.takeNow(TASK))
                .isInstanceOf(IOException.class);
        Files.delete(blocker);
        Files.delete(blocker.getParent());

        assertThat(directory.resolve("taken"))
                .as("no content is kept without its record")
                .doesNotExist();
        assertThat(result.answer(TASK).content()).isNull();
    }

    @Test
    void aPipeOrADirectoryInPlaceOfTheFileAfterAHandedOneIsUnreadableAndTheEarlierIsKept()
            throws Exception {
        // A pipe opened by the host would block the take; neither is a file handed back.
        final TaskResult result = task(context(), true);
        final Path file = written(result, "kept".getBytes(StandardCharsets.UTF_8));
        final TaskResult.Answer kept = now(result);
        Files.delete(file);
        final Process mkfifo = new ProcessBuilder("mkfifo", file.toString()).start();
        assertThat(mkfifo.waitFor(30, TimeUnit.SECONDS) && mkfifo.exitValue() == 0)
                .as("a pipe is made in place of the file")
                .isTrue();

        final TaskResult.Answer pipe =
                org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
                        java.time.Duration.ofSeconds(30), () -> now(result));
        assertThat(pipe.content()).isEqualTo("kept");
        assertThat(pipe.takenAt()).isEqualTo(kept.takenAt());
        assertThat(pipe.found()).isEqualTo(TaskResult.State.UNREADABLE);

        Files.delete(file);
        Files.createDirectory(file);
        final TaskResult.Answer directory = now(result);
        assertThat(directory.content()).isEqualTo("kept");
        assertThat(directory.takenAt()).isEqualTo(kept.takenAt());
        assertThat(directory.found()).isEqualTo(TaskResult.State.UNREADABLE);
    }

    @Test
    void aTakeThatFailsWithNoFileToLoseHoldsNoAgentUp() throws IOException {
        // On a full disk even the note that none was handed back cannot be written.
        final TaskResult result = task(context(), true);
        Files.createDirectories(
                result.box(TASK).resolveSibling("taken.json.new").resolve("in-the-way"));
        assertThatThrownBy(() -> result.take(TASK)).isInstanceOf(IOException.class);

        org.assertj.core.api.Assertions.assertThatCode(() -> result.keepBeforeAgent(TASK))
                .doesNotThrowAnyException();
    }

    @Test
    void aFileThatCannotBeMovedOutOfTheBoxIsNotCalledUnusable() throws IOException {
        // Read as unusable, it held no agent up, and the next one wrote over it.
        final TaskResult result = task(context(), true);
        final Path file = written(result, "whole".getBytes(StandardCharsets.UTF_8));
        final var open = Files.getPosixFilePermissions(result.box(TASK));
        Files.setPosixFilePermissions(
                result.box(TASK),
                java.nio.file.attribute.PosixFilePermissions.fromString("r-xr-xr-x"));
        try {
            assertThatThrownBy(() -> result.keepBeforeAgent(TASK))
                    .isInstanceOfSatisfying(
                            TaskResult.NotKept.class, ex -> assertThat(ex.file()).isEqualTo(file));
        } finally {
            Files.setPosixFilePermissions(result.box(TASK), open);
        }

        assertThat(file).hasContent("whole");
    }

    @Test
    void aFileWithAControlCharacterHoldsNoAgentUp() throws IOException {
        final TaskResult result = task(context(), true);
        written(result, new byte[] {'a', 0, 'b'});
        Files.createDirectories(
                result.box(TASK).resolveSibling("taken.json.new").resolve("in-the-way"));

        org.assertj.core.api.Assertions.assertThatCode(() -> result.keepBeforeAgent(TASK))
                .as("it can never be handed back")
                .doesNotThrowAnyException();
    }
}
