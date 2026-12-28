package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.fuin.porelo.app.TaskIdentityFixture;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.kernel.TaskPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.wire.Sidecar;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HandInsTest {

    @Test
    void aTaskWithARescueSuffixCannotBorrowAnotherTasksHandIns() throws IOException {
        // An empty delivery record does not prove a different task owns this push.
        TaskIdentityFixture.record(
                paths.paths(),
                "porelo-demo_shell-1-rescued",
                "demo",
                "shell-1-rescued",
                "b".repeat(64));
        handIns.give(TASK, "h.txt", Files.writeString(dir.resolve("h.txt"), "hi\n"), "alice");
        assertThat(handIns.deliveredForPush("demo", "shell-1-rescued"))
                .as("the exact logical owner has no hand-ins; the other task's stay its own")
                .isEmpty();
    }

    @Test
    void anOverlappingLegacyNameCannotLendAnotherProjectsDeliveries() throws IOException {
        // A review must not attribute another task's delivered files to this push.
        TaskIdentityFixture.record(paths.paths(), TASK, "demo", "shell-1", RUN);
        handIns.give(TASK, "h.txt", Files.writeString(dir.resolve("h.txt"), "hi\n"), "alice");

        assertThat(handIns.deliveredForPush("demo-shell", "1"))
                .as("the actual old name is owned by demo/shell-1")
                .isEmpty();
        assertThat(handIns.deliveredForPush("demo", "shell-1" + GitGate.RESCUED))
                .as("the original owner's rescued work retains its hand-ins")
                .hasSize(1);
    }

    private static final String TASK = "porelo-demo-shell-1";

    private static final String RUN = "0123456789ab";

    @TempDir Path dir;

    /** The container's filesystem, as far as the commands HandIns runs reach it. */
    private Path container;

    private TaskPaths paths;

    private final List<List<String>> ran = new ArrayList<>();

    private Instant now = Instant.parse("2026-10-06T10:00:00Z");

    private HandIns handIns;

    @BeforeEach
    void aRunningTask() throws IOException {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        paths = new PoreloPaths(xdg, dir.resolve("bin")).tasks();
        Files.createDirectories(paths.containerState(TASK));
        Sidecar.recordId(paths.containerState(TASK), RUN);
        TaskIdentityFixture.record(paths.paths(), TASK, "demo", "shell-1", RUN);
        container = dir.resolve("container");
        Files.createDirectories(container.resolve("porelo/files"));
        Files.createDirectories(container.resolve("porelo/.incoming"));
        handIns = handIns();
    }

    private HandIns handIns() {
        final Clock clock =
                new Clock() {
                    @Override
                    public java.time.ZoneId getZone() {
                        return ZoneOffset.UTC;
                    }

                    @Override
                    public Clock withZone(final java.time.ZoneId zone) {
                        return this;
                    }

                    @Override
                    public Instant instant() {
                        return now;
                    }
                };
        return new HandIns(paths, this::inContainer, clock);
    }

    /** dd, chmod, mv and rm as they act on the container's files, each run as its root. */
    private int inContainer(
            final String task, final List<String> command, final @Nullable Path stdin)
            throws IOException {
        final List<String> arguments = new ArrayList<>(List.of(task));
        arguments.addAll(command);
        ran.add(arguments);
        final Runnable first = beforeNext;
        beforeNext = null;
        if (first != null) {
            first.run();
        }
        switch (command.get(0)) {
            case "dd" ->
                    Files.copy(
                            stdin,
                            inside(command.get(1).substring("of=".length())),
                            StandardCopyOption.REPLACE_EXISTING);
            case "chmod" -> {
                // Permissions are root's business in the container; the fake has none to set.
            }
            case "mv" ->
                    Files.move(
                            inside(command.get(2)),
                            inside(command.get(3)),
                            StandardCopyOption.REPLACE_EXISTING);
            case "rm" -> Files.deleteIfExists(inside(command.get(2)));
            default -> throw new AssertionError("unexpected " + command);
        }
        return 0;
    }

    private Path inside(final String path) {
        return container.resolve(path.substring(1));
    }

    private static byte[] bytes(final int size) {
        final byte[] content = new byte[size];
        for (int i = 0; i < size; i++) {
            content[i] = (byte) (i * 31 + 7);
        }
        return content;
    }

    private String sha256(final byte[] content) throws IOException {
        final Path file = Files.write(dir.resolve("content"), content);
        return HandIns.sha256Of(file);
    }

    @Test
    void aSmallFileInOnePartLandsInTheTaskAndIsWrittenDown() throws IOException {
        final byte[] content = "the build log\n".getBytes(StandardCharsets.UTF_8);

        final HandIns.Progress progress =
                handIns.part(
                        TASK, "build.log", content.length, sha256(content), 0, content, "alice");

        assertThat(progress.received()).isEqualTo(content.length);
        assertThat(progress.file()).isNotNull();
        assertThat(container.resolve("porelo/files/build.log")).hasBinaryContent(content);
        assertThat(container.resolve("porelo/.incoming")).isEmptyDirectory();
        assertThat(handIns.summary(TASK).files())
                .singleElement()
                .satisfies(
                        file -> {
                            assertThat(file.name()).isEqualTo("build.log");
                            assertThat(file.bytes()).isEqualTo(content.length);
                            assertThat(file.by()).isEqualTo("alice");
                            assertThat(file.run()).isEqualTo(RUN);
                            assertThat(file.at()).isEqualTo("2026-10-06T10:00:00Z");
                        });
        assertThat(handIns.record(TASK))
                .extracting(HandIns.Entry::event)
                .containsExactly(HandIns.GIVEN);
    }

    @Test
    void aFileInPartsAppearsOnlyWhenTheLastPartHasArrived() throws IOException {
        final byte[] content = bytes(10_000);
        final String sha = sha256(content);

        final HandIns.Progress first =
                handIns.part(
                        TASK,
                        "big.bin",
                        content.length,
                        sha,
                        0,
                        Arrays.copyOfRange(content, 0, 4_000),
                        "alice");

        assertThat(first.received()).isEqualTo(4_000);
        assertThat(first.file()).isNull();
        assertThat(container.resolve("porelo/files/big.bin")).doesNotExist();
        assertThat(ran).as("nothing reaches the task before it is complete").isEmpty();

        handIns.part(
                TASK,
                "big.bin",
                content.length,
                sha,
                4_000,
                Arrays.copyOfRange(content, 4_000, 9_000),
                "alice");
        final HandIns.Progress last =
                handIns.part(
                        TASK,
                        "big.bin",
                        content.length,
                        sha,
                        9_000,
                        Arrays.copyOfRange(content, 9_000, 10_000),
                        "alice");

        assertThat(last.file()).isNotNull();
        assertThat(container.resolve("porelo/files/big.bin")).hasBinaryContent(content);
    }

    @Test
    void aPartOutOfOrderSaysWhereToGoOn() throws IOException {
        final byte[] content = bytes(1_000);
        final String sha = sha256(content);
        handIns.part(
                TASK,
                "x.bin",
                content.length,
                sha,
                0,
                Arrays.copyOfRange(content, 0, 300),
                "alice");

        assertThatThrownBy(
                        () ->
                                handIns.part(
                                        TASK,
                                        "x.bin",
                                        content.length,
                                        sha,
                                        600,
                                        Arrays.copyOfRange(content, 600, 1_000),
                                        "alice"))
                .isInstanceOfSatisfying(
                        HandIns.Refused.class,
                        refused -> {
                            assertThat(refused.error()).isEqualTo("PartOutOfOrder");
                            assertThat(refused.parameters())
                                    .containsEntry("received", 300L)
                                    .containsEntry("name", "x.bin");
                        });

        // Resumed where it said, it completes.
        assertThat(
                        handIns.part(
                                        TASK,
                                        "x.bin",
                                        content.length,
                                        sha,
                                        300,
                                        Arrays.copyOfRange(content, 300, 1_000),
                                        "alice")
                                .file())
                .isNotNull();
    }

    @Test
    void aFirstPartThatDoesNotStartAtZeroIsOutOfOrderToo() {
        assertThatThrownBy(
                        () ->
                                handIns.part(
                                        TASK, "x.bin", 10, "0".repeat(64), 5, new byte[5], "alice"))
                .isInstanceOfSatisfying(
                        HandIns.Refused.class,
                        refused -> {
                            assertThat(refused.error()).isEqualTo("PartOutOfOrder");
                            assertThat(refused.parameters()).containsEntry("received", 0L);
                        });
    }

    @Test
    void aSecondFileOfTheSameNameWhileOneIsInFlightIsRefused() throws IOException {
        final byte[] content = bytes(1_000);
        handIns.part(
                TASK,
                "x.bin",
                content.length,
                sha256(content),
                0,
                Arrays.copyOfRange(content, 0, 100),
                "alice");

        final byte[] other = bytes(2_000);
        final String otherSha = sha256(other);
        assertThatThrownBy(
                        () ->
                                handIns.part(
                                        TASK,
                                        "x.bin",
                                        other.length,
                                        otherSha,
                                        0,
                                        Arrays.copyOfRange(other, 0, 100),
                                        "someone"))
                .isInstanceOfSatisfying(
                        HandIns.Refused.class,
                        refused -> {
                            assertThat(refused.error()).isEqualTo("HandInInProgress");
                            assertThat(refused.parameters())
                                    .containsEntry("received", 100L)
                                    .containsEntry("bytes", 1_000L);
                        });
    }

    @Test
    void aHandInNobodyContinuesIsDroppedAfterTenMinutes() throws IOException {
        final byte[] content = bytes(1_000);
        handIns.part(
                TASK,
                "x.bin",
                content.length,
                sha256(content),
                0,
                Arrays.copyOfRange(content, 0, 100),
                "alice");
        try (var parts =
                Files.list(paths.containerState(TASK).resolveSibling("hand-in").resolve(TASK))) {
            for (final Path part : parts.toList()) {
                Files.setLastModifiedTime(part, java.nio.file.attribute.FileTime.from(now));
            }
        }
        now = now.plus(Duration.ofMinutes(11));

        final byte[] other = bytes(2_000);
        assertThat(
                        handIns.part(
                                        TASK,
                                        "x.bin",
                                        other.length,
                                        sha256(other),
                                        0,
                                        other,
                                        "someone")
                                .file())
                .as("the abandoned one is gone, so a new one starts")
                .isNotNull();
        assertThat(container.resolve("porelo/files/x.bin")).hasBinaryContent(other);
    }

    @Test
    void aFileOverTheLimitIsRefusedBeforeAnyByteIsKept() throws IOException {
        Files.writeString(paths.containerState(TASK).resolve(HandIns.LIMIT_FILE), "1000");

        assertThatThrownBy(
                        () ->
                                handIns.part(
                                        TASK,
                                        "big.bin",
                                        1_001,
                                        "0".repeat(64),
                                        0,
                                        new byte[10],
                                        "alice"))
                .isInstanceOfSatisfying(
                        HandIns.Refused.class,
                        refused -> {
                            assertThat(refused.error()).isEqualTo("FileTooLarge");
                            assertThat(refused.parameters())
                                    .containsEntry("bytes", 1_001L)
                                    .containsEntry("limit", 1_000L);
                        });
        assertThat(paths.containerState(TASK).resolveSibling("hand-in")).doesNotExist();
        assertThat(handIns.summary(TASK).limit()).isEqualTo(1_000L);
    }

    @Test
    void theLimitIsTheDefaultWhereTheTaskRecordsNone() {
        assertThat(handIns.summary(TASK).limit()).isEqualTo(64L * 1024 * 1024);
    }

    @Test
    void contentThatDoesNotHashToWhatWasSaidIsNotPlaced() throws IOException {
        final byte[] content = bytes(500);

        assertThatThrownBy(
                        () ->
                                handIns.part(
                                        TASK,
                                        "x.bin",
                                        content.length,
                                        "0".repeat(64),
                                        0,
                                        content,
                                        "alice"))
                .isInstanceOfSatisfying(
                        HandIns.Refused.class,
                        refused -> {
                            assertThat(refused.error()).isEqualTo("FileDiffers");
                            assertThat(refused.parameters())
                                    .containsEntry("expected", "0".repeat(64));
                        });
        assertThat(container.resolve("porelo/files/x.bin")).doesNotExist();
        assertThat(handIns.record(TASK)).isEmpty();
    }

    @Test
    void aNameThatIsNotAPlainFileNameIsRefused() {
        for (final String name :
                List.of("", "../etc/passwd", "a/b", ".hidden", "line\nbreak", "x".repeat(256))) {
            assertThatThrownBy(() -> HandIns.checkName(name))
                    .as("'%s'", name)
                    .isInstanceOfSatisfying(
                            HandIns.Refused.class,
                            refused -> assertThat(refused.error()).isEqualTo("FileNameRefused"));
        }
        HandIns.checkName("spec v2 (final).pdf");
    }

    @Test
    void aSecondFileOfTheSameNameReplacesTheFirstAndIsTakenBackOnce() throws IOException {
        final byte[] first = "one".getBytes(StandardCharsets.UTF_8);
        final byte[] second = "two".getBytes(StandardCharsets.UTF_8);
        handIns.part(TASK, "spec.txt", first.length, sha256(first), 0, first, "alice");
        handIns.part(TASK, "spec.txt", second.length, sha256(second), 0, second, "alice");

        assertThat(container.resolve("porelo/files/spec.txt")).hasBinaryContent(second);
        assertThat(handIns.summary(TASK).files())
                .singleElement()
                .satisfies(file -> assertThat(file.sha256()).isEqualTo(sha256(second)));

        handIns.takeBack(TASK, "spec.txt", "alice");

        assertThat(container.resolve("porelo/files/spec.txt")).doesNotExist();
        assertThat(handIns.summary(TASK).files()).isEmpty();
        assertThat(handIns.record(TASK))
                .extracting(HandIns.Entry::event)
                .containsExactly(HandIns.GIVEN, HandIns.REPLACED, HandIns.TAKEN_BACK);
        assertThatThrownBy(() -> handIns.takeBack(TASK, "spec.txt", "alice"))
                .isInstanceOfSatisfying(
                        HandIns.Refused.class,
                        refused -> assertThat(refused.error()).isEqualTo("NoSuchFile"));
    }

    @Test
    void theRecordOutlivesTheTaskAndTellsTwoRunsOfOneNameApart() throws IOException {
        final byte[] content = "x".getBytes(StandardCharsets.UTF_8);
        handIns.part(TASK, "a.txt", content.length, sha256(content), 0, content, "alice");

        // The task is removed: its runtime state goes. A later task gets the same name and a new
        // container.
        deleteTree(paths.containerState(TASK));
        Files.createDirectories(paths.containerState(TASK));
        Sidecar.recordId(paths.containerState(TASK), "ba9876543210");

        assertThat(handIns.summary(TASK).files()).as("the new run was handed nothing").isEmpty();
        assertThat(handIns.record(TASK))
                .singleElement()
                .satisfies(entry -> assertThat(entry.file().run()).isEqualTo(RUN));
        assertThat(
                        Files.readString(
                                paths.paths()
                                        .xdg()
                                        .state()
                                        .resolve("hand-ins")
                                        .resolve(TASK + ".jsonl")))
                .as("the record names the file, never its content")
                .doesNotContain("\"x\"")
                .contains("\"name\":\"a.txt\"");
    }

    @Test
    void aWholeFileFromThisMachineIsPlacedTheSameWay() throws IOException {
        final Path source = Files.write(dir.resolve("screenshot.png"), bytes(3_000));

        final HandIns.HandedFile file = handIns.give(TASK, "screenshot.png", source, "alice");

        assertThat(container.resolve("porelo/files/screenshot.png")).hasSameBinaryContentAs(source);
        assertThat(file.sha256()).isEqualTo(HandIns.sha256Of(source));
        assertThat(ran).anySatisfy(command -> assertThat(command).startsWith(TASK, "dd"));
    }

    @Test
    void aHandedInFileIsDeliveredUnderTheIdsGitGivesItsContent() throws IOException {
        // A review finds the file in a push by these, in whichever object format the mirror has.
        final Path source = Files.writeString(dir.resolve("h.txt"), "hi\n");
        handIns.give(TASK, "h.txt", source, "alice");

        assertThat(handIns.delivered(TASK))
                .as("one delivery, with both formats' ids")
                .singleElement()
                .satisfies(
                        delivered -> {
                            assertThat(delivered.file().name()).isEqualTo("h.txt");
                            assertThat(delivered.file().by()).isEqualTo("alice");
                            assertThat(delivered.blobs())
                                    .containsEntry(
                                            "sha1", "45b983be36b73c0788dc9cbcb76cbb80fc7bb057")
                                    .containsEntry(
                                            "sha256",
                                            "96c18f0297e38d01f4b2dacddea4259aea6b2961eb0822bd2c0c3f6029030045");
                        });
    }

    @Test
    void aLineOfTheRecordThatDoesNotReadLeavesTheOthersDelivered() throws IOException {
        handIns.give(TASK, "h.txt", Files.writeString(dir.resolve("h.txt"), "hi\n"), "alice");
        Files.writeString(recordFile(), "{\"event\":\"giv\n", StandardOpenOption.APPEND);

        assertThat(handIns.delivered(TASK))
                .as("the delivery before the broken line")
                .singleElement()
                .satisfies(delivered -> assertThat(delivered.file().name()).isEqualTo("h.txt"));
    }

    @Test
    void anEmptyFileNamesNoDelivery() throws IOException {
        // Its content is in every push that holds an empty file.
        handIns.give(
                TASK, "empty.log", Files.write(dir.resolve("empty.log"), new byte[0]), "alice");

        assertThat(handIns.delivered(TASK)).as("nothing to match by").isEmpty();
    }

    @Test
    void aRescuedPushTakesTheDeliveriesOfItsTask() throws IOException {
        handIns.give(TASK, "h.txt", Files.writeString(dir.resolve("h.txt"), "hi\n"), "alice");
        // TASK is the container of push "shell-1" in project "demo".
        final String project = "demo";
        final String push = "shell-1";

        assertThat(handIns.deliveredForPush(project, push + GitGate.RESCUED))
                .as("what the task never handed back came from the same task")
                .hasSize(1);
        assertThat(handIns.deliveredForPush(project, push)).as("its own push").hasSize(1);
    }

    @Test
    void aFileThatDoesNotHoldTheBytesItSaidGetsNoBlobId() throws IOException {
        final Path file = Files.writeString(dir.resolve("h.txt"), "hi\n");

        assertThat(HandIns.digestsOf(file, 3).blobs())
                .as("the ids of the bytes read")
                .containsEntry("sha1", "45b983be36b73c0788dc9cbcb76cbb80fc7bb057");
        assertThat(HandIns.digestsOf(file, 2).blobs())
                .as("git's id counts the bytes first: a file that changed while read has none")
                .isEmpty();
        assertThat(HandIns.digestsOf(file, 2).sha256())
                .as("its own hash is of what was read")
                .isEqualTo(HandIns.sha256Of(file));
    }

    private Path recordFile() {
        return paths.paths().xdg().state().resolve("hand-ins").resolve(TASK + ".jsonl");
    }

    @Test
    void aFileTakenBackIsNoLongerDelivered() throws IOException {
        final Path source = Files.writeString(dir.resolve("h.txt"), "hi\n");
        handIns.give(TASK, "h.txt", source, "alice");
        handIns.takeBack(TASK, "h.txt", "alice");

        assertThat(handIns.delivered(TASK))
                .as("what it held may still be in a push: it was delivered all the same")
                .hasSize(1);
    }

    // Harm: a removal deletes files outside the runtime directory through a planted link.
    @Test
    void droppingTheWaitingPartsFollowsNoLink() throws IOException {
        final Path elsewhere = Files.createDirectory(dir.resolve("elsewhere"));
        final Path kept =
                Files.writeString(
                        Files.createDirectory(elsewhere.resolve(TASK)).resolve("kept.txt"), "kept");
        final Path folders = paths.containerState(TASK).resolveSibling("hand-in");
        Files.createDirectories(folders);
        final Path link = Files.createSymbolicLink(folders.resolve(TASK), elsewhere.resolve(TASK));

        handIns.dropParts(TASK);

        assertThat(Files.isSymbolicLink(link)).as("the link itself").isFalse();
        assertThat(kept).as("what the link points to").hasContent("kept");

        Files.delete(folders);
        Files.createSymbolicLink(folders, elsewhere);

        handIns.dropParts(TASK);

        assertThat(kept).as("what is below a linked parent").hasContent("kept");
    }

    private static void deleteTree(final Path root) throws IOException {
        try (var tree = Files.walk(root)) {
            for (final Path path : tree.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }

    // ------------------------------------------------------------- what a task's porelo-mcp
    // fetched

    private static final String FROM = "https://files.example/files/7/spec.txt";

    /** Runs before the container's next command, once. */
    private @Nullable Runnable beforeNext;

    private HandIns.Progress fetched(final String name, final byte[] content, final String from)
            throws IOException {
        return handIns.fetchedPart(
                TASK, name, content.length, sha256(content), 0, content, "alice", from);
    }

    private HandIns.Progress fetchedHalf(final String name, final byte[] content)
            throws IOException {
        return handIns.fetchedPart(
                TASK,
                name,
                content.length,
                sha256(content),
                0,
                Arrays.copyOf(content, content.length / 2),
                "alice",
                FROM);
    }

    private static void refused(
            final org.assertj.core.api.ThrowableAssert.ThrowingCallable call, final String error) {
        assertThatThrownBy(call)
                .isInstanceOfSatisfying(
                        HandIns.Refused.class,
                        refused -> assertThat(refused.error()).isEqualTo(error));
    }

    private static byte[] text(final String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void anAddressThatIsNoPlainHttpsOneIsRefusedAndNothingIsKept() {
        // Harm: a credential in an address is written down and shown, or a control character
        // reaches a terminal.
        for (final String from :
                List.of(
                        "",
                        "http://files.example/a",
                        "file:///etc/passwd",
                        "https:///a",
                        "https://user@files.example/a",
                        "https://user:word@files.example/a",
                        "https://@files.example/a",
                        "https://files.example/a?token=x",
                        "https://files.example/a?",
                        "https://files.example/a#part",
                        "https://files.example/a#",
                        "https://files.example/\u001b[2J",
                        "https://files.example/a b",
                        "https://files.example/\u202e",
                        "https://files.example/" + "a".repeat(2048))) {
            assertThatThrownBy(() -> fetched("spec.txt", text("x"), from))
                    .as("'%s'", from)
                    .isInstanceOfSatisfying(
                            HandIns.Refused.class,
                            refused -> {
                                assertThat(refused.error()).isEqualTo("InvalidParameter");
                                assertThat(refused.parameters()).containsEntry("parameter", "from");
                            });
        }
        assertThat(ran).as("nothing reached the task").isEmpty();
        assertThat(paths.containerState(TASK).resolveSibling("hand-in")).doesNotExist();
    }

    @Test
    void aFetchedNameThatShowsAsAnotherIsRefusedAndAPersonsStaysTheirs() throws IOException {
        // Harm: a stranger's file reads as another one in a listing, or half a surrogate pair,
        // which a command's argument turns into '?', takes the place of the person's '?.txt'.
        for (final String name :
                List.of("a\u202etxt.exe", "a\u200b.txt", "a\u2028b", "a\u2029b", "\ud800.txt")) {
            assertThatThrownBy(() -> fetched(name, text("x"), FROM))
                    .isInstanceOfSatisfying(
                            HandIns.Refused.class,
                            refused -> {
                                assertThat(refused.error()).isEqualTo("InvalidParameter");
                                assertThat(refused.parameters()).containsEntry("parameter", "name");
                            });
        }
        refused(() -> fetched("../escape", text("x"), FROM), "FileNameRefused");
        assertThat(ran).as("nothing reached the task").isEmpty();

        final byte[] theirs = text("y");
        assertThat(
                        handIns.part(
                                        TASK,
                                        "a\u200b.txt",
                                        theirs.length,
                                        sha256(theirs),
                                        0,
                                        theirs,
                                        "alice")
                                .file())
                .as("the rules for a person's names are as they were")
                .isNotNull();
    }

    @Test
    void aFetchedFileIsWrittenDownWithItsAddressAndAPersonsWithNone() throws IOException {
        // Harm: a stranger's file is taken for the person's, or a person's for one from "null".
        final HandIns.HandedFile file = fetched("spec.txt", text("one"), FROM).file();
        handIns.give(TASK, "own.txt", Files.writeString(dir.resolve("own.txt"), "mine"), "alice");

        assertThat(file.from()).isEqualTo(FROM);
        assertThat(handIns.record(TASK))
                .extracting(entry -> entry.file().from())
                .containsExactly(FROM, null);
        assertThat(handIns.delivered(TASK))
                .extracting(delivered -> delivered.file().from())
                .containsExactly(FROM, null);
        assertThat(handIns.record(TASK).get(1).file().asMap()).doesNotContainKey("from");
        assertThat(handIns.takeBack(TASK, "spec.txt", "alice").from())
                .as("taken back, it is still the fetched one")
                .isEqualTo(FROM);
    }

    @Test
    void aFetchedFileReplacesOnlyAFetchedOne() throws IOException {
        // Harm: a stranger's file takes the place of one the agent trusts.
        final Path theirs = Files.writeString(dir.resolve("theirs"), "theirs");
        handIns.give(TASK, "spec.txt", theirs, "alice");
        handIns.give(TASK, "build-1.txt", theirs, HandIns.PORELO);
        for (final String name : List.of("spec.txt", "build-1.txt")) {
            refused(() -> fetched(name, text("strange"), FROM), "FileNameRefused");
            refused(() -> fetchedHalf(name, text("strange")), "FileNameRefused");
            assertThat(inside("/porelo/files/" + name)).hasContent("theirs");
        }

        fetched("notes.txt", text("first"), FROM);
        fetched("notes.txt", text("second"), FROM);
        assertThat(inside("/porelo/files/notes.txt")).hasContent("second");

        handIns.takeBack(TASK, "spec.txt", "alice");
        assertThat(fetched("spec.txt", text("strange"), FROM).file())
                .as("the name is free once it was taken back")
                .isNotNull();
        handIns.give(TASK, "spec.txt", theirs, "alice");
        assertThat(inside("/porelo/files/spec.txt"))
                .as("a person's replaces a fetched one")
                .hasContent("theirs");
    }

    @Test
    void aFileAPersonHandsInWhileAFetchedOneIsOnItsWayKeepsTheName() throws IOException {
        // Harm: asked at the first part alone, the last one replaces what came meanwhile.
        final byte[] content = text("strange");
        fetchedHalf("spec.txt", content);
        final byte[] theirs = text("theirs");
        assertThat(
                        handIns.part(
                                        TASK,
                                        "spec.txt",
                                        theirs.length,
                                        sha256(theirs),
                                        0,
                                        theirs,
                                        "alice")
                                .file())
                .as("a person's is held back by no fetched one")
                .isNotNull();

        final int half = content.length / 2;
        refused(
                () ->
                        handIns.fetchedPart(
                                TASK,
                                "spec.txt",
                                content.length,
                                sha256(content),
                                half,
                                Arrays.copyOfRange(content, half, content.length),
                                "alice",
                                FROM),
                "FileNameRefused");
        assertThat(inside("/porelo/files/spec.txt")).hasContent("theirs");
        assertThat(fetched("other.txt", text("x"), FROM).file())
                .as("the refused one no longer waits")
                .isNotNull();
    }

    @Test
    void aRecordThatDoesNotReadLetsNoFetchedFileIn() throws IOException {
        // Harm: the line that does not read is the person's, and their file is replaced.
        fetched("spec.txt", text("one"), FROM);
        final String sound = Files.readString(recordFile());
        for (final String broken :
                List.of(
                        "{\"event\":\"giv\n",
                        "[]\n",
                        "{\"event\":\"given\",\"name\":\"spec.txt\"}\n")) {
            Files.writeString(recordFile(), sound + broken);
            refused(() -> fetched("spec.txt", text("two"), FROM), "FileNameRefused");
        }
        assertThat(inside("/porelo/files/spec.txt")).hasContent("one");
        assertThat(
                        handIns.give(
                                TASK,
                                "spec.txt",
                                Files.writeString(dir.resolve("s"), "theirs"),
                                "alice"))
                .as("a person's hand-in is not held up by it")
                .isNotNull();
    }

    @Test
    void oneFetchedFileIsOnItsWayAtATimeAndAPersonsAreNotCounted() throws IOException {
        // Harm: parts nobody finishes, each under a new name, fill the runtime directory.
        fetchedHalf("one.txt", bytes(100));

        for (final String name : List.of("two.txt", "one.txt")) {
            assertThatThrownBy(() -> fetchedHalf(name, bytes(60)))
                    .isInstanceOfSatisfying(
                            HandIns.Refused.class,
                            refused -> {
                                assertThat(refused.error()).isEqualTo("HandInInProgress");
                                assertThat(refused.parameters())
                                        .containsEntry("name", "one.txt")
                                        .containsEntry("received", 50L)
                                        .containsEntry("bytes", 100L);
                            });
        }
        final String sha = sha256(bytes(100));
        refused(
                () ->
                        handIns.fetchedPart(
                                TASK,
                                "one.txt",
                                100,
                                sha,
                                50,
                                Arrays.copyOfRange(bytes(100), 50, 100),
                                "alice",
                                FROM + ".other"),
                "HandInInProgress");
        for (final String name : List.of("one.txt", "two.txt", "three.txt")) {
            assertThat(
                            handIns.part(
                                            TASK,
                                            name,
                                            100,
                                            sha,
                                            0,
                                            Arrays.copyOf(bytes(100), 50),
                                            "alice")
                                    .received())
                    .as("a person's " + name + " starts at its own beginning")
                    .isEqualTo(50);
        }

        now = Instant.now().plus(Duration.ofMinutes(11));
        assertThat(fetched("two.txt", bytes(60), FROM).file())
                .as("one nobody continues is dropped")
                .isNotNull();
    }

    @Test
    void halfOfAnUnfinishedFileACrashLeftHoldsNoLaterOneBack() throws IOException {
        // Harm: a crash between two deletes ends a task's fetched files for good.
        final Path slot =
                paths.containerState(TASK)
                        .resolveSibling("hand-in")
                        .resolve(TASK)
                        .resolve("fetched");
        for (final String gone : List.of("fetched.part", "fetched.json")) {
            fetchedHalf("old.txt", bytes(100));
            Files.delete(slot.resolve(gone));

            assertThat(fetched("next.txt", bytes(60), FROM).file())
                    .as("without " + gone)
                    .isNotNull();
        }
    }

    @Test
    void aFetchedFileOverTheTasksLimitIsRefused() throws IOException {
        // Harm: a task fills the host's runtime directory through its own endpoint.
        Files.writeString(paths.containerState(TASK).resolve(HandIns.LIMIT_FILE), "10");

        refused(() -> fetched("big.bin", bytes(11), FROM), "FileTooLarge");
        assertThat(paths.containerState(TASK).resolveSibling("hand-in")).doesNotExist();
    }

    @Test
    void aFileGivenWhileAFetchedOneIsPlacedIsTheOneThatStays() throws Exception {
        // Harm: given between the check and the placement, the person's file is replaced.
        final Path theirs = Files.writeString(dir.resolve("theirs"), "theirs");
        final java.util.concurrent.atomic.AtomicReference<Exception> failed =
                new java.util.concurrent.atomic.AtomicReference<>();
        final Thread person =
                new Thread(
                        () -> {
                            try {
                                handIns().give(TASK, "spec.txt", theirs, "alice");
                            } catch (final Exception ex) {
                                failed.set(ex);
                            }
                        });
        beforeNext =
                () -> {
                    person.start();
                    // Either it waits for the lock, or, without one, it is through.
                    while (person.getState() != Thread.State.WAITING && person.isAlive()) {
                        Thread.onSpinWait();
                    }
                };

        fetched("spec.txt", text("strange"), FROM);
        person.join(Duration.ofSeconds(30));

        assertThat(failed.get()).isNull();
        assertThat(inside("/porelo/files/spec.txt")).hasContent("theirs");
        assertThat(handIns.summary(TASK).files())
                .singleElement()
                .satisfies(file -> assertThat(file.from()).isNull());
    }

    @Test
    void eachPlacementWritesUnderANameOfItsOwnAndAFailedOneLeavesNothing() throws IOException {
        // Harm: two placements write into one file, and a mix of both is put in place.
        fetched("spec.txt", text("one"), FROM);
        fetched("spec.txt", text("two"), FROM);
        assertThat(ran.stream().filter(command -> command.get(1).equals("dd")).toList())
                .hasSize(2)
                .doesNotHaveDuplicates();

        beforeNext =
                () -> {
                    throw new IllegalStateException("the container is gone");
                };
        assertThatThrownBy(() -> fetched("spec.txt", text("three"), FROM))
                .hasMessageContaining("is gone");
        assertThat(container.resolve("porelo/.incoming")).isEmptyDirectory();
        assertThat(ran.getLast()).contains("rm", "-f");
        assertThat(inside("/porelo/files/spec.txt")).hasContent("two");
    }
}
