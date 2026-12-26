package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.account.FileLocks;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link Keeping}, over a fake lock and a fake move. */
class KeepingTest {

    private static final String OLD =
            "{\"task\":\"t\",\"startedAt\":\"2026-01-01T00:00:00Z\","
                    + "\"updatedAt\":\"2026-01-01T01:00:00Z\"}";
    private static final String NEW =
            "{\"task\":\"t\",\"startedAt\":\"2026-01-01T00:00:00Z\","
                    + "\"updatedAt\":\"2026-01-01T02:00:00Z\"}";
    private static final String LEGACY = "{\"task\":\"t\",\"startedAt\":\"2026-01-01T00:00:00Z\"}";
    private static final String OTHER = "{\"task\":\"u\",\"startedAt\":\"2026-01-01T00:00:00Z\"}";

    private final List<String> events = new ArrayList<>();

    private final Keeping keeping =
            new Keeping(
                    new Keeping.Parts() {
                        @Override
                        public <T> T holding(final Path lock, final FileLocks.Locked<T> locked)
                                throws IOException {
                            events.add("lock " + lock.getFileName());
                            final T answer = locked.run();
                            events.add("unlock");
                            return answer;
                        }

                        @Override
                        public void place(final Path staged, final Path to) throws IOException {
                            events.add("place " + to.getFileName());
                            Files.move(
                                    staged, to, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                        }
                    });

    @TempDir Path dir;

    private Path from;

    private Path to;

    @BeforeEach
    void twoRecords() {
        from = dir.resolve("from.json");
        to = dir.resolve("to.json");
    }

    private void write(final Path file, final String text) throws IOException {
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    @Test
    void aRecordIsHeldUnderTheWorkLockWhenItsDirectoryIsThere() throws IOException {
        final boolean[] ran = {false};

        keeping.lockedIfThere(
                dir,
                () -> {
                    events.add("run");
                    ran[0] = true;
                    return Boolean.TRUE;
                });
        keeping.lockedIfThere(
                dir.resolve("missing"),
                () -> {
                    events.add("run without");
                    return Boolean.TRUE;
                });

        assertThat(ran[0]).isTrue();
        assertThat(events).containsExactly("lock .lock", "run", "unlock", "run without");
    }

    @Test
    void aLaterRecordReplacesAnEarlierOneOfTheSameTaskThroughOneMove() throws IOException {
        write(from, NEW);
        write(to, OLD);

        final Keeping.Outcome outcome = keeping.copyWork(from, to, true);

        assertThat(outcome).isEqualTo(Keeping.Outcome.COPIED);
        assertThat(events).containsExactly("place to.json");
        assertThat(Files.readString(to)).isEqualTo(NEW);
    }

    @Test
    void anEarlierRecordLeavesTheLaterOneAndMovesNothing() throws IOException {
        write(from, OLD);
        write(to, NEW);

        assertThat(keeping.copyWork(from, to, true)).isEqualTo(Keeping.Outcome.NEWER_LEFT);

        assertThat(events).isEmpty();
        assertThat(Files.readString(to)).isEqualTo(NEW);
    }

    @Test
    void aRecordOfAnotherTaskIsNeitherReplacedNorMoved() throws IOException {
        write(from, OTHER);
        write(to, NEW);

        assertThat(keeping.copyWork(from, to, true)).isEqualTo(Keeping.Outcome.DIVERGED);

        assertThat(events).isEmpty();
    }

    @Test
    void twoLegacyRecordsAreOrderedByWhoseCopyWins() throws IOException {
        write(from, LEGACY);
        write(to, LEGACY.replace("}", ",\"x\":1}"));

        assertThat(keeping.copyWork(from, to, false)).isEqualTo(Keeping.Outcome.NEWER_LEFT);
        assertThat(keeping.copyWork(from, to, true)).isEqualTo(Keeping.Outcome.COPIED);
    }

    @Test
    void aRecordWithNoUpdateTimeIsOlderThanOneWithIt() throws IOException {
        write(from, LEGACY);
        write(to, OLD);

        assertThat(keeping.copyWork(from, to, true)).isEqualTo(Keeping.Outcome.NEWER_LEFT);

        write(from, OLD);
        write(to, LEGACY);

        assertThat(keeping.copyWork(from, to, false)).isEqualTo(Keeping.Outcome.COPIED);
    }

    @Test
    void identicalRecordsAreUnchangedAndNothingIsMoved() throws IOException {
        write(from, OLD);
        write(to, OLD);

        assertThat(keeping.copyWork(from, to, true)).isEqualTo(Keeping.Outcome.UNCHANGED);

        assertThat(events).isEmpty();
    }

    @Test
    void aDestinationThatIsNoPlainFileIsRefused() throws IOException {
        write(from, OLD);
        Files.createDirectory(to);

        assertThatThrownBy(() -> keeping.copyWork(from, to, true))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("is not a plain file");

        assertThat(events).isEmpty();
    }

    @Test
    void aMissingSourceIsNotCopied() throws IOException {
        assertThat(keeping.copyWork(from, to, true)).isEqualTo(Keeping.Outcome.NOT_COPIED);

        assertThat(events).isEmpty();
        assertThat(to).doesNotExist();
    }

    @Test
    void theStagedFileIsGoneAfterACopy() throws IOException {
        write(from, NEW);

        keeping.copyWork(from, to, true);

        assertThat(stagedFiles()).isEmpty();
    }

    @Test
    void theStagedFileIsGoneWhenPlacingFails() throws IOException {
        final Keeping failing =
                new Keeping(
                        new Keeping.Parts() {
                            @Override
                            public <T> T holding(final Path lock, final FileLocks.Locked<T> locked)
                                    throws IOException {
                                return locked.run();
                            }

                            @Override
                            public void place(final Path staged, final Path target)
                                    throws IOException {
                                throw new IOException("no move");
                            }
                        });
        write(from, NEW);

        assertThatThrownBy(() -> failing.copyWork(from, to, true))
                .isInstanceOf(IOException.class)
                .hasMessage("no move");

        assertThat(stagedFiles()).isEmpty();
        assertThat(to).doesNotExist();
    }

    @Test
    void theMachinesOwnWiringCopiesARecordAndHoldsTheLock() throws IOException {
        final Keeping machine = Keeping.of();
        write(from, NEW);
        final boolean[] ran = {false};

        machine.lockedIfThere(
                dir,
                () -> {
                    ran[0] = true;
                    return Boolean.TRUE;
                });
        final Keeping.Outcome outcome = machine.copyWork(from, to, true);

        assertThat(ran[0]).isTrue();
        assertThat(outcome).isEqualTo(Keeping.Outcome.COPIED);
        assertThat(Files.readString(to)).isEqualTo(NEW);
    }

    @Test
    void aLogIsCopiedThroughOneMoveWithOnlyItsCompleteLines() throws IOException {
        write(from, "a\nb\npartial");
        to = dir.resolve("to.jsonl");

        assertThat(keeping.copyLog(from, to)).isEqualTo(Keeping.Outcome.COPIED);

        assertThat(events).containsExactly("place to.jsonl");
        assertThat(Files.readString(to)).isEqualTo("a\nb\n");
        assertThat(stagedFiles()).isEmpty();
    }

    @Test
    void aLogWithNoCompleteLineIsNothingToCopy() throws IOException {
        write(from, "partial");

        assertThat(keeping.copyLog(from, to)).isEqualTo(Keeping.Outcome.NOTHING_COMPLETE);

        assertThat(events).isEmpty();
        assertThat(stagedFiles()).isEmpty();
    }

    @Test
    void aLogTheCopyAlreadyHoldsIsUnchangedAndALongerCopyIsLeft() throws IOException {
        write(from, "a\nb\n");
        write(to, "a\nb\n");

        assertThat(keeping.copyLog(from, to)).isEqualTo(Keeping.Outcome.UNCHANGED);

        write(to, "a\nb\nc\n");

        assertThat(keeping.copyLog(from, to)).isEqualTo(Keeping.Outcome.LONGER_LEFT);
        assertThat(Files.readString(to)).isEqualTo("a\nb\nc\n");
    }

    @Test
    void aLogThatGrewReplacesTheShorterCopyAndOneThatDiffersIsLeft() throws IOException {
        write(from, "a\nb\nc\n");
        write(to, "a\nb\n");

        assertThat(keeping.copyLog(from, to)).isEqualTo(Keeping.Outcome.COPIED);
        assertThat(Files.readString(to)).isEqualTo("a\nb\nc\n");

        write(to, "a\nx\n");

        assertThat(keeping.copyLog(from, to)).isEqualTo(Keeping.Outcome.DIVERGED);
        assertThat(Files.readString(to)).isEqualTo("a\nx\n");
        assertThat(stagedFiles()).isEmpty();
    }

    @Test
    void aLogDestinationThatIsNoPlainFileIsRefused() throws IOException {
        write(from, "a\n");
        Files.createDirectory(to);

        assertThatThrownBy(() -> keeping.copyLog(from, to))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("is not a plain file");
        assertThat(stagedFiles()).isEmpty();
    }

    @Test
    void aRemovedLogRetiresTheCopyUnderTheLiveNameOnceItHoldsAllOfIt() throws IOException {
        final Path removed = dir.resolve("t.removed-1.jsonl");
        final Path live = dir.resolve("t.jsonl");
        write(removed, "a\nb\n");
        write(live, "a\n");

        keeping.retireLog(dir, "t.removed-1.jsonl");

        assertThat(live).doesNotExist();
        assertThat(removed).exists();
    }

    @Test
    void aLiveLogThatDiffersFromTheRemovedOneStays() throws IOException {
        write(dir.resolve("t.removed-1.jsonl"), "a\nb\n");
        write(dir.resolve("t.jsonl"), "x\n");

        keeping.retireLog(dir, "t.removed-1.jsonl");

        assertThat(dir.resolve("t.jsonl")).exists();
    }

    @Test
    void aRemovedWorkRecordRetiresTheLiveCopyOfTheSameTaskThatIsNoLater() throws IOException {
        write(dir.resolve("t.removed-1.json"), NEW);
        write(dir.resolve("t.json"), OLD);

        keeping.retireWork(dir, "t.removed-1.json");

        assertThat(dir.resolve("t.json")).doesNotExist();
    }

    @Test
    void aLiveWorkRecordThatIsLaterOrOfAnotherTaskStays() throws IOException {
        write(dir.resolve("t.removed-1.json"), OLD);
        write(dir.resolve("t.json"), NEW);
        write(dir.resolve("u.removed-1.json"), NEW);
        write(dir.resolve("u.json"), OTHER);

        keeping.retireWork(dir, "t.removed-1.json");
        keeping.retireWork(dir, "u.removed-1.json");

        assertThat(dir.resolve("t.json")).exists();
        assertThat(dir.resolve("u.json")).exists();
    }

    @Test
    void retiringNamesThePathItCouldNotRetire() throws IOException {
        write(dir.resolve("t.removed-1.json"), NEW);
        write(dir.resolve("t.json"), "not json");

        assertThatThrownBy(() -> keeping.retireWork(dir, "t.removed-1.json"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("cannot retire " + dir.resolve("t.json"));
    }

    @Test
    void removedNamesAreToldFromLiveOnes() {
        assertThat(Keeping.isRemovedWork(dir.resolve("t.removed-12.json"))).isTrue();
        assertThat(Keeping.isRemovedWork(dir.resolve("t.json"))).isFalse();
        assertThat(Keeping.isRemovedLog(dir.resolve("t.removed-12.jsonl"))).isTrue();
        assertThat(Keeping.isRemovedLog(dir.resolve("t.jsonl"))).isFalse();
    }

    private List<Path> stagedFiles() throws IOException {
        try (java.util.stream.Stream<Path> entries = Files.list(dir)) {
            return entries.filter(p -> p.getFileName().toString().startsWith(".keep-")).toList();
        }
    }

    @Test
    void aFileThatIsNoWorkRecordIsRefusedAndNothingIsMoved() throws IOException {
        write(from, "not json");
        write(to, OLD);

        assertThatThrownBy(() -> keeping.copyWork(from, to, true)).isInstanceOf(IOException.class);

        assertThat(events).isEmpty();
    }
}
