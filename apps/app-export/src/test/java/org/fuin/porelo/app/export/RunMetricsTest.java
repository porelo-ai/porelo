package org.fuin.porelo.app.export;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.telemetry.RecordSender.Total;
import org.fuin.porelo.telemetry.SendAnswer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The numbers of ended runs as running totals. Harm guarded: a run counted twice or not at all
 * after a silence, a lost answer or a new porelod, a number nobody knows counted as one, and a
 * series for each task.
 */
class RunMetricsTest {

    @TempDir Path dir;

    private ExportBench bench;

    @BeforeEach
    void open() throws IOException {
        bench = new ExportBench(dir);
        bench.destination(ExportKind.NUMBERS);
    }

    private void done(final String project, final long millis, final long calls)
            throws IOException {
        bench.numbers(
                project, Map.of("outcome", "done", "durationMillis", millis, "toolCalls", calls));
    }

    @Test
    void totalsSentAgainAfterAPorelodThatLostTheAnswerLeaveTheSumUnchanged() throws IOException {
        done("alpha", 1000, 2);
        bench.run();
        final Map<String, Map<String, ExportProgress>> before = bench.positions().read();
        done("alpha", 3000, 5);
        bench.run();
        assertThat(bench.total("porelo.task.runs")).isEqualTo(2);

        // The answer came, but porelod ended before it kept the position.
        bench.positions().write(before);
        bench.again();
        bench.run();

        assertThat(bench.asked).as("the same totals again").hasSize(3);
        assertThat(bench.asked.getLast()).containsExactlyInAnyOrderElementsOf(bench.asked.get(1));
        assertThat(bench.total("porelo.task.runs")).isEqualTo(2);
        assertThat(bench.total("porelo.task.tool_calls")).isEqualTo(7);
    }

    @Test
    void aNewPorelodCountsOnFromTheKeptTotals() throws IOException {
        done("alpha", 1000, 2);
        bench.run();
        bench.again();
        done("alpha", 1000, 3);

        bench.run();

        assertThat(bench.total("porelo.task.runs")).isEqualTo(2);
        assertThat(bench.total("porelo.task.tool_calls")).isEqualTo(5);
        assertThat(bench.kept(ExportPositions.METRICS).done().number()).isEqualTo(2);
    }

    @Test
    void theTotalsAreTheSumsOfTheLinesForEachProjectAndOutcome() throws IOException {
        bench.numbers(
                "alpha",
                Map.of(
                        "outcome", "done",
                        "durationMillis", 1600L,
                        "requests", 4L,
                        "input", 10L,
                        "cacheRead", 200L,
                        "cacheWrite", 3000L,
                        "output", 50L,
                        "reasoning", 20L,
                        "toolCalls", 7L));
        bench.numbers(
                "alpha",
                Map.of("outcome", "done", "durationMillis", 1600L, "requests", 1L, "input", 5L));
        bench.numbers("alpha", Map.of("outcome", "failed", "requests", 9L));
        done("beta", 60_000, 1);

        bench.run();

        final Map<String, String> done =
                Map.of("porelo.project", "alpha", "porelo.run.outcome", "done");
        assertThat(bench.total("porelo.task.runs", done)).isEqualTo(2);
        assertThat(bench.total("porelo.task.run.time", done))
                .as("seconds of the sum, not the sum of whole seconds")
                .isEqualTo(3);
        assertThat(bench.total("porelo.task.requests", done)).isEqualTo(5);
        assertThat(bench.total("porelo.task.tool_calls", done)).isEqualTo(7);
        assertThat(bench.total("porelo.task.tokens", Map.of("gen_ai.token.type", "input")))
                .as("with the cached ones, as the log records count it")
                .isEqualTo(3215);
        assertThat(bench.total("porelo.task.tokens", Map.of("gen_ai.token.type", "output")))
                .isEqualTo(50);
        assertThat(bench.total("porelo.task.requests", Map.of("porelo.run.outcome", "failed")))
                .isEqualTo(9);
        assertThat(bench.total("porelo.task.runs", Map.of("porelo.project", "beta"))).isEqualTo(1);
        assertThat(bench.total("porelo.task.run.time", Map.of("porelo.project", "beta")))
                .isEqualTo(60);
    }

    @Test
    void aNumberThatIsNotKnownAddsNothingAndIsNoZero() throws IOException {
        bench.numbers("alpha", Map.of("outcome", "stopped"));

        bench.run();

        assertThat(bench.total("porelo.task.runs")).isEqualTo(1);
        assertThat(bench.asked.getLast())
                .extracting(Total::name)
                .containsExactly("porelo.task.runs");
    }

    @Test
    void aMetricNamesNoTaskAndNoRunAndCountsFromWhenTheDestinationWasAdded() throws IOException {
        bench.numbers(
                "alpha", Map.of("outcome", "done", "requests", 1L, "input", 1L, "output", 1L));

        bench.run();

        assertThat(bench.asked).hasSize(1);
        assertThat(bench.asked.getFirst())
                .hasSize(4)
                .allSatisfy(
                        total -> {
                            assertThat(total.since()).isEqualTo(ExportBench.ADDED);
                            assertThat(
                                            List.of(
                                                    "porelo.project",
                                                    "porelo.run.outcome",
                                                    "gen_ai.token.type"))
                                    .containsAll(total.attributes().keySet());
                        });
        assertThat(bench.asked.toString()).doesNotContain("porelo-alpha_one", "777", "marker");
    }

    @Test
    void afterASilenceTheNewestTotalIsSentAlone() throws IOException {
        bench.answers.put(ExportPositions.METRICS, ExportBench.SILENT);
        done("alpha", 1000, 1);
        bench.run();
        assertThat(bench.asked).as("it was asked").hasSize(1);
        done("alpha", 1000, 1);
        done("alpha", 1000, 1);
        bench.answers.clear();

        bench.later(5);

        assertThat(bench.asked).hasSize(2);
        assertThat(bench.total("porelo.task.runs")).isEqualTo(3);
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 404, 413, 500})
    void aRefusalMovesNothingAndTheNextTotalGoesWithTheNextLine(final int status)
            throws IOException {
        bench.answers.put(ExportPositions.METRICS, new SendAnswer.Refused(status, "no"));
        done("alpha", 1000, 1);
        done("alpha", 1000, 1);
        bench.run();
        assertThat(bench.asked).as("it was asked").hasSize(1);
        bench.log.append(EventLog.CLEARANCE, "alpha", "porelo-alpha_one", "another kind of line");
        bench.later(60);
        bench.later(60);

        assertThat(bench.asked).as("asked again without a new line").hasSize(1);
        assertThat(bench.kept(ExportPositions.METRICS).done()).isEqualTo(ExportMark.NONE);
        assertThat(bench.kept(ExportPositions.METRICS).last().said()).isEqualTo(status + " no");

        bench.answers.clear();
        done("alpha", 1000, 1);
        bench.later(60);
        assertThat(bench.total("porelo.task.runs")).isEqualTo(3);
        assertThat(bench.kept(ExportPositions.METRICS).done().number()).isEqualTo(4);
    }

    @Test
    void whatIsRefusedOfATotalIsCountedAndTheNextOneHoldsIt() throws IOException {
        bench.answers.put(ExportPositions.METRICS, new SendAnswer.TakenInPart(3));
        done("alpha", 1000, 1);
        bench.run();
        assertThat(bench.kept(ExportPositions.METRICS).refused()).isEqualTo(3);
        bench.answers.clear();
        done("alpha", 1000, 1);

        bench.later(60);

        assertThat(bench.asked).hasSize(2);
        assertThat(bench.total("porelo.task.runs")).isEqualTo(2);
    }

    @Test
    void aSilentCollectorTakesTheTimeOfOneSendAPass() throws IOException {
        bench = new ExportBench(java.nio.file.Files.createDirectory(dir.resolve("both")));
        bench.destination(ExportKind.LIFECYCLE, ExportKind.NUMBERS);
        for (final String signal :
                List.of(ExportPositions.LOGS, ExportPositions.SPANS, ExportPositions.METRICS)) {
            bench.answers.put(signal, ExportBench.SILENT);
        }
        done("alpha", Duration.ofMinutes(1).toMillis(), 1);

        bench.run();
        assertThat(bench.asked).as("the metrics right after silent log records").isEmpty();

        bench.later(1);
        assertThat(bench.asked).as("the metrics on the next pass").hasSize(1);
    }

    /** Harm: one collector's answer makes the positions unreadable and ends every export. */
    @Test
    void aCollectorThatSaysItRefusedMoreThanFitsStopsNoExport() throws IOException {
        bench.answers.put(ExportPositions.METRICS, new SendAnswer.TakenInPart(Long.MAX_VALUE));
        done("alpha", 1000, 1);
        bench.run();
        done("alpha", 1000, 1);
        bench.later(60);
        assertThat(bench.kept(ExportPositions.METRICS).refused()).isEqualTo(Long.MAX_VALUE);
        bench.answers.clear();
        bench.again();
        done("alpha", 1000, 1);

        bench.later(60);

        assertThat(bench.total("porelo.task.runs")).isEqualTo(3);
        assertThat(bench.said).isEmpty();
    }
}
