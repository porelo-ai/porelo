package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.core.process.ProcessStarts;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link StartsUnderWay} over a clock and processes of their own. */
@Timeout(60)
class StartsUnderWayTest {

    private static final String SECRET = "made-up-value-of-a-vault";

    @TempDir Path dir;

    private volatile Instant now = Instant.parse("2026-11-12T10:00:00Z");

    private volatile boolean gone;

    private final StringWriter warned = new StringWriter();

    // Harm: a start shows nowhere until its container exists.
    @Test
    void aStartIsListedFromItsAcceptanceUntilItsTaskIsUp() {
        final StartsUnderWay starts = starts();
        final StartUnderWay start = starts.begin(described("t1", ""));

        assertThat(starts().list())
                .singleElement()
                .satisfies(
                        entry -> {
                            assertThat(entry.id()).isEqualTo(start.id());
                            assertThat(entry.state()).isEqualTo(StartEntry.State.STARTING);
                            assertThat(entry.step().step())
                                    .as("taking the project is getting a repository")
                                    .isEqualTo(StartStep.Step.SOURCE);
                            assertThat(entry.step().state()).isEqualTo(StartStep.State.STARTED);
                            assertThat(entry.startedAt()).isEqualTo(now);
                        });

        start.step(step(StartStep.State.STARTED, ""));
        start.counted(3, 12);
        start.measured(0.5, 20L, 4);
        assertThat(starts().list().getFirst().secondsLeft(now)).isEqualTo(20);
        assertThat(starts().list().getFirst().secondsLeft(now.plusSeconds(15)))
                .as("goes on while a long step lasts")
                .isEqualTo(5);
        assertThat(starts().list().getFirst().secondsLeft(now.plusSeconds(60)))
                .as("what comes after the step does not pass by waiting for it")
                .isEqualTo(4);
        start.measured(0.25, null, 4);
        start.measured(Double.NaN, -3L, 0);
        start.container("porelo-uc_t1");
        final StartEntry under = starts().list().getFirst();
        assertThat(under.done()).isEqualTo(3);
        assertThat(under.of()).isEqualTo(12);
        assertThat(under.progress()).as("never goes back").isEqualTo(0.5);
        assertThat(under.secondsLeft(now)).isZero();
        assertThat(under.container()).isEqualTo("porelo-uc_t1");

        assertThat(start.handedOver()).isTrue();
        start.failed("start_failed", 70, List.of("too late"));
        start.over();
        assertThat(starts().list()).isEmpty();
        assertThat(starts().find(start.id()))
                .hasValueSatisfying(
                        entry -> {
                            assertThat(entry.state()).isEqualTo(StartEntry.State.SUCCEEDED);
                            assertThat(entry.exitCode()).isZero();
                        });
    }

    // Harm: a waiting terminal finds no end, or the ended ones fill the folder for good.
    @Test
    void anEndedStartIsReadableForTenMinutesAndThenDeletedByTheNextWriter() {
        final StartUnderWay start = starts().begin(described("t1", ""));
        start.handedOver();

        now = now.plus(Duration.ofMinutes(9));
        starts().begin(described("t2", "")).handedOver();
        assertThat(starts().find(start.id())).isPresent();

        now = now.plus(Duration.ofMinutes(1));
        starts().begin(described("t3", "")).handedOver();
        assertThat(starts().find(start.id())).isEmpty();
        assertThat(files()).noneMatch(file -> file.contains(start.id()));
    }

    // Harm: a start whose process was killed is shown as starting for good.
    @Test
    void aStartWhoseProcessIsGoneHasFailed() {
        final StartUnderWay start = starts().begin(described("t1", ""));
        start.step(step(StartStep.State.STARTED, ""));

        gone = true;

        assertThat(starts().list())
                .singleElement()
                .satisfies(
                        entry -> {
                            assertThat(entry.state()).isEqualTo(StartEntry.State.FAILED);
                            assertThat(entry.reason()).isEqualTo("start_failed");
                            assertThat(entry.exitCode()).isEqualTo(70);
                            assertThat(entry.step()).isNotNull();
                            assertThat(entry.step().state()).isEqualTo(StartStep.State.FAILED);
                            assertThat(entry.step().cause()).contains("ended before the start did");
                        });
    }

    // Harm: the person never learns why, since a refusal before the first step leaves nothing.
    @Test
    void aRefusedStartKeepsItsReasonAndNamedErrorForADayFromItsFailure() {
        final StartUnderWay start = starts().begin(described("t1", ""));
        now = now.plus(Duration.ofHours(2));
        start.refused("ProjectNotFound", Map.of("project", "uc"), "no project uc");
        start.over();

        final StartEntry failed = starts().list().getFirst();
        assertThat(failed.step().step()).isEqualTo(StartStep.Step.SOURCE);
        assertThat(failed.step().state()).isEqualTo(StartStep.State.FAILED);
        assertThat(failed.detail()).containsExactly("no project uc");
        assertThat(failed.refusal())
                .isEqualTo(new StartEntry.Refusal("ProjectNotFound", Map.of("project", "uc")));

        now = now.plus(Duration.ofHours(24)).minusSeconds(1);
        assertThat(starts().list()).hasSize(1);
        now = now.plusSeconds(1);
        assertThat(starts().list()).isEmpty();
    }

    // Harm: a start that ended without a word counts as one that went well.
    @Test
    void aStartThatEndsWithoutSayingHowHasFailed() {
        starts().begin(described("t1", "")).close();

        assertThat(starts().list())
                .singleElement()
                .extracting(StartEntry::state, StartEntry::reason)
                .containsExactly(StartEntry.State.FAILED, "start_failed");
    }

    // Harm: the failure somebody got past still stands there; or another project's one goes.
    @Test
    void theNextStartOfTheSameTaskOrCallerKeyTakesAFailedOnesPlace() {
        final StartUnderWay task = failed("uc", "t1", "");
        final StartUnderWay key = failed("uc", "t2", "k");
        final StartUnderWay other = failed("uc", "t3", "");
        final StartUnderWay elsewhere = failed("else", "t1", "k");

        starts().begin(new StartEntry.Described("uc", "t1", "", "", "SHELL", "k")).handedOver();

        assertThat(starts().list())
                .extracting(StartEntry::id)
                .containsExactly(other.id(), elsewhere.id());
        assertThat(List.of(task, key))
                .allSatisfy(
                        start ->
                                assertThat(starts().find(start.id()))
                                        .hasValueSatisfying(
                                                entry ->
                                                        assertThat(entry.exitCode())
                                                                .isEqualTo(70)));
    }

    // Harm: an old start fails late and stands beside the task that a newer one brought up.
    @Test
    void aFailureOlderThanAnAcceptedStartOfItsTaskIsNeverListed() {
        final StartUnderWay old = starts().begin(described("t1", ""));
        final StartUnderWay newer = starts().begin(described("t1", ""));
        newer.handedOver();
        now = now.plus(Duration.ofMinutes(11));
        starts().begin(described("t2", "")).handedOver();

        old.over();

        assertThat(starts().list()).isEmpty();
        assertThat(starts().find(old.id()))
                .hasValueSatisfying(
                        entry -> assertThat(entry.state()).isEqualTo(StartEntry.State.FAILED));
    }

    // Harm: why one assistant did not start goes from the list as another one is started.
    @Test
    void aStartWithoutANameReplacesTheFailureOfItsOwnCallerKeyAlone() {
        final StartUnderWay mine = failed("uc", "", "k1");
        final StartUnderWay other = failed("uc", "", "k2");

        final StartUnderWay again = starts().begin(described("", "k1"));

        assertThat(starts().list())
                .extracting(StartEntry::id)
                .containsExactly(other.id(), again.id())
                .doesNotContain(mine.id());
    }

    // Harm: a start got past its failure, which stands beside the running task for a day.
    @Test
    void aStartThatIsNamedLaterTakesTheFailureOfThatTaskAway() {
        failed("uc", "t1", "k1");
        final StartUnderWay start = starts().begin(described("", "k2"));

        start.named("t1");

        assertThat(starts().list())
                .singleElement()
                .extracting(StartEntry::id, entry -> entry.described().display())
                .containsExactly(start.id(), "t1");
    }

    // Harm: why a start failed is lost for a leftover beside its record.
    @Test
    void anEndThatIsWrittenStaysThoughItsStopRequestCannotGo() throws Exception {
        final StartUnderWay start = starts().begin(described("t1", ""));
        // What lies there is a request too, which must not end the start first.
        start.settle();
        Files.createDirectories(folder().resolve(start.id() + ".stop").resolve("in-the-way"));

        start.failed("start_failed", 70, List.of("the disk is full"));
        start.over();

        assertThat(starts().find(start.id()))
                .hasValueSatisfying(
                        entry -> assertThat(entry.detail()).containsExactly("the disk is full"));
    }

    // Harm: a start that learns its task late hides the failure of one accepted after it.
    @Test
    void aStartThatLearnsItsTaskKeepsItsPlaceInTheOrder() {
        final StartUnderWay old = starts().begin(described("", ""));
        final StartUnderWay newer = failed("uc", "t1", "");

        old.accepted(described("t1", ""));

        assertThat(starts().list())
                .extracting(StartEntry::id)
                .containsExactly(old.id(), newer.id());
    }

    // Harm: a value of the vault typed for a name lies readable in the record.
    @Test
    void aSecretTypedForANameIsNotWritten() throws Exception {
        starts().begin(new StartEntry.Described("uc", SECRET, SECRET, SECRET, "SHELL", ""));

        assertNoSecret();
    }

    // Harm: a start shows another name than its task, so a person takes them for two.
    @Test
    void aReadableNameIsListedAsItWasGiven() {
        final String given = "Analysis \uD83D\uDC69\u200D\uD83D\uDCBB ";
        starts().begin(new StartEntry.Described("uc", "t1", given, "", "SHELL", ""));

        assertThat(starts().list().getFirst().described().display()).isEqualTo(given);
    }

    // Harm: a refusal the person answered stands there as a failed start.
    @Test
    void aStartAcceptedAnewKeepsItsIdAndNoFailure() {
        final StartUnderWay start = starts().begin(described("", ""), StartStep.Step.CHECKOUT);
        assertThat(starts().list().getFirst().step().step()).isEqualTo(StartStep.Step.CHECKOUT);
        start.step(step(StartStep.State.FAILED, "answer this"));
        start.failed("start_failed", 70, List.of("answer this"));

        start.accepted(described("t1", ""));

        assertThat(starts().list().getFirst().step())
                .as("the first step again, nothing of the attempt before")
                .isEqualTo(
                        new StartStep(
                                StartStep.Step.CHECKOUT, StartStep.State.STARTED, "", "", ""));

        assertThat(starts().list())
                .singleElement()
                .extracting(StartEntry::id, entry -> entry.described().task())
                .containsExactly(start.id(), "t1");
        start.handedOver();
        assertThat(starts().list()).isEmpty();
    }

    // Harm: one broken file hides every start, or a record nobody can judge leads to an act.
    @Test
    void aRecordThatIsNoneIsPassedOverAndLeftAlone() throws Exception {
        final StartUnderWay start = starts().begin(described("t1", ""));
        final Path good = folder().resolve(start.id() + ".json");
        final String text = Files.readString(good);
        final List<String> bad =
                List.of(
                        "{",
                        "[]",
                        text.replace("\"version\":1", "\"version\":2"),
                        text.replaceAll("\"processStart\":\"[^\"]*\"", "\"processStart\":\"\""),
                        text.replaceAll("\"pid\":[0-9]+", "\"pid\":0"),
                        text);
        for (int each = 0; each < bad.size(); each++) {
            Files.writeString(
                    folder().resolve(String.valueOf(each).repeat(32) + ".json"), bad.get(each));
        }
        assertThat(bad.subList(2, 5)).as("each is changed").doesNotContain(text);

        assertThat(starts().list()).extracting(StartEntry::id).containsExactly(start.id());
        assertThat(starts().stop("2".repeat(32)).outcome())
                .isEqualTo(StartsUnderWay.Outcome.ALREADY_OVER);
        starts().begin(described("t2", "")).handedOver();
        assertThat(files()).contains("2".repeat(32) + ".json").noneMatch(f -> f.endsWith(".stop"));
        start.over();
    }

    // Harm: another account of the machine reads what is started, or a secret lies on the disk.
    @Test
    void noSecretIsWrittenInAnyFieldAndTheOwnerAloneReads() throws Exception {
        final String address = "https://user:" + SECRET + "@forge.example/r.git";
        final StartUnderWay start = starts().begin(described("t1", ""));
        start.step(
                new StartStep(
                        StartStep.Step.CHECKOUT,
                        StartStep.State.STARTED,
                        "fetching " + SECRET,
                        "git " + address,
                        "",
                        "",
                        "/work/" + SECRET));
        assertNoSecret();
        start.step(step(StartStep.State.FAILED, "refused " + SECRET));
        assertNoSecret();
        start.failed(
                "start_failed",
                70,
                List.of("first", "could not read " + address),
                new StartEntry.Refusal(
                        "Named",
                        Map.of("a", SECRET, "b", List.of(SECRET), "c", Map.of("d", SECRET))));
        start.over();
        assertNoSecret();

        assertThat(starts().list().getFirst().detail())
                .hasSize(2)
                .last()
                .asString()
                .contains("forge.example/r.git")
                .doesNotContain("user");
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(folder())))
                .isEqualTo("rwx------");
        assertThat(
                        PosixFilePermissions.toString(
                                Files.getPosixFilePermissions(
                                        folder().resolve(start.id() + ".json"))))
                .isEqualTo("rw-------");
    }

    // Harm: Stop does nothing for a start of another terminal, or leaves it half made.
    @Test
    void aStopIsHeardByTheProcessThatStartsAndAnsweredOnceItEnded() throws Exception {
        final CountDownLatch began = new CountDownLatch(1);
        final CompletableFuture<String> id = new CompletableFuture<>();
        final Thread starting =
                Thread.ofPlatform()
                        .start(
                                () -> {
                                    try (StartUnderWay start =
                                            starts().begin(described("t1", ""))) {
                                        id.complete(start.id());
                                        began.countDown();
                                        Thread.sleep(Duration.ofSeconds(50));
                                    } catch (final InterruptedException ex) {
                                        // Called off.
                                    }
                                });
        assertThat(began.await(20, TimeUnit.SECONDS)).isTrue();

        assertThat(starts().stop(id.get()).outcome()).isEqualTo(StartsUnderWay.Outcome.STOPPED);

        starting.join();
        assertThat(starts().list()).isEmpty();
        assertThat(starts().stop(id.get()).outcome())
                .isEqualTo(StartsUnderWay.Outcome.ALREADY_OVER);
        assertThat(files()).as("no request is left").noneMatch(file -> file.endsWith(".stop"));
    }

    // Harm: Stop says stopped while a task of the start still runs.
    @Test
    void aStopThatLeavesSomethingBehindSaysWhat() throws Exception {
        final StartUnderWay start = starts().begin(described("t2", ""));
        start.callOff();
        start.leftOver("porelo-uc_t2 may still run");
        final CompletableFuture<StartsUnderWay.Stopping> stop =
                CompletableFuture.supplyAsync(
                        () -> {
                            try {
                                return starts().stop(start.id());
                            } catch (final IOException | InterruptedException ex) {
                                throw new IllegalStateException(ex);
                            }
                        });
        while (files().stream().noneMatch(file -> file.endsWith(".stop"))) {
            Thread.onSpinWait();
        }
        start.over();

        assertThat(stop.get(20, TimeUnit.SECONDS))
                .isEqualTo(
                        new StartsUnderWay.Stopping(
                                StartsUnderWay.Outcome.NOT_STOPPED, "porelo-uc_t2 may still run"));
        assertThat(starts().list().getFirst().reason()).isEqualTo("start_stopped");
    }

    // Harm: the caller waits for good on a start that does not hear; or a settled start is cut.
    @Test
    void aStartThatDoesNotEndInTimeIsSaidAndASettledOneIsNotInterrupted() throws Exception {
        final StartUnderWay start = starts().begin(described("t1", ""));
        start.settle();

        final StartsUnderWay.Stopping late = starts().stop(start.id(), Duration.ZERO);

        assertThat(late.outcome()).isEqualTo(StartsUnderWay.Outcome.NOT_STOPPED);
        assertThat(late.detail()).contains("stop it again");
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
        assertThat(start.handedOver()).isTrue();
        assertThat(starts().stop(start.id()).outcome())
                .isEqualTo(StartsUnderWay.Outcome.ALREADY_OVER);
    }

    // Harm: a path of the caller's making is read or written.
    @Test
    void anIdThatIsNoneIsAlreadyOverAndLeavesNoFile() throws Exception {
        for (final String id : List.of("", "../x", "A".repeat(32), "0".repeat(32))) {
            assertThat(starts().stop(id).outcome()).isEqualTo(StartsUnderWay.Outcome.ALREADY_OVER);
        }
        assertThat(dir.resolve("state")).doesNotExist();
    }

    // Harm: a stop waits for good on a program that holds the records.
    @Test
    void aStopEndsInTimeWhileAnotherProgramHoldsTheRecords() throws Exception {
        final StartUnderWay start = starts().begin(described("t1", ""));
        // One whose process is gone: whoever lists the starts ends it, under the folder's lock.
        final String dead = "f".repeat(32);
        Files.writeString(
                folder().resolve(dead + ".json"),
                Files.readString(folder().resolve(start.id() + ".json"))
                        .replace(start.id(), dead)
                        .replaceAll("(\"processStart\"\\s*:\\s*)\"[^\"]*\"", "$1\"1\""));
        final CountDownLatch held = new CountDownLatch(1);
        final CountDownLatch done = new CountDownLatch(1);
        final CompletableFuture<Void> holder =
                CompletableFuture.runAsync(() -> holdingTheFolder(held, done));
        held.await();
        final CompletableFuture<StartsUnderWay.Outcome> stop =
                CompletableFuture.supplyAsync(
                        () -> {
                            try {
                                return starts().stop(start.id(), Duration.ofMillis(200)).outcome();
                            } catch (final IOException | InterruptedException ex) {
                                throw new IllegalStateException(ex);
                            }
                        });
        try {
            assertThat(stop.get(20, TimeUnit.SECONDS))
                    .isEqualTo(StartsUnderWay.Outcome.NOT_STOPPED);
        } finally {
            done.countDown();
            holder.join();
        }
    }

    private void holdingTheFolder(final CountDownLatch held, final CountDownLatch done) {
        try {
            FileLocks.holding(
                    folder().resolve(".lock"),
                    () -> {
                        held.countDown();
                        try {
                            return done.await(40, TimeUnit.SECONDS);
                        } catch (final InterruptedException ex) {
                            throw new IOException(ex);
                        }
                    });
        } catch (final IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    // Harm: whoever waits for a start waits for good, as its record never says that it ended.
    @Test
    void aStartWhoseEndCannotBeWrittenLeavesNoRecordThatItGoesOn() throws Exception {
        final StartUnderWay start = starts().begin(described("t1", ""));
        final Path lock = folder().resolve(".lock");
        Files.delete(lock);
        Files.createDirectory(lock);

        start.over();

        assertThat(starts().find(start.id())).isEmpty();
    }

    // Harm: a full disk ends the start itself.
    @Test
    void aStartGoesOnWhereItsRecordCannotBeWrittenAndSaysSoOnce() throws Exception {
        Files.writeString(dir.resolve("state"), "a file where the folder belongs");

        final StartUnderWay start = starts().begin(described("t1", ""));
        start.step(step(StartStep.State.STARTED, ""));

        assertThat(start.handedOver()).isTrue();
        assertThat(warned.toString()).containsOnlyOnce("cannot record the start");
    }

    private StartUnderWay failed(final String project, final String task, final String key) {
        final StartUnderWay start =
                starts().begin(new StartEntry.Described(project, task, "", "", "SHELL", key));
        start.over();
        return start;
    }

    private static StartEntry.Described described(final String task, final String key) {
        return new StartEntry.Described("uc", task, "", "", "SHELL", key);
    }

    private static StartStep step(final StartStep.State state, final String cause) {
        return new StartStep(StartStep.Step.IMAGE, state, "the image", "", cause, "", "");
    }

    private void assertNoSecret() throws IOException {
        for (final String file : files()) {
            assertThat(Files.readString(folder().resolve(file))).as(file).doesNotContain(SECRET);
        }
    }

    private Path folder() {
        return dir.resolve("state/starts");
    }

    private List<String> files() {
        try (Stream<Path> files = Files.list(folder())) {
            return files.map(file -> file.getFileName().toString()).toList();
        } catch (final IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    /** The starts as a process of its own reads them. */
    private StartsUnderWay starts() {
        return new StartsUnderWay(
                new StartsUnderWay.Parts(
                        folder(),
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
                        },
                        new ProcessStarts(
                                path -> {
                                    if (gone && path.endsWith("stat")) {
                                        throw new NoSuchFileException(path.toString());
                                    }
                                    return Files.readString(path);
                                }),
                        LimitFactors.DEFAULT,
                        () -> text -> HelperLogEnd.withheld(text, List.of(SECRET)),
                        new PrintWriter(warned, true)));
    }

    // Harm: an analysis and an assistant stand side by side as two names nobody can tell
    // apart, once each has drawn its key.
    @Test
    void theReadableNameStaysWhenTheKeyNamesTheTask() {
        try (StartUnderWay start =
                starts().begin(
                                new StartEntry.Described(
                                        "uc", "", "Analysis · #728", "", "SHELL", "k"))) {
            assertThat(starts().list().getFirst().described().display())
                    .isEqualTo("Analysis · #728");

            start.named("ahead-0a1b2c3d");

            // Read from its file, as after a restart of the daemon.
            assertThat(starts().list().getFirst().described())
                    .extracting(StartEntry.Described::task, StartEntry.Described::display)
                    .containsExactly("ahead-0a1b2c3d", "Analysis · #728");
        }
    }
}
