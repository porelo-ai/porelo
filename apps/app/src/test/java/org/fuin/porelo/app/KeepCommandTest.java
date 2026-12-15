package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine;

/** Tests for {@link KeepCommand}: the usage records carried off a machine and back onto one. */
class KeepCommandTest {

    private static final String RECORD = "porelo-uc-shell-1.jsonl";

    private static final String LINES = "{\"a\":1}\n{\"a\":2}\n";

    @TempDir private Path dir;

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private Path machine;

    private Path kept;

    @BeforeEach
    void locate() {
        machine = dir.resolve("state/porelo/usage");
        kept = dir.resolve("store/usage");
    }

    private PoreloContext context() {
        return context(dir);
    }

    private PoreloContext context(final Path root) {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> root.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> root.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> root.resolve("run").toString();
                                    default -> null;
                                },
                        root);
        return new PoreloContext(runner, new PoreloPaths(xdg, root.resolve("bin")), arguments -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    private int execute(String... args) {
        return execute(context(), args);
    }

    private int execute(final PoreloContext context, final String... args) {
        final CommandLine cmd = PoreloCli.commandLine(context);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));
        return cmd.execute(args);
    }

    private static void write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    private static String read(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8);
    }

    private void taskRuns() throws IOException {
        Sidecar.recordId(createdState("porelo-uc-shell-1"), "111111111111");
        runner.answering("ps", "111111111111\trunning\n");
    }

    private Path createdState(String container) throws IOException {
        return Files.createDirectories(dir.resolve("run/porelo").resolve(container));
    }

    @Test
    void aRecordWhoseLastLineIsHalfWrittenIsKeptWithoutThatLine() throws IOException {
        // A broker may be appending: half a line in the copy would stop being a prefix of the
        // record it becomes, and the next restore would refuse the task's whole history.
        write(machine.resolve(RECORD), LINES + "{\"a\":");

        assertThat(execute("keep", dir.resolve("store").toString())).as(err.toString()).isZero();

        assertThat(read(kept.resolve(RECORD))).as("the complete lines").isEqualTo(LINES);
        assertThat(read(machine.resolve(RECORD)))
                .as("the machine's own record")
                .isEqualTo(LINES + "{\"a\":");
    }

    @Test
    void aKeptCopyIsReadableByTheAccountAlone() throws IOException {
        // A record names the models and tools of a person's work.
        write(machine.resolve(RECORD), LINES);

        assertThat(execute("keep", dir.resolve("store").toString())).as(err.toString()).isZero();

        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(kept)))
                .as("the directory")
                .isEqualTo("rwx------");
        assertThat(
                        PosixFilePermissions.toString(
                                Files.getPosixFilePermissions(kept.resolve(RECORD))))
                .as("the record")
                .isEqualTo("rw-------");
    }

    @Test
    void aRecordWithNoCompleteLineLeavesNothingInTheDirectory() throws IOException {
        write(machine.resolve(RECORD), "{\"a\":");

        assertThat(execute("keep", dir.resolve("store").toString())).as(err.toString()).isZero();

        assertThat(kept.resolve(RECORD)).as("half a line is no record").doesNotExist();
    }

    @Test
    void aKeptCopyLongerThanTheMachinesIsLeftAsItIs() throws IOException {
        // A machine rebuilt and not yet restored must not shorten the history kept for it.
        write(machine.resolve(RECORD), "{\"a\":1}\n");
        write(kept.resolve(RECORD), LINES);

        assertThat(execute("keep", dir.resolve("store").toString())).as(err.toString()).isZero();

        assertThat(read(kept.resolve(RECORD))).isEqualTo(LINES);
    }

    @Test
    void aKeptCopyTheMachineHasGrownPastIsReplaced() throws IOException {
        write(machine.resolve(RECORD), LINES);
        write(kept.resolve(RECORD), "{\"a\":1}\n");

        assertThat(execute("keep", dir.resolve("store").toString())).as(err.toString()).isZero();

        assertThat(read(kept.resolve(RECORD))).isEqualTo(LINES);
    }

    @Test
    void aKeptCopyThatDivergesIsNamedAndBothStay() throws IOException {
        // Either way a copy would lose lines nothing else holds.
        write(machine.resolve(RECORD), "{\"b\":1}\n{\"b\":2}\n");
        write(kept.resolve(RECORD), "{\"a\":1}\n");

        assertThat(execute("keep", dir.resolve("store").toString())).isEqualTo(70);

        assertThat(read(kept.resolve(RECORD))).as("kept").isEqualTo("{\"a\":1}\n");
        assertThat(read(machine.resolve(RECORD))).as("machine").isEqualTo("{\"b\":1}\n{\"b\":2}\n");
        assertThat(err.toString()).as("named").contains(RECORD);
    }

    @Test
    void onlyTheRecordsAreCopied() throws IOException {
        // The copy goes to a project's store: nothing of a vault or a task's state may go along.
        write(machine.resolve(RECORD), LINES);
        write(dir.resolve("state/porelo/vault.kdbx"), "held");
        write(dir.resolve("state/porelo/tasks/one/task.json"), "held");
        write(machine.resolve("notes.txt"), "held");

        assertThat(execute("keep", dir.resolve("store").toString())).as(err.toString()).isZero();

        try (var copied = Files.walk(dir.resolve("store"))) {
            assertThat(
                            copied.filter(Files::isRegularFile)
                                    .map(Path::getFileName)
                                    .map(Path::toString))
                    .containsExactly(RECORD);
        }
    }

    @Test
    void aLinkAmongTheRecordsIsNotFollowedOffTheMachine() throws IOException {
        // Whoever can leave a link there would have the file it points at copied to the store.
        final Path secret = dir.resolve("secret");
        write(secret, "held\n");
        Files.createDirectories(machine);
        Files.createSymbolicLink(machine.resolve(RECORD), secret);

        assertThat(execute("keep", dir.resolve("store").toString())).isEqualTo(70);

        assertThat(kept.resolve(RECORD)).as("the link's target").doesNotExist();
        assertThat(err.toString()).as("named").contains(RECORD);
    }

    @Test
    void aDirectoryThatCannotBeWrittenIsNamed() throws IOException {
        write(machine.resolve(RECORD), LINES);
        write(kept, "a file where the directory goes");

        assertThat(execute("keep", dir.resolve("store").toString())).isEqualTo(70);

        assertThat(err.toString()).as("named").contains(kept.toString());
    }

    @Test
    void aMachineWithoutRecordsKeepsNothingAndSucceeds() {
        assertThat(execute("keep", dir.resolve("store").toString())).as(err.toString()).isZero();

        assertThat(out.toString()).contains("0 records");
    }

    @Test
    void whatWasKeptIsRestoredByteForByteOnAFreshAccount() throws IOException {
        write(machine.resolve(RECORD), LINES + "{\"a\":");
        write(machine.resolve("porelo-uc-shell-1.removed-1.jsonl"), "{\"c\":1}\n");
        assertThat(execute("keep", dir.resolve("store").toString())).as(err.toString()).isZero();
        Files.delete(machine.resolve(RECORD));
        Files.delete(machine.resolve("porelo-uc-shell-1.removed-1.jsonl"));
        Files.delete(machine);
        runner.answering("ps", "");

        assertThat(execute("keep", "--restore", dir.resolve("store").toString()))
                .as(err.toString())
                .isZero();

        assertThat(read(machine.resolve(RECORD))).as("a live task's").isEqualTo(LINES);
        assertThat(read(machine.resolve("porelo-uc-shell-1.removed-1.jsonl")))
                .as("a removed task's")
                .isEqualTo("{\"c\":1}\n");
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(machine)))
                .as("the directory")
                .isEqualTo("rwx------");
    }

    @Test
    void aRestoreOntoALongerRecordKeepsTheLongerOne() throws IOException {
        write(machine.resolve(RECORD), LINES);
        write(kept.resolve(RECORD), "{\"a\":1}\n");
        runner.answering("ps", "");

        assertThat(execute("keep", "--restore", dir.resolve("store").toString()))
                .as(err.toString())
                .isZero();

        assertThat(read(machine.resolve(RECORD)))
                .as("no restore shortens a record")
                .isEqualTo(LINES);
    }

    @Test
    void aRestoreOverAShorterRecordTakesTheLongerOne() throws IOException {
        write(machine.resolve(RECORD), "{\"a\":1}\n");
        write(kept.resolve(RECORD), LINES);
        runner.answering("ps", "");

        assertThat(execute("keep", "--restore", dir.resolve("store").toString()))
                .as(err.toString())
                .isZero();

        assertThat(read(machine.resolve(RECORD))).isEqualTo(LINES);
    }

    @Test
    void twoRecordsThatDivergeAreRefusedAndBothStayWhileTheOthersAreRestored() throws IOException {
        write(machine.resolve(RECORD), "{\"b\":1}\n");
        write(kept.resolve(RECORD), LINES);
        write(kept.resolve("porelo-uc-other-2.jsonl"), "{\"c\":1}\n");
        runner.answering("ps", "");

        assertThat(execute("keep", "--restore", dir.resolve("store").toString())).isEqualTo(70);

        assertThat(read(machine.resolve(RECORD))).as("machine").isEqualTo("{\"b\":1}\n");
        assertThat(read(kept.resolve(RECORD))).as("kept").isEqualTo(LINES);
        assertThat(read(machine.resolve("porelo-uc-other-2.jsonl")))
                .as("the record that does not diverge")
                .isEqualTo("{\"c\":1}\n");
        assertThat(err.toString()).as("named").contains(RECORD);
    }

    @Test
    void aRestoreWhileATaskRunsIsRefusedAndWritesNothing() throws IOException {
        // A broker may be appending: a record replaced under it loses what it writes next.
        taskRuns();
        write(machine.resolve(RECORD), "{\"a\":1}\n");
        write(kept.resolve(RECORD), LINES);

        assertThat(execute("keep", "--restore", dir.resolve("store").toString())).isEqualTo(69);

        assertThat(read(machine.resolve(RECORD))).isEqualTo("{\"a\":1}\n");
        assertThat(err.toString()).as("what to do").contains("running");
    }

    @Test
    void aRestoreIsRefusedWhenTheRuntimeCannotSayWhatRuns() throws IOException {
        // Not knowing is not the same as nothing running.
        runner.failing("ps", 125, "podman is broken");
        write(kept.resolve(RECORD), LINES);

        assertThat(execute("keep", "--restore", dir.resolve("store").toString())).isEqualTo(69);

        assertThat(machine.resolve(RECORD)).doesNotExist();
    }

    @Test
    void aLinkInTheKeptDirectoryIsNotReadOntoTheMachine() throws IOException {
        final Path secret = dir.resolve("secret");
        write(secret, "held\n");
        Files.createDirectories(kept);
        Files.createSymbolicLink(kept.resolve(RECORD), secret);
        runner.answering("ps", "");

        assertThat(execute("keep", "--restore", dir.resolve("store").toString())).isEqualTo(70);

        assertThat(machine.resolve(RECORD)).doesNotExist();
        assertThat(err.toString()).as("named").contains(RECORD);
    }

    @Test
    void aRestoreFromADirectoryNothingWasKeptInIsNamed() {
        // A mistyped path answered with success would leave a machine without its history unseen.
        runner.answering("ps", "");

        assertThat(execute("keep", "--restore", dir.resolve("nowhere").toString())).isEqualTo(70);

        assertThat(err.toString()).as("named").contains(dir.resolve("nowhere").toString());
        assertThat(err.toString())
                .as("the refusal covers both kinds of kept history")
                .contains("usage", "work");
    }

    @Test
    void aTemporaryFileLeftByAnInterruptedCopyIsNotTakenForARecord() throws IOException {
        write(machine.resolve(RECORD), LINES);
        write(kept.resolve(".keep-1.tmp"), "half");
        write(kept.resolve(".keep-2.jsonl"), "half");
        runner.answering("ps", "");

        assertThat(execute("keep", "--restore", dir.resolve("store").toString()))
                .as(err.toString())
                .isZero();

        assertThat(machine.resolve(".keep-2.jsonl")).doesNotExist();
        assertThat(machine.resolve(".keep-1.tmp")).doesNotExist();
    }

    @Test
    void aHalfLineCountsAsNoRecord() throws IOException {
        write(machine.resolve(RECORD), "{\"a\":");

        assertThat(execute("keep", dir.resolve("store").toString())).as(err.toString()).isZero();

        assertThat(out.toString()).contains("0 records");
    }

    @Test
    void aHalfLineInTheKeptDirectoryIsNotRestored() throws IOException {
        // The next line a broker appends would join it, and that line could no longer be read.
        write(kept.resolve(RECORD), LINES + "{\"a\":");
        runner.answering("ps", "");

        assertThat(execute("keep", "--restore", dir.resolve("store").toString()))
                .as(err.toString())
                .isZero();

        assertThat(read(machine.resolve(RECORD))).isEqualTo(LINES);
    }

    @Test
    void aLinkInPlaceOfTheMachinesDirectoryIsNotFollowed() throws IOException {
        // Whatever lies behind the link would be copied to the store.
        final Path elsewhere = dir.resolve("elsewhere");
        write(elsewhere.resolve(RECORD), LINES);
        Files.createDirectories(machine.getParent());
        Files.createSymbolicLink(machine, elsewhere);

        assertThat(execute("keep", dir.resolve("store").toString())).isEqualTo(70);

        assertThat(kept.resolve(RECORD)).doesNotExist();
        assertThat(err.toString()).as("named").contains(machine.toString());
    }

    @Test
    void aRemovedTasksRecordReplacesTheCopyKeptUnderItsLiveName() throws IOException {
        // Left there, a restore would give the same requests twice under two names.
        write(kept.resolve(RECORD), "{\"a\":1}\n");
        write(machine.resolve("porelo-uc-shell-1.removed-7.jsonl"), LINES);

        assertThat(execute("keep", dir.resolve("store").toString())).as(err.toString()).isZero();

        assertThat(kept.resolve(RECORD)).as("the old name").doesNotExist();
        assertThat(read(kept.resolve("porelo-uc-shell-1.removed-7.jsonl"))).isEqualTo(LINES);
    }

    @Test
    void aNewTaskOfARemovedTasksNameIsKeptToo() throws IOException {
        // A task's name comes back: seen as a divergence, its record would never be kept again.
        write(kept.resolve(RECORD), "{\"a\":1}\n");
        write(machine.resolve("porelo-uc-shell-1.removed-7.jsonl"), LINES);
        write(machine.resolve(RECORD), "{\"new\":1}\n");

        assertThat(execute("keep", dir.resolve("store").toString())).as(err.toString()).isZero();

        assertThat(read(kept.resolve(RECORD))).as("the new task's").isEqualTo("{\"new\":1}\n");
        assertThat(read(kept.resolve("porelo-uc-shell-1.removed-7.jsonl")))
                .as("the removed task's")
                .isEqualTo(LINES);
    }

    @Test
    void aCopyUnderTheLiveNameThatARemovedRecordDoesNotHoldStays() throws IOException {
        // Those lines are nowhere else.
        write(kept.resolve(RECORD), "{\"other\":1}\n");
        write(machine.resolve("porelo-uc-shell-1.removed-7.jsonl"), LINES);

        assertThat(execute("keep", dir.resolve("store").toString())).as(err.toString()).isZero();

        assertThat(read(kept.resolve(RECORD))).isEqualTo("{\"other\":1}\n");
    }

    @Test
    void aLongRecordIsCopiedUpToItsLastCompleteLineThoughThatLiesFarBack() throws IOException {
        // Read backward in pieces: a long half line, or a position taken within one piece, would
        // lose the record's lines.
        final String complete = "{\"a\":1}\n".repeat(30_000);
        write(machine.resolve(RECORD), complete + "x".repeat(200_000));

        assertThat(execute("keep", dir.resolve("store").toString())).as(err.toString()).isZero();

        assertThat(read(kept.resolve(RECORD))).isEqualTo(complete);
    }

    @Test
    void noTemporaryFileStaysWhateverBecameOfARecord() throws IOException {
        write(machine.resolve("same.jsonl"), LINES);
        write(kept.resolve("same.jsonl"), LINES);
        write(machine.resolve("short.jsonl"), "{\"a\":1}\n");
        write(kept.resolve("short.jsonl"), LINES);
        write(machine.resolve("differs.jsonl"), "{\"b\":1}\n");
        write(kept.resolve("differs.jsonl"), LINES);
        write(machine.resolve("half.jsonl"), "{\"a\":");

        assertThat(execute("keep", dir.resolve("store").toString())).isEqualTo(70);

        try (var left = Files.list(kept)) {
            assertThat(left.map(Path::getFileName).map(Path::toString))
                    .noneMatch(name -> name.startsWith(".keep-"));
        }
    }

    @Test
    void aLinkWhereACopyGoesIsNotReadOrWrittenThrough() throws IOException {
        final Path elsewhere = dir.resolve("elsewhere");
        write(elsewhere, "{\"a\":1}\n");
        write(machine.resolve(RECORD), LINES);
        Files.createDirectories(kept);
        Files.createSymbolicLink(kept.resolve(RECORD), elsewhere);

        assertThat(execute("keep", dir.resolve("store").toString())).isEqualTo(70);

        assertThat(read(elsewhere)).isEqualTo("{\"a\":1}\n");
        assertThat(Files.isSymbolicLink(kept.resolve(RECORD))).as("left as it was").isTrue();
        assertThat(err.toString()).as("named").contains(RECORD);
    }

    private Path machineWork() {
        return dir.resolve("state/porelo/work");
    }

    private Path keptWork() {
        return dir.resolve("store/work");
    }

    private static final String WORK = "porelo-uc-shell-1.json";

    private static final String FIRST = "2026-11-01T10:00:00Z";

    private static String work(String startedAt, String end) {
        return "{\"task\":\"porelo-uc-shell-1\",\"project\":\"uc\",\"startedAt\":\""
                + startedAt
                + "\",\"end\":"
                + end
                + "}";
    }

    private static String updatedWork(final String end, final String updatedAt) {
        final String legacy = work(FIRST, end);
        return legacy.substring(0, legacy.length() - 1) + ",\"updatedAt\":\"" + updatedAt + "\"}";
    }

    @Test
    void aSecondRestoreTakesTheWorkTheOriginalMachineKeptAfterTheFirstRestore() throws IOException {
        // A restored copy is not necessarily newer than the next keep from the original machine.
        final PoreloContext original = context();
        final PoreloContext other = context(dir.resolve("other-machine"));
        final Path restored = other.paths().tasks().workRecords().resolve(WORK);
        final String early = updatedWork("null", "2026-11-01T10:01:00Z");
        final String later = updatedWork("\"done\"", "2026-11-01T10:02:00Z");
        final String store = dir.resolve("store").toString();
        runner.answering("ps", "");
        write(machineWork().resolve(WORK), early);
        assertThat(execute(original, "keep", store))
                .as("the original's first keep: %s", err)
                .isZero();
        assertThat(execute(other, "keep", "--restore", store))
                .as("the other machine's first restore: %s", err)
                .isZero();
        assertThat(restored).as("the other machine starts with the early record").hasContent(early);

        write(machineWork().resolve(WORK), later);
        assertThat(execute(original, "keep", store))
                .as("the original's next keep: %s", err)
                .isZero();
        assertThat(execute(other, "keep", "--restore", store))
                .as("the other machine's next restore: %s", err)
                .isZero();

        assertThat(restored)
                .as("the original machine's later work replaces the earlier restored copy")
                .hasContent(later);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aWorkRecordWithAnOlderUpdateCannotReplaceANewerCopy(final boolean restoring)
            throws IOException {
        final Path source = (restoring ? keptWork() : machineWork()).resolve(WORK);
        final Path target = (restoring ? machineWork() : keptWork()).resolve(WORK);
        final String newer = updatedWork("null", "2026-11-01T10:02:00Z");
        write(source, updatedWork("\"done\"", "2026-11-01T10:01:00Z"));
        write(target, newer);
        runner.answering("ps", "");

        assertThat(
                        execute(
                                restoring
                                        ? new String[] {
                                            "keep", "--restore", dir.resolve("store").toString()
                                        }
                                        : new String[] {"keep", dir.resolve("store").toString()}))
                .as("keeping or restoring succeeds without replacing newer work: %s", err)
                .isZero();

        assertThat(target)
                .as("updatedAt decides recency even when the newer record has no end")
                .hasContent(newer);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aTimestampedWorkRecordTakesPrecedenceOverALegacyCopyInEitherDirection(
            final boolean restoring) throws IOException {
        final Path source = (restoring ? keptWork() : machineWork()).resolve(WORK);
        final Path target = (restoring ? machineWork() : keptWork()).resolve(WORK);
        final String timestamped = updatedWork("null", "2026-11-01T10:01:00Z");
        final String legacy = work(FIRST, "\"done\"");
        final String[] args =
                restoring
                        ? new String[] {"keep", "--restore", dir.resolve("store").toString()}
                        : new String[] {"keep", dir.resolve("store").toString()};
        runner.answering("ps", "");
        write(source, timestamped);
        write(target, legacy);

        assertThat(execute(args)).as("the timestamped source is copied: %s", err).isZero();
        assertThat(target).as("a legacy destination is older").hasContent(timestamped);

        write(source, legacy);
        assertThat(execute(args)).as("the legacy source is left behind: %s", err).isZero();
        assertThat(target)
                .as("a legacy source cannot displace an update time")
                .hasContent(timestamped);
    }

    @Test
    void aRemovedWorkRecordCannotRetireANewerLiveCopy() throws IOException {
        final String removed = "porelo-uc-shell-1.removed-7.json";
        final String newer = updatedWork("null", "2026-11-01T10:02:00Z");
        write(machineWork().resolve(removed), updatedWork("\"removed\"", "2026-11-01T10:01:00Z"));
        write(keptWork().resolve(WORK), newer);

        assertThat(execute("keep", dir.resolve("store").toString()))
                .as("the removed record is kept: %s", err)
                .isZero();

        assertThat(keptWork().resolve(WORK))
                .as("retirement cannot delete work newer than the removed copy")
                .hasContent(newer);
    }

    @Test
    void aRemovedWorkRecordCannotRetireADifferentLiveCopyWithTheSameUpdateTime()
            throws IOException {
        final String removed = "porelo-uc-shell-1.removed-7.json";
        final String live = updatedWork("null", "2026-11-01T10:01:00Z");
        write(machineWork().resolve(removed), updatedWork("\"removed\"", "2026-11-01T10:01:00Z"));
        write(keptWork().resolve(WORK), live);

        assertThat(execute("keep", dir.resolve("store").toString()))
                .as("the removed record is kept without resolving a time tie: %s", err)
                .isZero();

        assertThat(keptWork().resolve(WORK))
                .as("an equally dated removed copy is no reason to discard different live work")
                .hasContent(live);
    }

    @Test
    void anOlderRemovedSourceStillRetiresTheLiveCopyHeldByTheNewerKeptRecord() throws IOException {
        final String removed = "porelo-uc-shell-1.removed-7.json";
        final String newer = updatedWork("\"removed\"", "2026-11-01T10:02:00Z");
        write(machineWork().resolve(removed), updatedWork("\"removed\"", "2026-11-01T10:01:00Z"));
        write(keptWork().resolve(removed), newer);
        write(keptWork().resolve(WORK), updatedWork("null", "2026-11-01T10:00:00Z"));

        assertThat(execute("keep", dir.resolve("store").toString()))
                .as("the newer removed record is left in place: %s", err)
                .isZero();

        assertThat(keptWork().resolve(removed))
                .as("the latest removed record stays")
                .hasContent(newer);
        assertThat(keptWork().resolve(WORK))
                .as("older live work is already held by the kept removed record")
                .doesNotExist();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void equalWorkRecordUpdateTimesLeaveTheDestinationAlone(final boolean restoring)
            throws IOException {
        final Path source = (restoring ? keptWork() : machineWork()).resolve(WORK);
        final Path target = (restoring ? machineWork() : keptWork()).resolve(WORK);
        final String retained = updatedWork("null", "2026-11-01T10:01:00Z");
        write(source, updatedWork("\"done\"", "2026-11-01T10:01:00Z"));
        write(target, retained);
        runner.answering("ps", "");

        assertThat(
                        execute(
                                restoring
                                        ? new String[] {
                                            "keep", "--restore", dir.resolve("store").toString()
                                        }
                                        : new String[] {"keep", dir.resolve("store").toString()}))
                .as("neither copy is later: %s", err)
                .isZero();

        assertThat(target).as("an equal time is no reason to replace work").hasContent(retained);
    }

    @Test
    void aWorkRecordWithAnInvalidUpdateTimeIsRefusedWithoutReplacingKeptWork() throws IOException {
        final String kept = updatedWork("null", "2026-11-01T10:01:00Z");
        write(keptWork().resolve(WORK), kept);
        write(machineWork().resolve(WORK), updatedWork("\"done\"", "not-an-instant"));

        assertThat(execute("keep", dir.resolve("store").toString()))
                .as("an invalid time cannot be guessed older or newer")
                .isEqualTo(70);

        assertThat(keptWork().resolve(WORK)).as("the valid copy stays").hasContent(kept);
        assertThat(err.toString())
                .as("the bad record and field are named")
                .contains(WORK, "updatedAt");
    }

    @Test
    void theWorkRecordsAreKeptBesideTheUsageRecords() throws IOException {
        // What a task worked on and for how long is what planning measures: it outlives the
        // machine as the tokens do.
        write(machine.resolve(RECORD), LINES);
        write(machineWork().resolve(WORK), work(FIRST, "null"));
        write(
                machineWork().resolve("porelo-uc-old-1.removed-5.json"),
                work("2026-10-01T10:00:00Z", "\"removed\""));
        write(machineWork().resolve(".lock"), "");
        write(machineWork().resolve(WORK + ".new"), "{\"half");

        assertThat(execute("keep", dir.resolve("store").toString())).as(err.toString()).isZero();

        assertThat(read(keptWork().resolve(WORK))).isEqualTo(work(FIRST, "null"));
        assertThat(read(keptWork().resolve("porelo-uc-old-1.removed-5.json")))
                .isEqualTo(work("2026-10-01T10:00:00Z", "\"removed\""));
        try (var copied = Files.list(keptWork())) {
            assertThat(copied.map(Path::getFileName).map(Path::toString))
                    .as("no lock and no staged record")
                    .containsExactlyInAnyOrder(WORK, "porelo-uc-old-1.removed-5.json");
        }
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(keptWork())))
                .isEqualTo("rwx------");
        assertThat(
                        PosixFilePermissions.toString(
                                Files.getPosixFilePermissions(keptWork().resolve(WORK))))
                .isEqualTo("rw-------");
        assertThat(out.toString()).contains("2 work records in " + keptWork());
    }

    @Test
    void aKeptWorkRecordOfTheSameTaskTakesTheMachinesNewerOne() throws IOException {
        // A work record is rewritten whole as its task goes on, never appended to.
        write(keptWork().resolve(WORK), work(FIRST, "null"));
        write(machineWork().resolve(WORK), work(FIRST, "\"done\""));

        assertThat(execute("keep", dir.resolve("store").toString())).as(err.toString()).isZero();

        assertThat(read(keptWork().resolve(WORK))).isEqualTo(work(FIRST, "\"done\""));
    }

    @Test
    void aKeptWorkRecordOfAnotherTaskOfTheSameNameIsNamedAndBothStay() throws IOException {
        // Either way a copy would lose a task's record nothing else holds.
        write(keptWork().resolve(WORK), work(FIRST, "\"done\""));
        write(machineWork().resolve(WORK), work("2026-11-02T10:00:00Z", "null"));

        assertThat(execute("keep", dir.resolve("store").toString())).isEqualTo(70);

        assertThat(read(keptWork().resolve(WORK))).isEqualTo(work(FIRST, "\"done\""));
        assertThat(err.toString()).as("named").contains(WORK);
    }

    @Test
    void aRemovedTasksWorkRecordReplacesTheCopyKeptUnderItsLiveName() throws IOException {
        // Left there, a restore would give one task twice, and a new task of the name would
        // differ from it at every keep.
        write(keptWork().resolve(WORK), work(FIRST, "null"));
        write(
                machineWork().resolve("porelo-uc-shell-1.removed-7.json"),
                work(FIRST, "\"removed\""));
        write(machineWork().resolve(WORK), work("2026-11-02T10:00:00Z", "null"));

        assertThat(execute("keep", dir.resolve("store").toString())).as(err.toString()).isZero();

        assertThat(read(keptWork().resolve("porelo-uc-shell-1.removed-7.json")))
                .isEqualTo(work(FIRST, "\"removed\""));
        assertThat(read(keptWork().resolve(WORK)))
                .as("the new task's")
                .isEqualTo(work("2026-11-02T10:00:00Z", "null"));
    }

    @Test
    void aWorkRecordThatIsNoRecordIsNamedAndTheOthersAreKept() throws IOException {
        write(machineWork().resolve("broken.json"), "{\"half");
        write(machineWork().resolve(WORK), work(FIRST, "null"));

        assertThat(execute("keep", dir.resolve("store").toString())).isEqualTo(70);

        assertThat(keptWork().resolve("broken.json")).doesNotExist();
        assertThat(read(keptWork().resolve(WORK))).isEqualTo(work(FIRST, "null"));
        assertThat(err.toString()).as("named").contains("broken.json");
    }

    @Test
    void theWorkRecordsAreRestoredAndTheMachinesOwnOfATaskIsLeft() throws IOException {
        // Legacy records without update times keep the machine's copy, as older keeps did.
        write(keptWork().resolve(WORK), work(FIRST, "null"));
        write(keptWork().resolve("porelo-uc-old-1.removed-5.json"), work(FIRST, "\"removed\""));
        write(machineWork().resolve(WORK), work(FIRST, "\"done\""));
        runner.answering("ps", "");

        assertThat(execute("keep", "--restore", dir.resolve("store").toString()))
                .as(err.toString())
                .isZero();

        assertThat(read(machineWork().resolve(WORK))).isEqualTo(work(FIRST, "\"done\""));
        assertThat(read(machineWork().resolve("porelo-uc-old-1.removed-5.json")))
                .isEqualTo(work(FIRST, "\"removed\""));
    }

    @Test
    void workRecordsRestoredOnAFreshAccountAreReadableByItAlone() throws IOException {
        write(keptWork().resolve(WORK), work(FIRST, "null"));
        runner.answering("ps", "");

        assertThat(execute("keep", "--restore", dir.resolve("store").toString()))
                .as(err.toString())
                .isZero();

        assertThat(read(machineWork().resolve(WORK))).isEqualTo(work(FIRST, "null"));
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(machineWork())))
                .isEqualTo("rwx------");
    }

    @Test
    void aStoreKeptBeforeTheWorkRecordsIsStillRestored() throws IOException {
        write(kept.resolve(RECORD), LINES);
        runner.answering("ps", "");

        assertThat(execute("keep", "--restore", dir.resolve("store").toString()))
                .as(err.toString())
                .isZero();

        assertThat(read(machine.resolve(RECORD))).isEqualTo(LINES);
    }

    @Test
    void aLinkAmongTheWorkRecordsIsNotFollowedOffTheMachine() throws IOException {
        final Path secret = dir.resolve("secret.json");
        write(secret, work(FIRST, "null"));
        Files.createDirectories(machineWork());
        Files.createSymbolicLink(machineWork().resolve(WORK), secret);

        assertThat(execute("keep", dir.resolve("store").toString()))
                .as("a linked work record is skipped rather than failing the keep: %s", err)
                .isZero();

        assertThat(keptWork().resolve(WORK)).doesNotExist();
        assertThat(err.toString()).as("named").contains(WORK);
    }

    @Test
    void aLinkAmongTheKeptWorkRecordsIsNotRestored() throws IOException {
        final Path elsewhere = dir.resolve("elsewhere.json");
        write(elsewhere, work(FIRST, "null"));
        Files.createDirectories(keptWork());
        Files.createSymbolicLink(keptWork().resolve(WORK), elsewhere);
        write(keptWork().resolve("other.json"), work(FIRST, "null"));
        runner.answering("ps", "");

        assertThat(execute("keep", "--restore", dir.resolve("store").toString()))
                .as("a linked source is skipped and the remaining history is restored: %s", err)
                .isZero();

        assertThat(machineWork().resolve(WORK)).as("no link is followed").doesNotExist();
        assertThat(machineWork().resolve("other.json"))
                .as("a skipped source does not stop other copies")
                .hasContent(work(FIRST, "null"));
        assertThat(err.toString()).as("the skipped record is named").contains(WORK);
    }

    @Test
    void anUnreadableWorkRecordIsSkippedWhileTheOthersAreKept() throws IOException {
        final Path unreadable = machineWork().resolve(WORK);
        write(unreadable, work(FIRST, "null"));
        write(machineWork().resolve("other.json"), work(FIRST, "null"));
        Files.setPosixFilePermissions(unreadable, PosixFilePermissions.fromString("---------"));
        try {
            org.junit.jupiter.api.Assumptions.assumeFalse(
                    Files.isReadable(unreadable),
                    "this account can read files without read permission");

            assertThat(execute("keep", dir.resolve("store").toString()))
                    .as("an unreadable source is skipped: %s", err)
                    .isZero();

            assertThat(keptWork().resolve(WORK)).as("nothing unreadable is copied").doesNotExist();
            assertThat(keptWork().resolve("other.json"))
                    .as("the remaining work is kept")
                    .hasContent(work(FIRST, "null"));
            assertThat(err.toString()).as("the skipped record is named").contains(WORK);
        } finally {
            Files.setPosixFilePermissions(unreadable, PosixFilePermissions.fromString("rw-------"));
        }
    }

    @Test
    void aSkippedRemovedWorkRecordCannotRetireTheKeptLiveRecord() throws IOException {
        final String removed = "porelo-uc-shell-1.removed-7.json";
        write(keptWork().resolve(WORK), work(FIRST, "null"));
        write(keptWork().resolve(removed), work(FIRST, "\"removed\""));
        Files.createDirectories(machineWork());
        Files.createSymbolicLink(machineWork().resolve(removed), dir.resolve("absent.json"));

        assertThat(execute("keep", dir.resolve("store").toString()))
                .as("the linked removed record is skipped: %s", err)
                .isZero();

        assertThat(keptWork().resolve(WORK))
                .as("an uncopied removed record grants no permission to delete kept work")
                .hasContent(work(FIRST, "null"));
    }

    @Test
    void aLinkWhereAKeptWorkRecordGoesStillFailsAndLeavesItsTargetAlone() throws IOException {
        final Path elsewhere = dir.resolve("elsewhere.json");
        write(elsewhere, work(FIRST, "null"));
        write(machineWork().resolve(WORK), work(FIRST, "\"done\""));
        Files.createDirectories(keptWork());
        Files.createSymbolicLink(keptWork().resolve(WORK), elsewhere);

        assertThat(execute("keep", dir.resolve("store").toString()))
                .as("a destination failure is not a skipped source")
                .isEqualTo(70);

        assertThat(elsewhere)
                .as("the destination link is never followed")
                .hasContent(work(FIRST, "null"));
        assertThat(Files.isSymbolicLink(keptWork().resolve(WORK)))
                .as("the link is left in place")
                .isTrue();
    }

    @Test
    void aRecordThatCannotBeCopiedDoesNotStopTheOthers() throws IOException {
        // What can be saved is saved: one bad record must not cost a machine's history.
        Files.createDirectories(machine);
        Files.createSymbolicLink(machine.resolve("a-link.jsonl"), dir.resolve("nowhere"));
        write(machine.resolve(RECORD), LINES);

        assertThat(execute("keep", dir.resolve("store").toString())).isEqualTo(70);

        assertThat(read(kept.resolve(RECORD))).isEqualTo(LINES);
    }
}
