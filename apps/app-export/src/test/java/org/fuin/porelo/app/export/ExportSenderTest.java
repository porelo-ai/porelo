package org.fuin.porelo.app.export;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.LongStream;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.telemetry.RecordSender.FinishedSpan;
import org.fuin.porelo.telemetry.RecordSender.LogRecord;
import org.fuin.porelo.telemetry.RecordSender.Total;
import org.fuin.porelo.telemetry.SendAnswer;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What each destination gets of the event log, whatever its collector answers. Harm guarded: a line
 * lost or sent twice, one of another project or with free text that leaves the machine, and one
 * destination that holds up another.
 */
class ExportSenderTest {

    private static final String RUN = "0af7651916cd43dd8448eb211c80319c";

    private static final SendAnswer TAKEN = new SendAnswer.Taken();

    @TempDir Path dir;

    private EventLog log;

    private ExportSettings settings;

    private ExportPositions positions;

    private ExportSender sender;

    private long nanos;

    private int sends;

    private final Map<String, Function<List<LogRecord>, SendAnswer>> collectors = new HashMap<>();

    private final Map<String, List<LogRecord>> got = new HashMap<>();

    private final List<String> said = new ArrayList<>();

    @BeforeEach
    void open() {
        log =
                new EventLog(
                        dir.resolve("events.jsonl"),
                        new EventLog.Anchor() {
                            @Override
                            public String begin(
                                    final String hash, final String previous, final String kind) {
                                return null;
                            }

                            @Override
                            public String send(final String hash, final String kind) {
                                return null;
                            }

                            @Override
                            public List<EventLog.Anchored> anchored() {
                                return List.of();
                            }
                        });
        settings = new ExportSettings(dir.resolve("settings.json"));
        positions = new ExportPositions(dir.resolve("positions.json"));
        sender = porelod();
    }

    private ExportSender porelod() {
        return new ExportSender(
                new ExportSender.Parts(
                        log,
                        dir.resolve("events.jsonl"),
                        settings,
                        positions,
                        this::collector,
                        LimitFactors.DEFAULT,
                        () -> nanos,
                        said::add));
    }

    /** The collector of a destination, which takes every span and total. */
    private ExportCollector collector(final ExportDestination destination) {
        return new ExportCollector() {
            @Override
            public SendAnswer logs(final List<LogRecord> batch, final Duration within) {
                sends++;
                final SendAnswer answer = collectors.get(destination.id()).apply(batch);
                if (answer instanceof SendAnswer.Taken) {
                    got.get(destination.id()).addAll(batch);
                }
                return answer;
            }

            @Override
            public SendAnswer spans(final List<FinishedSpan> batch, final Duration within) {
                return TAKEN;
            }

            @Override
            public SendAnswer totals(final List<Total> batch, final Duration within) {
                return TAKEN;
            }
        };
    }

    private void destination(
            final String id,
            final Set<ExportKind> kinds,
            final Function<List<LogRecord>, SendAnswer> collector)
            throws IOException {
        settings.add(
                new ExportDestination(
                        id,
                        URI.create("http://" + id + ".example.org:4318"),
                        kinds,
                        Set.of("alpha"),
                        ExportMark.NONE,
                        Instant.EPOCH));
        collectors.put(id, collector);
        got.put(id, new ArrayList<>());
    }

    private void started(final int lines) throws IOException {
        for (int i = 0; i < lines; i++) {
            log.append(
                    EventLog.RUN_STARTED,
                    "alpha",
                    "porelo-alpha_one",
                    "run started",
                    RUN,
                    Map.of());
        }
    }

    /** Passes until nothing more is to do at once. */
    private void run() {
        for (int i = 0; sender.pass(); i++) {
            assertThat(i).as("passes without an end").isLessThan(5000);
        }
    }

    private void later(final int seconds) {
        nanos += Duration.ofSeconds(seconds).toNanos();
        run();
    }

    private List<Long> sequences(final String id) {
        return got.get(id).stream()
                .map(record -> (Long) record.attributes().get("porelo.record.sequence"))
                .toList();
    }

    private static List<Long> numbers(final long from, final long to) {
        return LongStream.rangeClosed(from, to).boxed().toList();
    }

    private ExportProgress kept(final String id) throws IOException {
        return positions.read().get(id).get(ExportPositions.LOGS);
    }

    private static boolean holds(final List<LogRecord> batch, final long number) {
        return batch.stream()
                .anyMatch(each -> each.attributes().get("porelo.record.sequence").equals(number));
    }

    @Test
    void theRestArrivesOnceAfterTheSecondOfThreeBatchesWasNotAnswered() throws IOException {
        started(250);
        destination(
                "a",
                Set.of(ExportKind.LIFECYCLE),
                batch -> sends == 2 ? new SendAnswer.NotTaken(0, "no connection", null) : TAKEN);

        run();
        assertThat(sequences("a")).isEqualTo(numbers(1, 100));
        assertThat(kept("a").done().number()).isEqualTo(100);
        assertThat(kept("a").last().said()).isEqualTo("no answer no connection");

        later(5);
        assertThat(sequences("a")).as("each line once").isEqualTo(numbers(1, 250));
        assertThat(kept("a").done().number()).isEqualTo(250);
    }

    @Test
    void aSilentCollectorIsAskedAfterGrowingWaitsOfAMinuteAtMost() throws IOException {
        started(1);
        destination(
                "a",
                Set.of(ExportKind.LIFECYCLE),
                batch -> new SendAnswer.NotTaken(503, "busy", Duration.ofHours(1)));
        run();
        assertThat(sends).isEqualTo(1);
        later(59);
        assertThat(sends).as("asked before the wait it named").isEqualTo(1);
        later(1);
        assertThat(sends).as("an hour is cut to a minute").isEqualTo(2);

        collectors.put("a", batch -> new SendAnswer.NotTaken(0, "no connection", null));
        final List<Integer> asked = new ArrayList<>();
        int before = sends;
        for (int second = 1; second <= 240; second++) {
            later(1);
            if (sends > before) {
                asked.add(second);
                before = sends;
            }
        }
        assertThat(asked)
                .as("seconds at which it was asked")
                .containsExactly(60, 80, 120, 180, 240);
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 413})
    void oneRefusedLineIsPassedOverAndCountedAndTheOthersArriveOnce(final int status)
            throws IOException {
        started(230);
        destination(
                "a",
                Set.of(ExportKind.LIFECYCLE),
                batch -> holds(batch, 117) ? new SendAnswer.Refused(status, "bad line") : TAKEN);

        run();

        final List<Long> others = new ArrayList<>(numbers(1, 230));
        others.remove(117L);
        assertThat(sequences("a")).containsExactlyInAnyOrderElementsOf(others);
        assertThat(kept("a").refused()).isEqualTo(1);
        assertThat(kept("a").done().number()).isEqualTo(230);
    }

    @Test
    void aRefusedLastLineIsPassedOverOnlyOnceAnotherIsTaken() throws IOException {
        started(3);
        destination(
                "a",
                Set.of(ExportKind.LIFECYCLE),
                batch -> holds(batch, 3) ? new SendAnswer.Refused(400, "bad line") : TAKEN);
        run();
        assertThat(kept("a").refused()).isZero();
        assertThat(kept("a").done().number()).isEqualTo(2);

        started(1);
        later(60);

        assertThat(sequences("a")).containsExactly(1L, 2L, 4L);
        assertThat(kept("a").refused()).isEqualTo(1);
        assertThat(kept("a").done().number()).isEqualTo(4);
    }

    @ParameterizedTest
    @ValueSource(ints = {301, 400, 401, 403, 404, 413, 500})
    void aCollectorThatRefusesEverythingLosesNoLine(final int status) throws IOException {
        started(120);
        destination(
                "a", Set.of(ExportKind.LIFECYCLE), batch -> new SendAnswer.Refused(status, "no"));
        run();
        final int first = sends;
        later(59);
        assertThat(sends).as("asked again before a minute passed").isEqualTo(first);
        later(1);

        assertThat(kept("a").done()).as("the position").isEqualTo(ExportMark.NONE);
        assertThat(kept("a").refused()).isZero();
        assertThat(kept("a").last().said()).isEqualTo(status + " no");
        assertThat(said).singleElement().asString().contains(status + " no");

        collectors.put("a", batch -> TAKEN);
        later(60);
        assertThat(sequences("a")).isEqualTo(numbers(1, 120));
    }

    @Test
    void aCollectorThatTakesLinesAgainInTheMiddleOfTheSearchLosesNone() throws IOException {
        for (int healed = 1; healed <= 20; healed++) {
            final String id = "a" + healed;
            sends = 0;
            final int from = healed;
            if (healed == 1) {
                started(40);
            }
            destination(
                    id,
                    Set.of(ExportKind.LIFECYCLE),
                    batch -> sends <= from ? new SendAnswer.Refused(400, "not now") : TAKEN);
            run();
            later(60);
            assertThat(sequences(id))
                    .as("taken again after %s refusals", healed)
                    .containsExactlyInAnyOrderElementsOf(numbers(1, 40));
            assertThat(kept(id).refused()).isZero();
            settings.remove(URI.create("http://" + id + ".example.org:4318"));
        }
    }

    @Test
    void aBatchTakenInPartIsNotSentAgainAndWhatWasRefusedIsCounted() throws IOException {
        started(5);
        destination("a", Set.of(ExportKind.LIFECYCLE), batch -> new SendAnswer.TakenInPart(2));

        run();
        later(60);

        assertThat(sends).isEqualTo(1);
        assertThat(kept("a").refused()).isEqualTo(2);
        assertThat(kept("a").done().number()).isEqualTo(5);
    }

    @Test
    void eachDestinationGetsItsKindsAndASilentOneHoldsUpNoOther() throws IOException {
        started(150);
        log.append(EventLog.RUN_NUMBERS, "alpha", "porelo-alpha_one", "run numbers", RUN, Map.of());
        destination(
                "silent",
                Set.of(ExportKind.LIFECYCLE),
                batch -> new SendAnswer.NotTaken(0, "no answer in time", null));
        destination("numbers", Set.of(ExportKind.NUMBERS), batch -> TAKEN);
        destination("life", Set.of(ExportKind.LIFECYCLE), batch -> TAKEN);

        run();

        assertThat(sequences("numbers")).containsExactly(151L);
        assertThat(sequences("life")).isEqualTo(numbers(1, 150));
        assertThat(sequences("silent")).isEmpty();
    }

    @Test
    void aNewPorelodGoesOnWhereTheOldOneStopped() throws IOException {
        started(3);
        destination("a", Set.of(ExportKind.LIFECYCLE), batch -> TAKEN);
        run();
        started(2);
        sender = porelod();

        run();

        assertThat(sequences("a")).isEqualTo(numbers(1, 5));
    }

    @Test
    void thePositionMovesOnlyAfterTheAnswerAndNotForAnInterruptedSend() throws IOException {
        started(3);
        destination(
                "a",
                Set.of(ExportKind.LIFECYCLE),
                batch -> {
                    assertThat(dir.resolve("positions.json"))
                            .as("a position kept before the collector answered")
                            .doesNotExist();
                    Thread.currentThread().interrupt();
                    return new SendAnswer.NotTaken(0, "interrupted", null);
                });

        final boolean more = sender.pass();

        assertThat(Thread.interrupted()).as("the thread stays interrupted").isTrue();
        assertThat(more).isFalse();
        assertThat(dir.resolve("positions.json")).doesNotExist();
    }

    @Test
    void aLogThatNoLongerHoldsTheLastLineStopsTheDestinationAndSaysSo() throws IOException {
        started(3);
        destination("a", Set.of(ExportKind.LIFECYCLE), batch -> TAKEN);
        run();
        Files.delete(dir.resolve("events.jsonl"));
        started(5);

        run();
        later(60);

        assertThat(sequences("a")).as("nothing of the other log").isEqualTo(numbers(1, 3));
        assertThat(said)
                .as("once for the log records, once for the spans")
                .hasSize(2)
                .allSatisfy(line -> assertThat(line).contains("no longer holds line 3"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"settings.json", "positions.json"})
    void aFileThatDoesNotReadStopsTheExportAndSaysSo(final String broken) throws IOException {
        started(3);
        destination("a", Set.of(ExportKind.LIFECYCLE), batch -> TAKEN);
        Files.writeString(dir.resolve(broken), "{\"a\": 1");

        run();
        run();

        assertThat(sends).isZero();
        assertThat(said).singleElement().asString().contains(broken);
        assertThat(dir.resolve(broken)).hasContent("{\"a\": 1");
    }

    @Test
    void onlyChosenLinesLeaveAndNeverTheirFreeText() throws IOException {
        log.append(EventLog.TASK_CREATED, "beta", "porelo-beta_one", "task created", RUN, Map.of());
        log.append(EventLog.CLEARANCE, "alpha", "porelo-alpha_one", "allowed marker.example.org");
        log.append(
                EventLog.RUN_ENDED,
                "alpha",
                "porelo-alpha_one",
                "marker in the detail",
                RUN,
                Map.of("began", "marker", "outcome", "failed", "exitCode", 3L, "other", "marker"));
        log.append(
                EventLog.TASK_STOPPED,
                "alpha",
                "porelo-alpha_one",
                "task stopped",
                "marker",
                Map.of("outcome", "marker"));
        destination("a", Set.of(ExportKind.LIFECYCLE, ExportKind.NUMBERS), batch -> TAKEN);

        run();

        assertThat(got.get("a")).hasSize(2);
        final LogRecord ended = got.get("a").getFirst();
        assertThat(ended.body()).isEqualTo("run-ended");
        assertThat(ended.traceId()).isEqualTo(RUN);
        assertThat(ended.attributes())
                .isEqualTo(
                        Map.of(
                                "porelo.record.kind", "run-ended",
                                "porelo.record.sequence", 3L,
                                "porelo.project", "alpha",
                                "porelo.task.id", "porelo-alpha_one",
                                "porelo.run.id", RUN,
                                "porelo.run.outcome", "failed",
                                "process.exit.code", 3L));
        assertThat(got.get("a").toString()).doesNotContain("marker");
        assertThat(kept("a").done().number()).isEqualTo(4);
    }

    @Test
    void theNumbersOfARunCarryWhatIsKnownAndCountCachedInput() throws IOException {
        log.append(
                EventLog.RUN_NUMBERS,
                "alpha",
                "porelo-alpha_one",
                "run numbers",
                RUN,
                Map.of(
                        "outcome", "done",
                        "durationMillis", 61999L,
                        "requests", 4L,
                        "input", 10L,
                        "cacheRead", 200L,
                        "cacheWrite", 3000L,
                        "output", 50L,
                        "reasoning", 20L,
                        "toolCalls", 7L));
        log.append(
                EventLog.RUN_NUMBERS,
                "alpha",
                "porelo-alpha_one",
                "run numbers",
                RUN,
                Map.of("outcome", "stopped", "cacheRead", 5L));
        destination("a", Set.of(ExportKind.NUMBERS), batch -> TAKEN);

        run();

        assertThat(new HashMap<String, Object>(got.get("a").getFirst().attributes()))
                .containsEntry("porelo.run.duration_seconds", 61L)
                .containsEntry("porelo.run.requests", 4L)
                .containsEntry("porelo.run.tool_calls", 7L)
                .containsEntry("gen_ai.usage.input_tokens", 3210L)
                .containsEntry("gen_ai.usage.output_tokens", 50L)
                .hasSize(11);
        assertThat(got.get("a").getLast().attributes().keySet())
                .as("what is not known is left out")
                .containsExactlyInAnyOrder(
                        "porelo.record.kind",
                        "porelo.record.sequence",
                        "porelo.project",
                        "porelo.task.id",
                        "porelo.run.id",
                        "porelo.run.outcome");
    }

    private void broken(final String line) throws IOException {
        Files.writeString(
                dir.resolve("events.jsonl"), line + "\n", java.nio.file.StandardOpenOption.APPEND);
    }

    @Test
    void whatWasTakenBehindASuspectIsNeverSentOrCountedAgain() throws IOException {
        started(3);
        final List<List<Long>> asked = new ArrayList<>();
        destination(
                "a",
                Set.of(ExportKind.LIFECYCLE),
                batch -> {
                    asked.add(
                            batch.stream()
                                    .map(
                                            each ->
                                                    (Long)
                                                            each.attributes()
                                                                    .get("porelo.record.sequence"))
                                    .toList());
                    return batch.size() == 1 && holds(batch, 2)
                            ? new SendAnswer.TakenInPart(1)
                            : new SendAnswer.Refused(400, "bad line");
                });

        run();
        assertThat(asked)
                .containsExactly(List.of(1L, 2L, 3L), List.of(1L), List.of(2L), List.of(3L));
        later(60);
        later(60);

        assertThat(asked.stream().filter(each -> each.contains(2L)))
                .as("sends that hold line 2")
                .hasSize(2);
        assertThat(kept("a").refused()).isEqualTo(1);
        assertThat(kept("a").done()).isEqualTo(ExportMark.NONE);

        collectors.put("a", batch -> TAKEN);
        later(60);
        assertThat(sequences("a")).containsExactly(1L, 3L);
        assertThat(kept("a").done().number()).isEqualTo(3);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "no line of Porelo's",
                "{\"number\":3,\"kind\":\"run-started\",\"project\":\"alpha\","
                        + "\"at\":\"yesterday\",\"hash\":\"ab\"}"
            })
    void aLineThatDoesNotReadStopsTheDestinationBehindTheLinesBeforeIt(final String line)
            throws IOException {
        started(2);
        broken(line);
        started(1);
        destination("a", Set.of(ExportKind.LIFECYCLE), batch -> TAKEN);

        run();
        later(60);

        assertThat(sequences("a")).containsExactly(1L, 2L);
        assertThat(said)
                .as("once for the log records, once for the spans")
                .hasSize(2)
                .allSatisfy(each -> assertThat(each).contains("line 3 ", "--from 4"));
        assertThat(kept("a").done().number()).isEqualTo(2);
        assertThat(kept("a").done().hash()).isNotEmpty();
    }

    @Test
    void aBatchTakenWhilePorelodEndsIsKeptAndNotSentAgain() throws IOException {
        started(3);
        destination(
                "a",
                Set.of(ExportKind.LIFECYCLE),
                batch -> {
                    Thread.currentThread().interrupt();
                    return TAKEN;
                });

        sender.pass();

        assertThat(Thread.interrupted()).as("the thread stays interrupted").isTrue();
        assertThat(positions.read()).as("the position kept").containsKey("a");
        assertThat(kept("a").done().number()).isEqualTo(3);
        sender = porelod();
        run();
        assertThat(sequences("a")).isEqualTo(numbers(1, 3));
    }

    @Test
    void whatPorelodSaysOfACollectorIsSafeToPrint() throws IOException {
        started(1);
        destination(
                "a",
                Set.of(ExportKind.LIFECYCLE),
                batch -> new SendAnswer.Refused(401, "no\u001b[2J"));

        run();

        assertThat(said).singleElement().asString().contains("no\\x1b[2J");
    }

    @Test
    void aRemovedDestinationLeavesNoPositionAndNothingSaid() throws IOException {
        started(1);
        final Function<List<LogRecord>, SendAnswer> no =
                batch -> new SendAnswer.Refused(401, "words of the collector");
        destination("a", Set.of(ExportKind.LIFECYCLE), no);
        run();
        assertThat(dir.resolve("positions.json")).content().contains("words of the collector");

        settings.remove(URI.create("http://a.example.org:4318"));
        run();
        assertThat(positions.read()).isEmpty();
        assertThat(dir.resolve("positions.json")).content().doesNotContain("words");

        destination("a", Set.of(ExportKind.LIFECYCLE), no);
        run();
        assertThat(said).as("said once more for the one added anew").hasSize(2);
    }
}
