package org.fuin.porelo.app.base;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.HashChain;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Tests for the account's event log: a line changed or removed afterwards is named, by its chain
 * and against the hashes the journal holds, which the account can append to but not rewrite.
 */
class EventLogTest {

    @TempDir Path dir;

    /** A journal that keeps what was sent, as the user's journal does. */
    private static final class Kept implements EventLog.Anchor {

        private final List<EventLog.Anchored> hashes = new ArrayList<>();

        private boolean refusing;

        private boolean unreadable;

        /** Each time it was reached, whether the log's lock was held then. */
        private final List<Boolean> underLock = new ArrayList<>();

        private @Nullable Path lock;

        @Override
        public boolean send(final String hash, final String kind) {
            noteLock();
            if (refusing) {
                return false;
            }
            hashes.add(new EventLog.Anchored(hash, java.time.Instant.now()));
            return true;
        }

        @Override
        public @Nullable List<EventLog.Anchored> anchored() {
            noteLock();
            return unreadable ? null : List.copyOf(hashes);
        }

        private void noteLock() {
            if (lock == null) {
                return;
            }
            try (java.nio.channels.FileChannel channel =
                    java.nio.channels.FileChannel.open(
                            lock,
                            java.nio.file.StandardOpenOption.CREATE,
                            java.nio.file.StandardOpenOption.WRITE)) {
                final java.nio.channels.FileLock taken = channel.tryLock();
                underLock.add(taken == null);
                if (taken != null) {
                    taken.release();
                }
            } catch (java.nio.channels.OverlappingFileLockException ex) {
                underLock.add(true);
            } catch (java.io.IOException ex) {
                throw new java.io.UncheckedIOException(ex);
            }
        }
    }

    private EventLog threeEvents(final Kept journal) throws Exception {
        final EventLog log = new EventLog(dir.resolve("events.jsonl"), journal);
        log.append(EventLog.APPROVED, "uc", "porelo-uc-fix", "onto main at abc123");
        log.append(EventLog.CLEARANCE, "uc", "porelo-uc-fix", "allowed example.org");
        log.append(EventLog.HAND_IN, "uc", "porelo-uc-fix", "gave notes.txt");
        return log;
    }

    /** A line as a log wrote it before callers were named: five fields, no {@code by}. */
    private static final String FIVE_FIELD_LINE =
            "{\"at\":\"2026-11-01T10:00:00Z\",\"kind\":\"approved\",\"project\":\"uc\","
                    + "\"task\":\"porelo-uc-fix\","
                    + "\"detail\":\"forwarded onto main, reviewed at c0ffee\",\"previous\":\"\","
                    + "\"hash\":"
                    + "\"537e7e7e8c577b33d2471fca7fcc2b843b429bbf2a331e6d2e0ce88756a8442f\"}";

    private static final String FIVE_FIELD_HASH =
            "537e7e7e8c577b33d2471fca7fcc2b843b429bbf2a331e6d2e0ce88756a8442f";

    private static final Caller.Owner PERSON = new Caller.Owner("person");

    private Map<String, Object> lineOf(final int number) throws Exception {
        final String line = Files.readAllLines(dir.resolve("events.jsonl")).get(number - 1);
        final Map<String, Object> read = new java.util.LinkedHashMap<>();
        ((Map<?, ?>) Json.parse(line))
                .forEach((key, value) -> read.put(String.valueOf(key), value));
        return read;
    }

    @Test
    void aDecisionsLineNamesItsCallerAndStillHolds() throws Exception {
        final Kept journal = new Kept();
        final EventLog log = new EventLog(dir.resolve("events.jsonl"), journal);

        log.append(EventLog.APPROVED, "uc", "porelo-uc-fix", "onto main at abc123", PERSON);
        log.append(
                EventLog.REJECTED,
                "uc",
                "porelo-uc-other",
                "discarded",
                new Caller.Task("uc", "porelo-uc_review-1"));
        log.append(EventLog.HAND_IN, "uc", "porelo-uc-fix", "gave notes.txt");

        assertThat(lineOf(1)).as("an owner, by login").containsEntry("by", "person");
        assertThat(lineOf(2))
                .as("a task, by its project and container")
                .containsEntry("by", "task uc/porelo-uc_review-1");
        assertThat(lineOf(3)).as("an event nobody decided names nobody").doesNotContainKey("by");
        assertThat(log.verify().holds()).isTrue();
        assertThat(log.entries(null))
                .as("what is shown never names the caller")
                .allSatisfy(
                        entry ->
                                assertThat(entry.keySet())
                                        .containsExactly(
                                                "at",
                                                "kind",
                                                "project",
                                                "task",
                                                "detail",
                                                "hash",
                                                "previous",
                                                "number"));
    }

    @Test
    void anOwnerWithABlankLoginIsNamedUnknownAndNeverLeftOut() throws Exception {
        final EventLog log = new EventLog(dir.resolve("events.jsonl"), new Kept());

        log.append(EventLog.APPROVED, "uc", "porelo-uc-fix", "onto main", new Caller.Owner(""));
        log.append(EventLog.APPROVED, "uc", "porelo-uc-fix", "onto main", new Caller.Owner(" "));

        assertThat(lineOf(1)).containsEntry("by", "unknown");
        assertThat(lineOf(2)).containsEntry("by", "unknown");
        assertThat(log.verify().holds()).isTrue();
    }

    @Test
    void aCallerTakenOutOfItsLineBreaksTheChainAtThatLine() throws Exception {
        final EventLog log = new EventLog(dir.resolve("events.jsonl"), new Kept());
        log.append(EventLog.HAND_IN, "uc", "porelo-uc-fix", "gave notes.txt");
        log.append(EventLog.APPROVED, "uc", "porelo-uc-fix", "onto main at abc123", PERSON);
        final Path file = dir.resolve("events.jsonl");
        Files.writeString(
                file,
                Files.readString(file).replace("\"by\":\"person\",", ""),
                StandardCharsets.UTF_8);
        assertThat(Files.readString(file)).doesNotContain("person");

        assertThat(log.verify().firstBroken()).isEqualTo(2);
    }

    @Test
    void aCallerAddedToALineThatHadNoneBreaksTheChainAtThatLine() throws Exception {
        final EventLog log = new EventLog(dir.resolve("events.jsonl"), new Kept());
        log.append(EventLog.HAND_IN, "uc", "porelo-uc-fix", "gave notes.txt");
        final Path file = dir.resolve("events.jsonl");
        Files.writeString(
                file,
                Files.readString(file).replace("\"previous\":", "\"by\":\"person\",\"previous\":"),
                StandardCharsets.UTF_8);

        assertThat(log.verify().firstBroken()).isEqualTo(1);
    }

    @Test
    void aLogWrittenBeforeCallersWereNamedStillVerifiesAndGoesOn() throws Exception {
        final Kept journal = new Kept();
        journal.hashes.add(
                new EventLog.Anchored(
                        FIVE_FIELD_HASH, java.time.Instant.parse("2026-11-01T10:00:01Z")));
        final Path file = dir.resolve("events.jsonl");
        Files.writeString(file, FIVE_FIELD_LINE + "\n", StandardCharsets.UTF_8);
        final EventLog log = new EventLog(file, journal);

        assertThat(log.verify().holds()).as("the old line alone").isTrue();

        log.append(EventLog.APPROVED, "uc", "porelo-uc-fix", "onto main at abc123", PERSON);

        final EventLog.Verification verified = log.verify();
        assertThat(verified.firstBroken()).as("the old line and the new one").isZero();
        assertThat(verified.holds()).isTrue();
        assertThat(lineOf(2)).containsEntry("previous", FIVE_FIELD_HASH);
    }

    @Test
    void anUntouchedLogHoldsAndEveryLineIsAnchored() throws Exception {
        final EventLog.Verification verified = threeEvents(new Kept()).verify();

        assertThat(verified.holds()).isTrue();
        assertThat(verified.lines()).isEqualTo(3);
    }

    @Test
    void aLineEditedAfterwardsIsNamedByItsChain() throws Exception {
        final EventLog log = threeEvents(new Kept());
        final Path file = dir.resolve("events.jsonl");
        Files.writeString(
                file,
                Files.readString(file).replace("allowed example.org", "allowed nothing"),
                StandardCharsets.UTF_8);

        final EventLog.Verification verified = log.verify();

        assertThat(verified.holds()).isFalse();
        assertThat(verified.firstBroken()).isEqualTo(2);
    }

    @Test
    void aLineRewrittenWithItsChainRecomputedIsStillNamedByTheJournal() throws Exception {

        // The account can recompute every hash of its own file; the journal it cannot rewrite.
        final Kept journal = new Kept();
        threeEvents(journal);
        final Path file = dir.resolve("events.jsonl");
        Files.delete(file);
        final EventLog forged = new EventLog(file, new Kept());
        forged.append(EventLog.APPROVED, "uc", "porelo-uc-fix", "onto main at abc123");
        forged.append(EventLog.CLEARANCE, "uc", "porelo-uc-fix", "allowed nothing");

        final EventLog.Verification verified = new EventLog(file, journal).verify();

        assertThat(verified.firstBroken()).as("the forged chain holds in itself").isZero();
        assertThat(verified.missing())
                .as("the journal's hashes of the lines that were there")
                .hasSize(3);
        assertThat(verified.notAnchored())
                .as("each forged line, dated after the journal's oldest of this log")
                .containsExactly(1, 2);
        assertThat(verified.beforeAnchor()).isZero();
        assertThat(verified.holds()).isFalse();
    }

    @Test
    void theLastLinesRemovedTogetherAreNamedByTheJournal() throws Exception {
        final Kept journal = new Kept();
        final EventLog log = threeEvents(journal);
        final Path file = dir.resolve("events.jsonl");
        Files.write(file, Files.readAllLines(file).subList(0, 1), StandardCharsets.UTF_8);

        final EventLog.Verification verified = log.verify();

        assertThat(verified.firstBroken()).isZero();
        assertThat(verified.missing()).hasSize(2);
        assertThat(verified.holds()).isFalse();
    }

    @Test
    void anEventThatCouldNotBeAnchoredIsNamedAndTheActGoesOn() throws Exception {
        final Kept journal = new Kept();
        final EventLog log = threeEvents(journal);
        new EventLog(dir.resolve("events.jsonl"), new Kept())
                .append(EventLog.REJECTED, "uc", "porelo-uc-fix", "not now");

        final EventLog.Verification verified = log.verify();

        assertThat(verified.notAnchored()).containsExactly(4);
        assertThat(verified.holds()).isFalse();
    }

    @Test
    void theJournalIsWrittenWithTheHashAsAFieldAndReadBackByIt() throws Exception {
        final FakeCommandRunner runner = new FakeCommandRunner();
        final EventLog.Journal journal = new EventLog.Journal(runner, dir.resolve("events.jsonl"));
        runner.answering(
                "journalctl",
                "{\"PORELO_EVENT_HASH\":\"aa11\",\"__REALTIME_TIMESTAMP\":\"1793156300896974\"}\n"
                        + "{\"MESSAGE\":\"other\"}\n"
                        + "{\"PORELO_EVENT_HASH\":\"bb22\",\"__REALTIME_TIMESTAMP\":\"1793156300996974\"}\n");

        assertThat(journal.send("cc33", EventLog.APPROVED)).isTrue();
        final Command sent = runner.only("logger");
        assertThat(sent.arguments()).containsExactly("logger", "--journald");
        assertThat(sent.input())
                .contains("PORELO_EVENT_HASH=cc33\n")
                .contains("SYSLOG_IDENTIFIER=porelo-events\n")
                .as("the log it belongs to, so another log's hashes are never this one's")
                .contains(
                        "PORELO_EVENT_LOG=" + dir.resolve("events.jsonl").toAbsolutePath() + "\n");
        assertThat(journal.anchored())
                .extracting(EventLog.Anchored::hash)
                .containsExactly("aa11", "bb22");
        assertThat(runner.only("journalctl").arguments())
                .contains(
                        "--user",
                        "SYSLOG_IDENTIFIER=porelo-events",
                        "PORELO_EVENT_LOG=" + dir.resolve("events.jsonl").toAbsolutePath());
    }

    @Test
    void aLogTheJournalHoldsNothingOfDoesNotHoldEvenFromItsFirstLine() throws Exception {

        // Rotated away or never anchored, a log the journal knows nothing of could be anything.
        final Kept journal = new Kept();
        journal.refusing = true;
        final EventLog log = threeEvents(journal);

        final EventLog.Verification verified = log.verify();

        assertThat(verified.notAnchored()).containsExactly(1, 2, 3);
        assertThat(verified.holds()).isFalse();
    }

    @Test
    void aLineOlderThanTheJournalsOldestOfThisLogIsVouchedForByTheChainAlone() throws Exception {

        // The journal drops its oldest entries first: such a line is older than what it keeps.
        final Path file = dir.resolve("events.jsonl");
        final Kept journal = new Kept();
        journal.refusing = true;
        new EventLog(file, journal).append(EventLog.APPROVED, "uc", "a", "long ago");
        Thread.sleep(5);
        journal.refusing = false;
        final EventLog log = new EventLog(file, journal);
        log.append(EventLog.REJECTED, "uc", "b", "later");

        final EventLog.Verification verified = log.verify();

        assertThat(verified.beforeAnchor()).isEqualTo(1);
        assertThat(verified.notAnchored()).isEmpty();
        assertThat(verified.holds()).isTrue();
    }

    @Test
    void theJournalIsWrittenAndReadOnlyUnderTheLogsLock() throws Exception {

        // Else a verification between a line and its anchor names a line nobody changed.
        final Kept journal = new Kept();
        journal.lock = dir.resolve(".events.lock");
        final EventLog log = threeEvents(journal);

        log.verify();

        assertThat(journal.underLock).hasSize(4).containsOnly(true);
    }

    @Test
    void aJournalThatCannotBeReadIsNeverTakenForOneThatHolds() throws Exception {
        final Kept journal = new Kept();
        final EventLog log = threeEvents(journal);
        journal.unreadable = true;

        final EventLog.Verification verified = log.verify();

        assertThat(verified.anchorRead()).isFalse();
        assertThat(verified.firstBroken()).isZero();
        assertThat(verified.holds()).isFalse();
    }

    @Test
    void aLineAppendedLaterWithAnOldDateIsNamedAllTheSame() throws Exception {

        // The account writes its own file: it can date a line it adds before anything the journal
        // still holds, and chain it on. Only lines ahead of the first anchored one may be older.
        final Path file = dir.resolve("events.jsonl");
        final Kept journal = new Kept();
        journal.refusing = true;
        new EventLog(file, journal).append(EventLog.APPROVED, "uc", "a", "long ago");
        Thread.sleep(5);
        journal.refusing = false;
        final EventLog log = new EventLog(file, journal);
        log.append(EventLog.REJECTED, "uc", "b", "later");
        final List<String> lines = Files.readAllLines(file);
        final String last = (String) ((java.util.Map<?, ?>) Json.parse(lines.get(1))).get("hash");
        final String at = "2000-01-01T00:00:00Z";
        final String hash =
                HashChain.link(last, List.of(at, EventLog.APPROVED, "uc", "c", "forged"));
        Files.writeString(
                file,
                Json.write(
                                new java.util.LinkedHashMap<String, Object>(
                                        java.util.Map.of(
                                                "at",
                                                at,
                                                "kind",
                                                EventLog.APPROVED,
                                                "project",
                                                "uc",
                                                "task",
                                                "c",
                                                "detail",
                                                "forged",
                                                "previous",
                                                last,
                                                "hash",
                                                hash)))
                        + "\n",
                StandardCharsets.UTF_8,
                java.nio.file.StandardOpenOption.APPEND);

        final EventLog.Verification verified = log.verify();

        assertThat(verified.firstBroken()).isZero();
        assertThat(verified.beforeAnchor()).isEqualTo(1);
        assertThat(verified.notAnchored()).containsExactly(3);
        assertThat(verified.holds()).isFalse();
    }

    @Test
    void aLogReplacedByOneDatedBeforeTheJournalIsNamedLineByLine() throws Exception {
        final Path file = dir.resolve("events.jsonl");
        final Kept journal = new Kept();
        threeEvents(journal);
        Files.delete(file);
        final Kept none = new Kept();
        none.refusing = true;
        final EventLog forged = new EventLog(file, none);
        forged.append(EventLog.APPROVED, "uc", "a", "one");
        forged.append(EventLog.APPROVED, "uc", "a", "two");
        Files.writeString(
                file,
                Files.readString(file)
                        .replaceAll("\"at\":\"[^\"]*\"", "\"at\":\"2000-01-01T00:00:00Z\""),
                StandardCharsets.UTF_8);

        final EventLog.Verification verified = new EventLog(file, journal).verify();

        assertThat(verified.beforeAnchor()).isZero();
        assertThat(verified.notAnchored()).containsExactly(1, 2);
        assertThat(verified.holds()).isFalse();
    }

    @Test
    void aLineWithoutAHashAndAKindIsUnreadableAndClaimsNoDate() throws Exception {
        final EventLog log = threeEvents(new Kept());
        final Path file = dir.resolve("events.jsonl");
        Files.writeString(
                file,
                Files.readString(file)
                        + "{\"at\":\"2000-01-01T00:00:00Z\",\"detail\":\"corrupt\"}\n"
                        + "{\"hash\":null,\"kind\":\"\"}\n",
                StandardCharsets.UTF_8);

        final List<java.util.Map<String, Object>> shown =
                log.entries(java.time.Instant.parse("2020-01-01T00:00:00Z"));

        assertThat(shown).hasSize(5);
        assertThat(shown.subList(3, 5))
                .allSatisfy(
                        entry ->
                                assertThat(entry)
                                        .containsEntry("kind", EventLog.UNREADABLE)
                                        .containsEntry("at", "")
                                        .containsEntry("detail", ""));
    }

    @Test
    void anUnreadableLineIsShownAsSuchAndNeverStopsTheListing() throws Exception {
        final EventLog log = threeEvents(new Kept());
        final Path file = dir.resolve("events.jsonl");
        Files.writeString(
                file, Files.readString(file) + "not a line of the log\n", StandardCharsets.UTF_8);

        assertThat(log.entries(java.time.Instant.parse("2000-01-01T00:00:00Z")))
                .extracting(entry -> entry.get("kind"))
                .containsExactly(
                        EventLog.APPROVED,
                        EventLog.CLEARANCE,
                        EventLog.HAND_IN,
                        EventLog.UNREADABLE);
        assertThat(log.verify().firstBroken()).isEqualTo(4);
    }

    private static final String RUN = "0123456789abcdef0123456789abcdef";

    private static void ended(final EventLog log) throws Exception {
        log.append(
                EventLog.RUN_ENDED,
                "uc",
                "porelo-uc-fix",
                "run ended: done",
                RUN,
                Map.of("outcome", "done", "exitCode", 0L));
    }

    private void replaceInLog(final String old, final String now) throws Exception {
        final Path file = dir.resolve("events.jsonl");
        final String text = Files.readString(file);
        assertThat(text).as("the log holds what is changed").contains(old);
        Files.writeString(file, text.replace(old, now), StandardCharsets.UTF_8);
    }

    /** Harm: a reader that cannot go on after the last line it read exports lines twice. */
    @Test
    void eachLineHasTheNextNumberAndAReaderGoesOnBehindOne() throws Exception {
        final EventLog log = threeEvents(new Kept());
        ended(log);

        assertThat(log.entries(null))
                .extracting(entry -> entry.get("number"))
                .containsExactly(1L, 2L, 3L, 4L);
        assertThat(log.after(2))
                .extracting(entry -> entry.get("kind"))
                .containsExactly(EventLog.HAND_IN, EventLog.RUN_ENDED);
        assertThat(log.after(3).getFirst())
                .containsEntry("number", 4L)
                .containsEntry("run", RUN)
                .containsEntry("values", Map.of("outcome", "done", "exitCode", 0L));
        assertThat(log.after(4)).as("nothing is behind the last").isEmpty();
        assertThat(log.verify().holds()).isTrue();
    }

    /** Harm: a number, a run or a value rewritten afterwards would verify. */
    @ParameterizedTest
    @CsvSource(
            quoteCharacter = '`',
            delimiter = '|',
            value = {
                "\"number\":1|\"number\":7",
                "\"number\":1,|",
                "\"run\":\"0123|\"run\":\"1123",
                "\"exitCode\":0|\"exitCode\":1",
                "\"exitCode\":0|\"exitCode\":\"0\"",
                "\"exitCode\":0|\"exitCodes\":0",
                "\"exitCode\":0|\"exitCode\":0,\"more\":1"
            })
    void aNewFieldChangedAfterwardsBreaksTheChain(final String old, final @Nullable String now)
            throws Exception {
        final EventLog log = new EventLog(dir.resolve("events.jsonl"), new Kept());
        ended(log);
        assertThat(log.verify().firstBroken()).as("as written").isZero();

        replaceInLog(old, now == null ? "" : now);

        assertThat(log.verify().firstBroken()).isEqualTo(1);
    }

    /** Harm: a number moved into the caller's field would forge a decision nobody made. */
    @Test
    void aNumberMovedIntoTheCallersFieldBreaksTheChain() throws Exception {
        final EventLog log = new EventLog(dir.resolve("events.jsonl"), new Kept());
        log.append(EventLog.APPROVED, "uc", "porelo-uc-fix", "onto main");

        replaceInLog("\"number\":1", "\"by\":\"number=1\"");

        assertThat(log.verify().firstBroken()).isEqualTo(1);
    }

    @Test
    void aLogWrittenBeforeNumbersVerifiesAndGoesOnFromItsCountOfLines() throws Exception {
        final Kept journal = new Kept();
        final Path file = dir.resolve("events.jsonl");
        final String second =
                HashChain.link(
                        FIVE_FIELD_HASH,
                        List.of("2026-11-01T10:00:02Z", "hand-in", "uc", "fix", "gave a"));
        Files.writeString(
                file,
                FIVE_FIELD_LINE
                        + "\n{\"at\":\"2026-11-01T10:00:02Z\",\"kind\":\"hand-in\","
                        + "\"project\":\"uc\",\"task\":\"fix\",\"detail\":\"gave a\","
                        + "\"previous\":\""
                        + FIVE_FIELD_HASH
                        + "\",\"hash\":\""
                        + second
                        + "\"}\n",
                StandardCharsets.UTF_8);
        final EventLog log = new EventLog(file, journal);
        assertThat(log.verify().firstBroken()).as("the old lines alone").isZero();

        ended(log);
        ended(log);

        assertThat(lineOf(3)).containsEntry("previous", second);
        assertThat(log.after(0))
                .extracting(entry -> entry.get("number"))
                .as("a line written without a number counts by its place")
                .containsExactly(1L, 2L, 3L, 4L);
        assertThat(log.verify().firstBroken()).isZero();
    }

    /** Harm: half a line read as an event, and the whole of it then never read. */
    @Test
    void aLastLineWithoutItsEndIsNotYetReadBehindANumber() throws Exception {
        final EventLog log = threeEvents(new Kept());
        final Path file = dir.resolve("events.jsonl");
        final String whole = Files.readString(file);

        Files.writeString(file, whole.substring(0, whole.length() - 1), StandardCharsets.UTF_8);
        assertThat(log.after(1)).as("its line end is not there").hasSize(1);
        assertThat(log.entries(null)).as("a listing shows it as before").hasSize(3);

        Files.writeString(file, whole, StandardCharsets.UTF_8);
        assertThat(log.after(1)).hasSize(2);
        assertThat(new EventLog(dir.resolve("none.jsonl"), new Kept()).after(0)).isEmpty();
    }

    @Test
    void anAppendGoesOnBehindAnUnreadableLastLineAsBefore() throws Exception {
        final EventLog log = threeEvents(new Kept());
        final Path file = dir.resolve("events.jsonl");
        Files.writeString(file, Files.readString(file) + "no line\n\n", StandardCharsets.UTF_8);

        ended(log);

        assertThat(log.entries(null).getLast())
                .as("no hash to chain on, and the next number")
                .containsEntry("previous", "")
                .containsEntry("number", 5L);
        assertThat(log.verify().firstBroken()).isEqualTo(4);
    }

    @Test
    void anAppendTakesTheHashOfAnEmptyLogOrOfALastLineWithoutItsEndAsBefore() throws Exception {
        final Path file = dir.resolve("events.jsonl");
        Files.createFile(file);
        final EventLog log = new EventLog(file, new Kept());
        log.append(EventLog.APPROVED, "uc", "fix", "one");
        assertThat(log.verify().firstBroken()).as("the first line of an empty log").isZero();
        final String first = String.valueOf(lineOf(1).get("hash"));

        final String whole = Files.readString(file);
        Files.writeString(file, whole.substring(0, whole.length() - 1), StandardCharsets.UTF_8);
        log.append(EventLog.APPROVED, "uc", "fix", "two");

        assertThat(Files.readString(file)).contains("\"previous\":\"" + first + "\"");
    }

    /** Harm: a last line longer than what is read at once would lose the chain. */
    @Test
    void anAppendChainsOntoALastLineOfAnyLength() throws Exception {
        final EventLog log = new EventLog(dir.resolve("events.jsonl"), new Kept());
        for (final int length : new int[] {8_000, 8_192, 40_000, 3}) {
            log.append(EventLog.APPROVED, "uc", "fix", "\u00e4".repeat(length));
        }
        log.append(EventLog.APPROVED, "uc", "fix", "last");

        assertThat(log.verify().holds()).isTrue();
        assertThat(log.entries(null).getLast()).containsEntry("number", 5L);
    }

    /** Harm: two processes that take one number, or one hash, make a log that says it changed. */
    @Test
    void twoProcessesAppendingAtOnceGiveDifferentNumbersAndOneChain() throws Exception {
        final Path file = dir.resolve("events.jsonl");
        final Path start = dir.resolve("start");
        final List<Path> ready = List.of(dir.resolve("ready-0"), dir.resolve("ready-1"));
        final List<Process> processes = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            processes.add(
                    new ProcessBuilder(
                                    Path.of(System.getProperty("java.home"), "bin", "java")
                                            .toString(),
                                    "-Xmx128m",
                                    "-cp",
                                    System.getProperty("java.class.path"),
                                    Appender.class.getName(),
                                    file.toString(),
                                    ready.get(i).toString(),
                                    start.toString())
                            .inheritIO()
                            .start());
        }
        // Both are up before either writes: started one after the other, the first could be done
        // before the second begins.
        for (final Path one : ready) {
            Appender.await(one);
        }
        Files.createFile(start);
        for (final Process process : processes) {
            assertThat(process.waitFor()).as("the appending process").isZero();
        }

        final EventLog log = new EventLog(file, new Kept());
        assertThat(log.entries(null))
                .extracting(entry -> entry.get("number"))
                .containsExactlyElementsOf(
                        java.util.stream.LongStream.rangeClosed(1, 2 * Appender.LINES)
                                .boxed()
                                .toList());
        assertThat(log.verify().firstBroken()).isZero();
    }

    /** Appends lines to a log, as one of two processes. */
    public static final class Appender {

        private static final int LINES = 40;

        /**
         * Says that it is up, waits for the start and appends.
         *
         * @param args The log, the file that says this process is up and the one that starts it.
         * @throws Exception If a line cannot be written.
         */
        public static void main(final String[] args) throws Exception {
            final EventLog log = new EventLog(Path.of(args[0]), new Kept());
            Files.createFile(Path.of(args[1]));
            await(Path.of(args[2]));
            for (int i = 0; i < LINES; i++) {
                ended(log);
            }
        }

        private static void await(final Path file) throws InterruptedException {
            final long until = System.nanoTime() + java.time.Duration.ofSeconds(60).toNanos();
            while (!Files.exists(file)) {
                if (System.nanoTime() > until) {
                    throw new IllegalStateException(file.getFileName() + " did not come");
                }
                Thread.sleep(1);
            }
        }
    }
}
