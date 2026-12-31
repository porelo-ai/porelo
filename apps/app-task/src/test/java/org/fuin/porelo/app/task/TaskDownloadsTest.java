package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.fuin.porelo.contracts.daemon.taskfiles.FileKind;
import org.fuin.porelo.contracts.daemon.taskfiles.FolderReason;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link TaskDownloads}.
 *
 * <p>The harm guarded: the person gets other bytes than the file had, a file of another task, or a
 * file too large for their machine; and what was copied for them stays for good.
 */
class TaskDownloadsTest {

    private static final String TASK = "porelo-uc-shell";

    private static final String OTHER = "porelo-uc-other";

    private static final String FILE = "/workspace/report.bin";

    private static final int LIMIT = 3 * TaskDownloads.PART;

    private static final String ME = "someone";

    @TempDir Path dir;

    private final RecordingRuntime runtime = new RecordingRuntime();

    private final Map<String, String> runs = new HashMap<>(Map.of(TASK, "c1", OTHER, "c2"));

    private Instant now = Instant.parse("2030-01-01T00:00:00Z");

    private final Clock clock =
            new Clock() {
                @Override
                public ZoneId getZone() {
                    return ZoneOffset.UTC;
                }

                @Override
                public Clock withZone(final ZoneId zone) {
                    return this;
                }

                @Override
                public Instant instant() {
                    return now;
                }
            };

    private TaskDownloads downloads;

    private RecordingRuntime.Task task;

    private final List<String> record = new ArrayList<>();

    @BeforeEach
    void twoTasks() {
        task = new RecordingRuntime.Task(TASK, "c1");
        runtime.state().tasks.put(TASK, task);
        runtime.state().tasks.put(OTHER, new RecordingRuntime.Task(OTHER, "c2"));
        downloads =
                downloads(
                        name -> LIMIT,
                        (name, run, path, bytes, sha256, by) ->
                                record.add(name + " " + run + " " + path + " " + bytes + " " + by));
    }

    private TaskDownloads downloads(
            final TaskDownloads.Limit limit, final TaskDownloads.Record written) {
        return new TaskDownloads(
                new TaskDownloads.Parts(
                        runtime::files,
                        name -> runs.getOrDefault(name, ""),
                        limit,
                        written,
                        dir.resolve("state/take-outs"),
                        dir.resolve("run/listings"),
                        clock,
                        () -> LimitFactors.DEFAULT,
                        () -> List.of("porelo", "task", "read-folder"),
                        id -> null));
    }

    @Test
    void aFileIsWrittenDownOnceBeforeAnyOfItIsGivenAndNoneThatIsRefused() throws Exception {
        task.files.put(FILE, "marker");

        final String copy = downloads.first(TASK, false, FILE, ME).copy();
        downloads.next(TASK, FILE, copy, 0);
        downloads.whole(TASK, false, FILE, "other", file -> file.bytes());
        refused(() -> downloads.first(TASK, false, "/none", ME));

        assertThat(record)
                .containsExactly(
                        TASK + " c1 " + FILE + " 6 " + ME, TASK + " c1 " + FILE + " 6 other");
    }

    @Test
    void aFileThatCannotBeWrittenDownIsNotGivenAndLeavesNoCopy() throws Exception {
        task.files.put(FILE, "marker");
        final TaskDownloads unwritten =
                downloads(
                        name -> LIMIT,
                        (name, run, path, bytes, sha256, by) -> {
                            throw new IOException("no space left");
                        });

        assertThat(refused(() -> unwritten.first(TASK, false, FILE, ME)))
                .hasMessageContaining("no space left");
        assertThat(refused(() -> unwritten.whole(TASK, false, FILE, ME, file -> "used")))
                .hasMessageContaining("no space left");
        assertThat(kept()).isEmpty();
    }

    @Test
    void aTaskWhoseLimitCannotBeReadGivesNothingOut() throws Exception {
        task.files.put(FILE, "marker");
        final TaskDownloads unread =
                downloads(
                        name -> {
                            throw new IOException("take-out.limit is no size");
                        },
                        (name, run, path, bytes, sha256, by) -> record.add(path));

        final TaskDownloads.Refused refused = refused(() -> unread.first(TASK, false, FILE, ME));

        assertThat(refused.why()).isEqualTo(TaskDownloads.Why.FAILED);
        assertThat(refused).hasMessageContaining("take-out.limit is no size");
        assertThat(runtime.state().asked).as("the task is not read").isEmpty();
    }

    @Test
    void aCopyACommandWorksWithOutlastsADaemonThatStartsAndSweepsMeanwhile() throws Exception {
        final String content = large();
        task.files.put(FILE, content);
        final TaskDownloads daemon = downloads(name -> LIMIT, (n, r, p, b, s, by) -> {});
        final ByteArrayOutputStream taken = new ByteArrayOutputStream();

        downloads.whole(
                TASK,
                false,
                FILE,
                ME,
                file -> {
                    now = now.plus(Duration.ofHours(1));
                    try (ExecutorService other = Executors.newSingleThreadExecutor()) {
                        other.submit(daemon::clear).get();
                        other.submit(daemon::sweep).get();
                    } catch (final Exception ex) {
                        throw new IOException(ex);
                    }
                    file.to(taken);
                    return file.bytes();
                });

        assertThat(taken.toString(StandardCharsets.UTF_8)).isEqualTo(content);
        assertThat(kept()).as("nothing of it is left once it is used").isEmpty();
    }

    private static TaskDownloads.Refused refused(final ThrowingCallable call) {
        final TaskDownloads.Refused refused =
                catchThrowableOfType(TaskDownloads.Refused.class, call);
        assertThat(refused).as("it is refused").isNotNull();
        return refused;
    }

    private List<Path> kept() throws IOException {
        final Path folder = dir.resolve("state/take-outs");
        if (!Files.exists(folder)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(folder)) {
            return files.toList();
        }
    }

    private static String large() {
        final StringBuilder text = new StringBuilder();
        for (int n = 0; text.length() < TaskDownloads.PART + 1000; n++) {
            text.append(n).append(' ');
        }
        return text.toString();
    }

    @Test
    void aFileComesInPartsOfOneCopyThoughTheAgentChangesIt() throws Exception {
        final String content = large();
        task.files.put(FILE, content);

        final TaskDownloads.Part first = downloads.first(TASK, false, FILE, ME);
        task.files.put(FILE, "other words");
        final TaskDownloads.Part second =
                downloads.next(TASK, FILE, first.copy(), first.content().length);

        final ByteArrayOutputStream whole = new ByteArrayOutputStream();
        whole.write(first.content());
        whole.write(second.content());
        assertThat(first.content()).hasSize(TaskDownloads.PART);
        assertThat(whole.toString(StandardCharsets.UTF_8)).isEqualTo(content);
        assertThat(first.bytes()).isEqualTo(content.length());
        assertThat(second.sha256()).isEqualTo(first.sha256());
        assertThat(runtime.state().asked)
                .filteredOn(line -> line.startsWith("archive"))
                .as("the task is read once")
                .hasSize(1);
    }

    @Test
    void theSameOffsetGivesTheSameAnswerUntilTheCopyWasTakenWhole() throws Exception {
        task.files.put(FILE, "marker");
        final TaskDownloads.Part first = downloads.first(TASK, false, FILE, ME);

        assertThat(downloads.next(TASK, FILE, first.copy(), 0).content())
                .as("an answer that was lost")
                .isEqualTo(first.content());
        assertThat(downloads.next(TASK, FILE, first.copy(), 6).content()).isEmpty();
        assertThat(downloads.next(TASK, FILE, first.copy(), 6).content()).isEmpty();
        downloads.done(first.copy());

        assertThat(refused(() -> downloads.next(TASK, FILE, first.copy(), 6)).why())
                .isEqualTo(TaskDownloads.Why.COPY_GONE);
        assertThat(kept()).as("nothing of it is left").isEmpty();
    }

    @Test
    void aCopyIsGoneForAnotherTaskPathOrRun() throws Exception {
        task.files.put(FILE, "marker");
        final String copy = downloads.first(TASK, false, FILE, ME).copy();

        assertThat(refused(() -> downloads.next(OTHER, FILE, copy, 0)).why())
                .as("another task")
                .isEqualTo(TaskDownloads.Why.COPY_GONE);
        runs.put(OTHER, "c1");
        assertThat(refused(() -> downloads.next(OTHER, FILE, copy, 0)).why())
                .as("another task with no run of its own")
                .isEqualTo(TaskDownloads.Why.COPY_GONE);
        assertThat(refused(() -> downloads.next(TASK, "/workspace/x", copy, 0)).why())
                .as("another path")
                .isEqualTo(TaskDownloads.Why.COPY_GONE);
        runs.put(TASK, "c3");
        assertThat(refused(() -> downloads.next(TASK, FILE, copy, 0)).why())
                .as("a later task of the same name")
                .isEqualTo(TaskDownloads.Why.COPY_GONE);
        runs.put(TASK, "c1");
        assertThat(downloads.next(TASK, FILE, copy, 0).content()).isNotEmpty();
        for (final String made : List.of("../../secret", "", "0".repeat(32))) {
            assertThat(refused(() -> downloads.next(TASK, FILE, made, 0)).why())
                    .as("a name nobody was given: %s", made)
                    .isEqualTo(TaskDownloads.Why.COPY_GONE);
        }
    }

    @Test
    void aPartOutsideTheFileIsRefused() throws Exception {
        task.files.put(FILE, "marker");
        final String copy = downloads.first(TASK, false, FILE, ME).copy();

        assertThat(refused(() -> downloads.next(TASK, FILE, copy, 7)).why())
                .isEqualTo(TaskDownloads.Why.OFFSET);
    }

    @Test
    void aFileAboveTheLimitLeavesNothingBehind() throws Exception {
        task.files.put(FILE, "x".repeat(LIMIT + 1));

        final TaskDownloads.Refused refused = refused(() -> downloads.first(TASK, false, FILE, ME));

        assertThat(refused.why()).isEqualTo(TaskDownloads.Why.TOO_LARGE);
        assertThat(refused.bytes()).isEqualTo(LIMIT + 1);
        assertThat(refused.limit()).isEqualTo(LIMIT);
        assertThat(kept()).isEmpty();
    }

    @Test
    void aFileThatIsNotThereIsToldFromOnePodmanRefuses() {
        assertThat(refused(() -> downloads.first(TASK, false, FILE, ME)).why())
                .isEqualTo(TaskDownloads.Why.NO_SUCH_PATH);
    }

    @Test
    void whatIsNoFileIsNamedByItsKind() {
        runtime.state().archives.put("/workspace", head('5'));
        runtime.state().archives.put("/workspace/pipe", head('6'));

        final TaskDownloads.Refused folder =
                refused(() -> downloads.first(TASK, false, "/workspace", ME));
        final TaskDownloads.Refused pipe =
                refused(() -> downloads.first(TASK, false, "/workspace/pipe", ME));

        assertThat(folder.why()).isEqualTo(TaskDownloads.Why.NOT_A_PLAIN_FILE);
        assertThat(folder.word()).isEqualTo(FileKind.FOLDER);
        assertThat(pipe.word()).isEqualTo(FileKind.PIPE);
    }

    // Harm: podman takes a '*' for any character, and another file comes out as the one asked for.
    @Test
    void anotherFileFoundForANameWithAStarIsNoSuchPath() throws Exception {
        runtime.state().archives.put("/workspace/*", head('0'));

        assertThat(refused(() -> downloads.first(TASK, false, "/workspace/*", ME)).why())
                .isEqualTo(TaskDownloads.Why.NO_SUCH_PATH);
        assertThat(kept()).isEmpty();
        assertThat(record).isEmpty();
    }

    /** An archive with one entry that has no content. */
    private static byte[] head(final char type) {
        final byte[] archive = new byte[512 * 3];
        final String[] texts = {"x", "0000644", "0000000", "0000000", "00000000000", "00000000000"};
        final int[] places = {0, 100, 108, 116, 124, 136};
        for (int n = 0; n < texts.length; n++) {
            put(archive, places[n], texts[n]);
        }
        put(archive, 148, "        ");
        archive[156] = (byte) type;
        put(archive, 257, "ustar");
        put(archive, 263, "00");
        int sum = 0;
        for (int n = 0; n < 512; n++) {
            sum += archive[n] & 0xff;
        }
        put(archive, 148, String.format("%06o", sum));
        archive[154] = 0;
        return archive;
    }

    private static void put(final byte[] archive, final int at, final String text) {
        final byte[] bytes = text.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(bytes, 0, archive, at, bytes.length);
    }

    @Test
    void aRunningTaskWhoseFilesCannotBeReachedIsReadFromInsideOrTheReasonIsTold() throws Exception {
        runtime.state().archivesWhileRunning = false;
        task.files.put(FILE, "marker");
        task.links.add("/workspace/link");

        assertThat(downloads.first(TASK, true, FILE, ME).content())
                .isEqualTo("marker".getBytes(StandardCharsets.UTF_8));
        assertThat(refused(() -> downloads.first(TASK, true, "/workspace/link", ME)))
                .hasMessageContaining("stop the task first");
        task.files.put(FILE, "x".repeat(LIMIT + 1));
        assertThat(refused(() -> downloads.first(TASK, true, FILE, ME)).why())
                .isEqualTo(TaskDownloads.Why.TOO_LARGE);
        assertThat(runtime.state().asked).noneMatch(line -> line.startsWith("archive"));
    }

    @Test
    void aCopyNobodyAsksForGoesAndOneInUseStays() throws Exception {
        task.files.put(FILE, "marker");
        final String asked = downloads.first(TASK, false, FILE, ME).copy();
        final String left = downloads.first(TASK, false, FILE, ME).copy();

        now = now.plus(Duration.ofMinutes(9));
        downloads.next(TASK, FILE, asked, 0);
        now = now.plus(Duration.ofMinutes(2));
        downloads.sweep();

        assertThat(refused(() -> downloads.next(TASK, FILE, left, 0)).why())
                .isEqualTo(TaskDownloads.Why.COPY_GONE);
        assertThat(downloads.next(TASK, FILE, asked, 0).content()).isNotEmpty();
        downloads.clear();
        assertThat(kept()).as("after a new start of the daemon").isEmpty();
    }

    @Test
    void anotherAccountReadsNoCopy() throws Exception {
        task.files.put(FILE, "marker");
        downloads.first(TASK, false, FILE, ME);

        assertThat(
                        PosixFilePermissions.toString(
                                Files.getPosixFilePermissions(dir.resolve("state/take-outs"))))
                .isEqualTo("rwx------");
        for (final Path each : kept()) {
            assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(each)))
                    .as(each.toString())
                    .isEqualTo("rw-------");
        }
    }

    @Test
    void partsAskedForAtOnceEachGiveTheirOwnBytes() throws Exception {
        final String content = large();
        task.files.put(FILE, content);
        final String copy = downloads.first(TASK, false, FILE, ME).copy();

        final List<Callable<Boolean>> calls = new ArrayList<>();
        for (int n = 0; n < 40; n++) {
            final int offset = n * 1000;
            calls.add(
                    () ->
                            new String(
                                            downloads.next(TASK, FILE, copy, offset).content(),
                                            StandardCharsets.UTF_8)
                                    .equals(
                                            content.substring(
                                                    offset,
                                                    Math.min(
                                                            content.length(),
                                                            offset + TaskDownloads.PART))));
        }
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            for (final Future<Boolean> each : pool.invokeAll(calls)) {
                assertThat(each.get()).isTrue();
            }
        }
    }

    @Test
    void aFolderThatIsNotReadIsToldAndNeverShownEmpty() {
        final Command command = Command.of("podman", "unshare");
        runtime.state().beside =
                question ->
                        new CommandResult(
                                command,
                                0,
                                "{\"refused\":\"NO_ACCESS\",\"entries\":[],\"after\":null}",
                                "");
        final TaskDownloads.Refused closed =
                refused(() -> downloads.folder(TASK, "/proc", false, null));
        assertThat(closed.why()).isEqualTo(TaskDownloads.Why.FOLDER);
        assertThat(closed.word()).isEqualTo(FolderReason.NO_ACCESS);

        runtime.state().beside =
                question -> new CommandResult(command, 1, "", "it holds more than \u001b[2J");
        assertThat(refused(() -> downloads.folder(TASK, "/x", false, null)))
                .hasMessage("the folder cannot be read: it holds more than \uFFFD[2J");
    }
}
