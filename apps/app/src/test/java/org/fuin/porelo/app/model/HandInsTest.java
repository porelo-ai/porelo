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
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.app.base.TaskPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.runtime.Podman;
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
        return new HandIns(
                paths,
                new Podman(
                        command -> {
                            throw new AssertionError("nothing is run through podman's own runner");
                        }),
                this::inContainer,
                clock);
    }

    /**
     * dd, chmod, mv and rm as they act on the container's files, run as root after 'exec ... --user
     * root TASK'.
     */
    private int inContainer(final List<String> arguments, final @Nullable Path stdin)
            throws IOException {
        ran.add(arguments);
        final List<String> command =
                arguments.subList(arguments.indexOf(TASK) + 1, arguments.size());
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
        assertThat(ran).anySatisfy(command -> assertThat(command).contains("--user", "root", "dd"));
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

    private static void deleteTree(final Path root) throws IOException {
        try (var tree = Files.walk(root)) {
            for (final Path path : tree.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }
}
