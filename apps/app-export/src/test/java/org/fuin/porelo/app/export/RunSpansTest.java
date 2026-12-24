package org.fuin.porelo.app.export;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.telemetry.RecordSender.FinishedSpan;
import org.fuin.porelo.telemetry.SendAnswer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Each ended run as one span. Harm guarded: a run with no span or two, one that a resend makes
 * another span of, and spans a collector does not take that hold up what it does take.
 */
class RunSpansTest {

    private static final String ONE = "0af7651916cd43dd8448eb211c80319c";

    private static final String TWO = "1af7651916cd43dd8448eb211c80319c";

    private static final String BEGAN = "2001-02-03T04:05:06Z";

    @TempDir Path dir;

    private ExportBench bench;

    @BeforeEach
    void open() throws IOException {
        bench = new ExportBench(dir);
    }

    @Test
    void anEndedRunIsOneSpanFromItsStartToItsEndInItsRunsTrace() throws IOException {
        bench.destination(ExportKind.LIFECYCLE);
        bench.log.append(
                EventLog.RUN_STARTED, "alpha", "porelo-alpha_one", "run started", ONE, Map.of());
        bench.ended(
                EventLog.RUN_ENDED,
                ONE,
                Map.of("began", BEGAN, "outcome", "failed", "exitCode", 3L));
        final Instant end = Instant.parse((String) bench.log.entries(null).getLast().get("at"));

        bench.run();

        assertThat(bench.spans).hasSize(1);
        final FinishedSpan span = bench.spans.getFirst();
        assertThat(span.name()).isEqualTo("task run");
        assertThat(span.traceId()).isEqualTo(ONE).isEqualTo(bench.logs.getLast().traceId());
        assertThat(span.start()).isEqualTo(Instant.parse(BEGAN));
        assertThat(span.end()).isEqualTo(end);
        assertThat(span.failed()).isTrue();
        assertThat(span.attributes())
                .isEqualTo(
                        Map.of(
                                "porelo.task.id",
                                "porelo-alpha_one",
                                "porelo.run.id",
                                ONE,
                                "porelo.record.sequence",
                                2L,
                                "porelo.project",
                                "alpha",
                                "porelo.run.outcome",
                                "failed",
                                "process.exit.code",
                                3L));
    }

    @Test
    void eachRunHasOneSpanWhicheverLineEndsIt() throws IOException {
        bench.destination(ExportKind.LIFECYCLE);
        bench.ended(EventLog.RUN_ENDED, ONE, Map.of("began", BEGAN, "outcome", "stopped"));
        // The run was closed before: this line ends none.
        bench.ended(EventLog.TASK_STOPPED, ONE, Map.of());
        bench.ended(EventLog.TASK_REMOVED, TWO, Map.of("began", BEGAN, "outcome", "removed"));

        bench.run();

        assertThat(bench.spans).extracting(FinishedSpan::traceId).containsExactly(ONE, TWO);
        assertThat(bench.spans).extracting(FinishedSpan::failed).containsExactly(false, false);
    }

    @Test
    void aRunSentAgainByANewPorelodIsTheSameSpan() throws IOException {
        bench.destination(ExportKind.LIFECYCLE);
        bench.ended(EventLog.RUN_ENDED, ONE, Map.of("began", BEGAN, "outcome", "done"));
        bench.ended(EventLog.RUN_ENDED, TWO, Map.of("began", BEGAN, "outcome", "done"));
        bench.run();
        bench.positions().write(Map.of());
        bench.again();

        bench.run();

        assertThat(bench.spans).hasSize(4);
        assertThat(bench.spans.subList(2, 4)).isEqualTo(bench.spans.subList(0, 2));
        assertThat(bench.spans.get(0).spanId()).isNotEqualTo(bench.spans.get(1).spanId());
    }

    @Test
    void spansACollectorRefusesHoldUpNothingElseAndArriveOnceItTakesThem() throws IOException {
        bench.destination(ExportKind.LIFECYCLE, ExportKind.NUMBERS);
        bench.answers.put(ExportPositions.SPANS, new SendAnswer.Refused(404, "no such path"));
        for (final String run : List.of(ONE, TWO)) {
            bench.ended(EventLog.RUN_ENDED, run, Map.of("began", BEGAN, "outcome", "done"));
            bench.numbers("alpha", Map.of("outcome", "done"));
        }

        bench.run();

        assertThat(bench.logs).hasSize(4);
        assertThat(bench.total("porelo.task.runs")).isEqualTo(2);
        assertThat(bench.kept(ExportPositions.SPANS).done()).isEqualTo(ExportMark.NONE);
        assertThat(bench.said).singleElement().asString().contains("spans", "404 no such path");

        bench.answers.clear();
        bench.later(60);
        assertThat(bench.spans).extracting(FinishedSpan::traceId).containsExactly(ONE, TWO);
        assertThat(bench.logs).as("not sent again").hasSize(4);
    }

    @Test
    void theKindsAloneDecideWhichSignalsADestinationGets() throws IOException {
        bench.destination(ExportKind.LIFECYCLE);
        final ExportBench numbers =
                new ExportBench(java.nio.file.Files.createDirectory(dir.resolve("numbers")));
        numbers.destination(ExportKind.NUMBERS);
        for (final ExportBench each : List.of(bench, numbers)) {
            each.ended(EventLog.RUN_ENDED, ONE, Map.of("began", BEGAN, "outcome", "done"));
            each.numbers("alpha", Map.of("outcome", "done"));
            each.run();
        }

        assertThat(bench.spans).hasSize(1);
        assertThat(bench.asked).isEmpty();
        assertThat(numbers.spans).isEmpty();
        assertThat(numbers.asked).hasSize(1);
    }

    /** Harm: a collector refuses a span that ends before it starts, and the run has none. */
    @Test
    void aRunWhoseClockWasSetBackEndsWhereItStarted() throws IOException {
        bench.destination(ExportKind.LIFECYCLE);
        bench.ended(
                EventLog.RUN_ENDED,
                ONE,
                Map.of("began", "2999-02-03T04:05:06Z", "outcome", "done"));

        bench.run();

        assertThat(bench.spans)
                .extracting(FinishedSpan::end)
                .containsExactly(Instant.parse("2999-02-03T04:05:06Z"));
    }
}
