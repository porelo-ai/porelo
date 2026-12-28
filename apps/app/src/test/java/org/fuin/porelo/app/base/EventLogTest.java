package org.fuin.porelo.app.base;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests for the account's event log: a line changed or removed afterwards is named, by its chain
 * and against the hashes the journal holds, which the account can append to but not rewrite.
 */
class EventLogTest {

    @TempDir Path dir;

    /** Where a writer ends. */
    private enum Step {
        BEFORE_ALL,
        BEFORE_THE_LINE,
        AFTER_THE_LINE
    }

    /** Ends a writer as a kill does: nothing of the log catches it. */
    private static final class Ended extends Error {

        private static final long serialVersionUID = 1L;
    }

    /** A journal that keeps what was sent, as the user's journal does. */
    private static final class Kept implements EventLog.Anchor {

        private final List<EventLog.Anchored> hashes = new ArrayList<>();

        private boolean refusing;

        private boolean unreadable;

        /** Each time it was reached, whether the log's lock was held then. */
        private final List<Boolean> underLock = new ArrayList<>();

        private @Nullable Path lock;

        /** What the next read does and answers instead, or null for what was sent. */
        private java.util.concurrent.@Nullable Callable<List<EventLog.Anchored>> reading;

        /** Where the writer ends, or null for one that goes on. */
        private @Nullable Step ending;

        @Override
        public @Nullable String begin(final String hash, final String previous, final String kind) {
            noteLock();
            end(Step.BEFORE_ALL);
            if (refusing) {
                return "refused";
            }
            hashes.add(new EventLog.Anchored(hash, java.time.Instant.now(), previous));
            end(Step.BEFORE_THE_LINE);
            return null;
        }

        @Override
        public @Nullable String send(final String hash, final String kind) {
            noteLock();
            end(Step.AFTER_THE_LINE);
            if (refusing) {
                return "refused";
            }
            hashes.add(new EventLog.Anchored(hash, java.time.Instant.now()));
            return null;
        }

        private void end(final Step step) {
            if (ending == step) {
                ending = null;
                throw new Ended();
            }
        }

        @Override
        public @Nullable List<EventLog.Anchored> anchored() {
            noteLock();
            final java.util.concurrent.Callable<List<EventLog.Anchored>> next = reading;
            if (next != null) {
                reading = null;
                try {
                    return next.call();
                } catch (Exception ex) {
                    throw new IllegalStateException(ex);
                }
            }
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
        final EventLog.Journal journal = journal(runner);
        runner.answering(
                "journalctl",
                "{\"PORELO_EVENT_HASH\":\"aa11\",\"__REALTIME_TIMESTAMP\":\"1793156300896974\"}\n"
                        + "{\"MESSAGE\":\"other\"}\n"
                        + "{\"PORELO_EVENT_HASH\":\"bb22\",\"__REALTIME_TIMESTAMP\":\"1793156300996974\"}\n");

        assertThat(journal.send("cc33", EventLog.APPROVED)).isNull();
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
    void theJournalIsWrittenUnderTheLogsLockAndReadWithoutIt() throws Exception {

        // Written without it, a verification between a line and its anchor names a line nobody
        // changed; read under it, every event waits for the journal.
        final Kept journal = new Kept();
        journal.lock = dir.resolve(".events.lock");
        final EventLog log = threeEvents(journal);

        log.verify();

        assertThat(journal.underLock).containsExactly(true, true, true, true, true, true, false);
    }

    /** Harm: a stop of every task waits minutes for a check that reads a slow journal. */
    @Test
    void anEventIsWrittenWhileACheckReadsTheJournal() throws Exception {
        final Kept journal = new Kept();
        final EventLog log = threeEvents(journal);
        final java.util.concurrent.atomic.AtomicReference<@Nullable Throwable> failed =
                new java.util.concurrent.atomic.AtomicReference<>();
        final Thread writer =
                new Thread(
                        () -> {
                            try {
                                ended(new EventLog(dir.resolve("events.jsonl"), journal));
                            } catch (Throwable ex) {
                                failed.set(ex);
                            }
                        });
        final List<Boolean> written = new ArrayList<>();
        journal.reading =
                () -> {
                    writer.start();
                    written.add(writer.join(java.time.Duration.ofSeconds(10)));
                    return List.copyOf(journal.hashes);
                };

        final EventLog.Verification verified = log.verify();
        writer.join();

        assertThat(written).as("whether it was written before the journal was").containsOnly(true);
        assertThat(failed.get()).isNull();
        assertThat(verified.holds()).as(verified.toString()).isTrue();
    }

    /** Harm: a line written during the check is said to be added, or its hash to be lost. */
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void anEventWrittenDuringTheCheckIsNoFaultHoweverMuchOfItTheJournalShowed(final int shown)
            throws Exception {
        final Kept journal = new Kept();
        final EventLog log = threeEvents(journal);
        journal.reading =
                () -> {
                    ended(log);
                    return List.copyOf(journal.hashes.subList(0, 6 + shown));
                };

        final EventLog.Verification verified = holding(log);

        assertThat(verified.lines()).isEqualTo(4);
        assertThat(verified.unfinished()).as("its hand-over was finished later").isEmpty();
    }

    /** Harm: whoever changes the log while it is checked has the check pass. */
    @Test
    void aLineRemovedOrChangedDuringTheCheckIsNamed() throws Exception {
        final Kept journal = new Kept();
        final EventLog log = threeEvents(journal);
        final List<String> all = logged();

        during(journal, () -> write(all.subList(0, 2)));
        assertThat(log.verify().missing()).containsExactly((String) hashIn(all.get(2)));

        write(all);
        during(journal, () -> replaceInLog("notes.txt", "other.txt"));
        assertThat(log.verify().firstBroken()).isEqualTo(3);

        write(all);
        during(journal, () -> write(List.of(all.get(0), all.get(1), all.get(2), all.get(2))));
        assertThat(log.verify().firstBroken()).as("one added behind").isEqualTo(4);

        write(all);
        during(journal, () -> Files.delete(dir.resolve("events.jsonl")));
        assertThat(log.verify().missing()).as("the log deleted").hasSize(3);
    }

    @Test
    void aLogWhoseLastLineIsRepairedOrBreaksOffDuringTheCheckIsCheckedAgain() throws Exception {
        final Kept journal = new Kept();
        final EventLog log = brokenOff(journal);

        during(journal, () -> said(() -> ended(log)));
        assertThat(holding(log).lines()).as("cut off, and the next one written").isEqualTo(4);

        final List<EventLog.Anchored> before = List.copyOf(journal.hashes);
        journal.reading =
                () -> {
                    killed(log, journal, Step.AFTER_THE_LINE);
                    torn(20);
                    return before;
                };
        assertThat(holding(log).lines()).as("broke off behind the journal's back").isEqualTo(4);
    }

    /** Harm: a log somebody goes on changing keeps the check running, or has it pass. */
    @Test
    void aLogChangedAtEachReadIsSaidToBeAfterThreeMoreTries() throws Exception {
        final Kept journal = new Kept();
        final EventLog log = threeEvents(journal);
        final List<Integer> reads = new ArrayList<>();
        journal.reading =
                new java.util.concurrent.Callable<>() {
                    @Override
                    public List<EventLog.Anchored> call() throws Exception {
                        reads.add(reads.size());
                        journal.reading = this;
                        Files.writeString(dir.resolve("events.jsonl"), "changed " + reads.size());
                        return List.copyOf(journal.hashes);
                    }
                };

        assertThatThrownBy(log::verify)
                .isInstanceOf(java.io.IOException.class)
                .hasMessageContaining("changed while it was checked");
        assertThat(reads).hasSize(4);
    }

    /** What happens to the log while the journal is read the next time. */
    private static void during(
            final Kept journal,
            final org.assertj.core.api.ThrowableAssert.ThrowingCallable change) {
        journal.reading =
                () -> {
                    try {
                        change.call();
                    } catch (Throwable ex) {
                        throw new IllegalStateException(ex);
                    }
                    return List.copyOf(journal.hashes);
                };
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

    private EventLog.Journal journal(final FakeCommandRunner runner) {
        return new EventLog.Journal(
                runner, dir.resolve("events.jsonl"), () -> LimitFactors.parse("machines=2"));
    }

    /** Appends an event whose writer ends at a step. */
    private static void killed(final EventLog log, final Kept journal, final Step step) {
        journal.ending = step;
        assertThatThrownBy(() -> log.append(EventLog.REJECTED, "uc", "fix", "killed at " + step))
                .isInstanceOf(Ended.class);
    }

    private List<String> logged() throws Exception {
        return Files.readAllLines(dir.resolve("events.jsonl"));
    }

    private void write(final List<String> lines) throws Exception {
        Files.write(dir.resolve("events.jsonl"), lines, StandardCharsets.UTF_8);
    }

    private static EventLog.Verification holding(final EventLog log) throws Exception {
        final EventLog.Verification verified = log.verify();
        assertThat(verified.holds()).as(verified.toString()).isTrue();
        return verified;
    }

    /** Harm: one killed command, and the log says for good that somebody changed it. */
    @ParameterizedTest
    @EnumSource(Step.class)
    void aKilledWriterNeverMakesTheLogFailNorDoesTheNextLine(final Step step) throws Exception {
        final Kept journal = new Kept();
        final EventLog log = threeEvents(journal);

        killed(log, journal, step);

        final EventLog.Verification verified = holding(log);
        assertThat(verified.lines()).isEqualTo(step == Step.AFTER_THE_LINE ? 4 : 3);
        assertThat(verified.unfinished())
                .extracting(EventLog.Unfinished::line)
                .as("the hand-overs said to be unfinished, by their line")
                .isEqualTo(
                        switch (step) {
                            case BEFORE_ALL -> List.of();
                            case BEFORE_THE_LINE -> List.of(0);
                            case AFTER_THE_LINE -> List.of(4);
                        });

        ended(log);
        killed(log, journal, step);
        ended(log);

        assertThat(holding(log).unfinished()).hasSize(step == Step.BEFORE_ALL ? 0 : 2);
    }

    /** Harm: whoever adds a line has it pass for one whose writer was killed. */
    @Test
    void anAddedLineIsNamedBesideOneWhoseWriterWasKilled() throws Exception {
        final Kept journal = new Kept();
        final EventLog log = threeEvents(journal);
        killed(log, journal, Step.AFTER_THE_LINE);
        killed(log, journal, Step.BEFORE_THE_LINE);
        holding(log);

        new EventLog(dir.resolve("events.jsonl"), new Kept())
                .append(EventLog.APPROVED, "uc", "fix", "added by hand");

        final EventLog.Verification verified = log.verify();
        assertThat(verified.firstBroken()).as("its chain is right").isZero();
        assertThat(verified.notAnchored()).containsExactly(5);
        assertThat(verified.unfinished())
                .extracting(EventLog.Unfinished::line)
                .containsExactly(4, 0);
        assertThat(verified.holds()).isFalse();
    }

    @Test
    void aLineWhoseWriterWasKilledIsNamedWhenItIsChanged() throws Exception {
        final Kept journal = new Kept();
        final EventLog log = threeEvents(journal);
        killed(log, journal, Step.AFTER_THE_LINE);

        replaceInLog("killed at", "done at");

        assertThat(log.verify().firstBroken()).isEqualTo(4);
        assertThat(log.verify().holds()).isFalse();
    }

    @Test
    void aRemovedLineIsNamedInTheMiddleAndAtTheEnd() throws Exception {
        final Kept journal = new Kept();
        final EventLog log = threeEvents(journal);
        final List<String> all = logged();

        write(List.of(all.get(0), all.get(2)));
        assertThat(log.verify().missing()).containsExactly((String) hashIn(all.get(1)));
        assertThat(log.verify().firstBroken()).isEqualTo(2);

        write(all.subList(0, 2));
        assertThat(log.verify().missing()).containsExactly((String) hashIn(all.get(2)));
        assertThat(log.verify().unfinished()).isEmpty();
        assertThat(log.verify().holds()).isFalse();
    }

    private static Object hashIn(final String line) {
        return ((Map<?, ?>) Json.parse(line)).get("hash");
    }

    /** Harm: two lines whose writers were killed vanish together and only a note is left. */
    @Test
    void aRemovedLineIsNamedWhereALaterWriteWentOnFromItThoughBothWritersWereKilled()
            throws Exception {
        final Kept journal = new Kept();
        final EventLog log = threeEvents(journal);
        killed(log, journal, Step.AFTER_THE_LINE);
        killed(log, journal, Step.AFTER_THE_LINE);
        holding(log);
        final List<String> all = logged();

        write(all.subList(0, 3));

        final EventLog.Verification verified = log.verify();
        assertThat(verified.missing()).containsExactly((String) hashIn(all.get(3)));
        assertThat(verified.unfinished())
                .extracting(EventLog.Unfinished::hash)
                .containsExactly((String) hashIn(all.get(4)));
        assertThat(verified.holds()).isFalse();
    }

    @Test
    void aLogWhoseHashesWereOnlyTakenAfterTheirLinesHoldsAndGoesOn() throws Exception {
        final Kept journal = new Kept();
        final EventLog log = threeEvents(journal);
        journal.hashes.removeIf(each -> each.previous() != null);
        assertThat(journal.hashes).hasSize(3);

        assertThat(holding(log).unfinished()).isEmpty();
        ended(log);
        assertThat(holding(log).unfinished()).isEmpty();
    }

    /** Cuts bytes off the log's end, as a write that a kill broke off leaves it. */
    private void torn(final int bytes) throws Exception {
        final Path file = dir.resolve("events.jsonl");
        final byte[] all = Files.readAllBytes(file);
        Files.write(file, java.util.Arrays.copyOf(all, all.length - bytes));
    }

    /** Harm: a line broken off within a character stops the check, the listing and the export. */
    @Test
    void aLineThatBrokeOffWithinACharacterHoldsIsCutOffAndSaid() throws Exception {
        final Kept journal = new Kept();
        final EventLog log = threeEvents(journal);
        journal.ending = Step.AFTER_THE_LINE;
        assertThatThrownBy(() -> log.append(EventLog.REJECTED, "uc", "fix", "caf\u00e9"))
                .isInstanceOf(Ended.class);
        final byte[] all = Files.readAllBytes(dir.resolve("events.jsonl"));
        int within = all.length - 1;
        while (all[within] != (byte) 0xa9) {
            within--;
        }
        torn(all.length - within);

        final EventLog.Verification verified = holding(log);
        assertThat(verified.lines()).isEqualTo(3);
        assertThat(verified.unfinished()).extracting(EventLog.Unfinished::line).containsExactly(0);
        assertThat(log.after(0)).as("what is exported").hasSize(3);
        assertThat(log.entries(null).getLast()).containsEntry("kind", EventLog.UNREADABLE);

        final String said = said(() -> ended(log));

        assertThat(said).contains("the event log ended in").contains("cut off");
        assertThat(log.after(3))
                .extracting(entry -> entry.get("kind"))
                .containsExactly(EventLog.RUN_ENDED);
        assertThat(holding(log).lines()).isEqualTo(4);
    }

    @Test
    void aWholeLineWithoutItsEndGetsItFromTheNextWrite() throws Exception {
        final Kept journal = new Kept();
        final EventLog log = threeEvents(journal);
        killed(log, journal, Step.AFTER_THE_LINE);
        torn(1);
        assertThat(holding(log).lines()).isEqualTo(4);

        final String said = said(() -> ended(log));

        assertThat(said).isEmpty();
        assertThat(log.after(3))
                .extracting(entry -> entry.get("kind"))
                .containsExactly(EventLog.REJECTED, EventLog.RUN_ENDED);
        assertThat(holding(log).lines()).isEqualTo(5);
    }

    /** Harm: what is added without a line end passes for a write that broke off, or vanishes. */
    @Test
    void anAddedWholeLineWithoutItsEndStaysAFaultAfterTheNextWrite() throws Exception {
        final Kept journal = new Kept();
        final EventLog log = threeEvents(journal);
        final Path file = dir.resolve("events.jsonl");
        new EventLog(file, new Kept()).append(EventLog.APPROVED, "uc", "fix", "added by hand");
        torn(1);
        assertThat(log.verify().notAnchored()).containsExactly(4);

        assertThat(said(() -> ended(log))).isEmpty();

        assertThat(Files.readString(file)).contains("added by hand");
        assertThat(log.verify().notAnchored()).containsExactly(4);
        assertThat(log.verify().holds()).isFalse();
    }

    /** Harm: a fragment nobody began to write is cut off, and the check then finds nothing. */
    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void anAddedFragmentStaysAFaultAfterTheNextWriteEvenWithinACharacter(final int cut)
            throws Exception {
        final Kept journal = new Kept();
        final EventLog log = threeEvents(journal);
        Files.writeString(
                dir.resolve("events.jsonl"),
                "{\"at\":\"caf\u00e9",
                java.nio.file.StandardOpenOption.APPEND);
        torn(cut);
        assertThat(log.verify().firstBroken()).isEqualTo(4);

        assertThat(said(() -> ended(log))).contains("the event log ended in").contains("stay");
        ended(log);

        assertThat(log.verify().firstBroken()).isEqualTo(4);
        assertThat(log.verify().holds()).isFalse();
        assertThat(log.after(0))
                .extracting(entry -> entry.get("kind"))
                .containsExactly(
                        EventLog.APPROVED,
                        EventLog.CLEARANCE,
                        EventLog.HAND_IN,
                        EventLog.UNREADABLE,
                        EventLog.RUN_ENDED,
                        EventLog.RUN_ENDED);
    }

    /** Leaves a line that broke off behind the three events, its hash begun in the journal. */
    private EventLog brokenOff(final Kept journal) throws Exception {
        final EventLog log = threeEvents(journal);
        killed(log, journal, Step.AFTER_THE_LINE);
        torn(20);
        return log;
    }

    @Test
    void aBrokenOffLineStaysWhereTheJournalCannotBeRead() throws Exception {
        final Kept journal = new Kept();
        final EventLog log = brokenOff(journal);
        journal.unreadable = true;

        assertThat(said(() -> ended(log))).contains("stay");

        journal.unreadable = false;
        assertThat(log.verify().firstBroken()).isEqualTo(4);
    }

    /** Harm: the end of another file is cut off where the log is a link to it. */
    @Test
    void nothingIsCutWhereTheLogIsALink() throws Exception {
        final Path other = Files.writeString(dir.resolve("other.txt"), "a note without an end");
        Files.createSymbolicLink(dir.resolve("events.jsonl"), other);
        final Kept journal = new Kept();
        final EventLog log = new EventLog(dir.resolve("events.jsonl"), journal);
        journal.hashes.add(new EventLog.Anchored("aa11", java.time.Instant.now(), ""));

        ended(log);

        assertThat(Files.readAllLines(other)).hasSize(2).first().isEqualTo("a note without an end");
        assertThat(log.after(0)).last().asString().contains(EventLog.RUN_ENDED);
    }

    /** Harm: the whole log is deleted once the journal dropped its lines' own hashes. */
    @Test
    void aDeletedLogIsNamedByTheHashABegunWriteWentOnFrom() throws Exception {
        final Kept journal = new Kept();
        final EventLog log = threeEvents(journal);
        killed(log, journal, Step.BEFORE_THE_LINE);
        final String last = String.valueOf(lineOf(3).get("hash"));
        journal.hashes.subList(0, journal.hashes.size() - 1).clear();
        assertThat(log.verify().missing()).as("while the log stands").isEmpty();

        Files.delete(dir.resolve("events.jsonl"));

        assertThat(log.verify().missing()).containsExactly(last);
        assertThat(log.verify().holds()).isFalse();
        ended(log);
        assertThat(log.verify().missing()).as("after the next write").containsExactly(last);
        assertThat(log.verify().holds()).isFalse();
    }

    /** Harm: a stop of every task waits minutes for a journal that is read slowly. */
    @Test
    void aRepairWaitsNoLongerForTheJournalThanAHandOver() throws Exception {
        brokenOff(new Kept());
        final FakeCommandRunner runner = new FakeCommandRunner().timingOut("journalctl");
        final EventLog log = new EventLog(dir.resolve("events.jsonl"), journal(runner));

        said(() -> ended(log));

        assertThat(runner.only("journalctl").timeout())
                .as("five seconds, times the factor for this machine")
                .isEqualTo(java.time.Duration.ofSeconds(10));
        assertThat(log.after(0)).last().asString().contains(EventLog.RUN_ENDED);
    }

    @Test
    void aWholeLineGetsItsEndWithoutTheJournal() throws Exception {
        threeEvents(new Kept());
        torn(1);
        final FakeCommandRunner runner = new FakeCommandRunner();

        ended(new EventLog(dir.resolve("events.jsonl"), journal(runner)));

        assertThat(runner.lines()).isNotEmpty().noneMatch(line -> line.contains("journalctl"));
        assertThat(logged()).hasSize(4);
    }

    /** Harm: one kill, and a log too large for the memory takes no event any more. */
    @Test
    void aBrokenOffLineIsCutFromALogLargerThanWhatCanBeReadAtOnce() throws Exception {
        final Kept journal = new Kept();
        final EventLog log = brokenOff(journal);
        final Path file = dir.resolve("events.jsonl");
        final byte[] end = Files.readAllBytes(file);
        final long hole = 3L * 1024 * 1024 * 1024;
        try (java.nio.channels.FileChannel channel =
                java.nio.channels.FileChannel.open(
                        file,
                        java.nio.file.StandardOpenOption.WRITE,
                        java.nio.file.StandardOpenOption.TRUNCATE_EXISTING,
                        java.nio.file.StandardOpenOption.SPARSE)) {
            channel.write(java.nio.ByteBuffer.wrap(new byte[] {'\n'}), hole - 1);
            channel.write(java.nio.ByteBuffer.wrap(end), hole);
        }

        assertThat(said(() -> ended(log))).contains("cut off");

        try (java.nio.channels.FileChannel channel = java.nio.channels.FileChannel.open(file)) {
            final java.nio.ByteBuffer read =
                    java.nio.ByteBuffer.allocate((int) (channel.size() - hole));
            channel.read(read, hole);
            assertThat(new String(read.array(), StandardCharsets.UTF_8).lines())
                    .hasSize(4)
                    .last()
                    .asString()
                    .contains("\"number\":4")
                    .contains(EventLog.RUN_ENDED);
        }
    }

    /** Harm: the journal and the disk both fail, and only the disk is said. */
    @Test
    void aFirstHandOverThatFailsIsSaidThoughTheLineCannotBeWritten() throws Exception {
        final Kept journal = new Kept();
        journal.refusing = true;
        final EventLog log =
                new EventLog(Files.createDirectory(dir.resolve("events.jsonl")), journal);

        final String said =
                said(
                        () ->
                                assertThatThrownBy(() -> ended(log))
                                        .isInstanceOf(java.io.IOException.class));

        assertThat(said.lines()).singleElement().asString().contains("before").contains("refused");
    }

    /** Runs something and returns what it said on standard error. */
    private static String said(final org.assertj.core.api.ThrowableAssert.ThrowingCallable run)
            throws Exception {
        final java.io.PrintStream before = System.err;
        final java.io.ByteArrayOutputStream said = new java.io.ByteArrayOutputStream();
        System.setErr(new java.io.PrintStream(said, true, StandardCharsets.UTF_8));
        try {
            run.call();
        } catch (Throwable ex) {
            throw new AssertionError(ex);
        } finally {
            System.setErr(before);
        }
        return said.toString(StandardCharsets.UTF_8);
    }

    /** Harm: nobody learns that the journal does not take what the check needs. */
    @Test
    void aHandOverThatFailsIsSaidOnceWithTheLoggersWordsAndTheEventIsWritten() throws Exception {
        final FakeCommandRunner runner = new FakeCommandRunner();
        runner.failing("logger", 1, "logger: no journal here\n");
        final EventLog log = new EventLog(dir.resolve("events.jsonl"), journal(runner));

        final String said = said(() -> log.append(EventLog.APPROVED, "uc", "fix", "onto main"));

        assertThat(said.lines())
                .singleElement()
                .asString()
                .contains("'approved'")
                .contains("logger ended with 1: logger: no journal here");
        assertThat(logged()).hasSize(1);
    }

    /** Harm: a stop of every task waits minutes for a journal that hangs. */
    @Test
    void aHandOverThatHangsIsEndedSoonAndSaid() throws Exception {
        final FakeCommandRunner runner = new FakeCommandRunner().timingOut("logger");
        final EventLog log = new EventLog(dir.resolve("events.jsonl"), journal(runner));

        final String said = said(() -> log.append(EventLog.APPROVED, "uc", "fix", "onto main"));

        assertThat(said.lines()).singleElement().asString().contains("Timed out after 10 s");
        assertThat(runner.invocations())
                .hasSize(2)
                .extracting(Command::timeout)
                .as("five seconds, times the factor for this machine")
                .containsOnly(java.time.Duration.ofSeconds(10));
        assertThat(logged()).hasSize(1);
    }

    @Test
    void theJournalTakesABegunHashWithTheOneBeforeItAndReadsItBack() throws Exception {
        final FakeCommandRunner runner = new FakeCommandRunner();
        final EventLog.Journal journal = journal(runner);
        runner.answering(
                "journalctl",
                "{\"PORELO_EVENT_BEGUN\":\"aa11\",\"PORELO_EVENT_PREVIOUS\":\"\","
                        + "\"__REALTIME_TIMESTAMP\":\"1793156300896974\"}\n"
                        + "{\"PORELO_EVENT_HASH\":\"aa11\","
                        + "\"__REALTIME_TIMESTAMP\":\"1793156300996974\"}\n");

        assertThat(journal.begin("bb22", "aa11", EventLog.APPROVED)).isNull();

        assertThat(runner.only("logger").input())
                .contains("PORELO_EVENT_BEGUN=bb22\nPORELO_EVENT_PREVIOUS=aa11\n")
                .contains("PORELO_EVENT_LOG=")
                .as("an earlier Porelo reads it as no line written")
                .doesNotContain("PORELO_EVENT_HASH");
        assertThat(journal.anchored())
                .extracting(EventLog.Anchored::hash, EventLog.Anchored::previous)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("aa11", ""),
                        org.assertj.core.groups.Tuple.tuple("aa11", null));
        assertThat(runner.only("journalctl").arguments())
                .contains("PORELO_EVENT_HASH,PORELO_EVENT_BEGUN,PORELO_EVENT_PREVIOUS");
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
