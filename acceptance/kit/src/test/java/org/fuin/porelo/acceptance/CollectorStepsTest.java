package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.telemetry.RecordSender;
import org.fuin.porelo.telemetry.SendAnswer;
import org.fuin.porelo.telemetry.Span;
import org.fuin.porelo.telemetry.Telemetry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * The stand-in collector, started here by the published steps and sent to by the library Porelo
 * sends with. Harm: one that loses what it is sent lets a scenario pass that looks for a secret.
 */
@Timeout(120)
class CollectorStepsTest {

    private static final String TRACE = "5".repeat(32);

    @TempDir Path home;

    private StubCollector collector;

    private CollectorSteps steps;

    @BeforeEach
    void start() throws IOException {
        collector = new StubCollector(new LocalScript(home), 0);
        steps = new CollectorSteps(collector);
        steps.aCollector();
    }

    @AfterEach
    void remove() throws IOException {
        steps.remove();
    }

    private void send() {
        try (Telemetry telemetry =
                        Telemetry.process(
                                "sender",
                                "1",
                                Map.of(
                                        "OTEL_EXPORTER_OTLP_ENDPOINT",
                                        "http://127.0.0.1:" + collector.port(),
                                        "TRACEPARENT",
                                        "00-" + TRACE + "-" + "6".repeat(16) + "-01"),
                                new PrintStream(OutputStream.nullOutputStream()));
                Span work = telemetry.span("work").start()) {
            work.put("porelo.command", "marker-value");
            try (Span inner = telemetry.span("inner").start()) {
                inner.put("porelo.command", "inner");
                telemetry.logger("test").line("printed", "a line");
            }
        }
    }

    @Test
    void whatTheLibrarySendsIsFoundInItsTraceAndUnderItsSpan() throws Exception {
        send();

        steps.hasSpan(10, "work", "sender", TRACE);
        steps.hasUnder(1, "span", "inner", "sender", "work", "sender", TRACE);
        steps.hasUnder(1, "line", "a line", "sender", "work", "sender", TRACE);
        assertThatThrownBy(
                        () -> steps.hasUnder(0, "span", "work", "sender", "inner", "sender", TRACE))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("inner");
        assertThatThrownBy(() -> steps.hasSpan(0, "work", "sender", "7".repeat(32)))
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void aTextThatArrivedIsFoundAlsoAfterTheEndAndSilenceIsNoProof() throws Exception {
        assertThatThrownBy(() -> steps.holdsNot("marker-value"))
                .as("nothing has arrived yet")
                .isInstanceOf(AssertionError.class);
        send();
        steps.hasSpan(10, "work", "sender", TRACE);
        steps.stopped();

        steps.holdsNot("printed");
        assertThatThrownBy(() -> steps.holdsNot("marker-value")).isInstanceOf(AssertionError.class);
    }

    @Test
    void aTasksRecordsAreFoundByTheirAttributesAlsoWhenItWasStartedAgain() throws Exception {
        record("run-started", 7);
        steps.stopped();
        collector.startAgain();
        record("run-ended", 8);

        steps.hasRecords(10, "run-started run-ended", "porelo-alpha_one");
        steps.hasNoRecord("porelo-alpha_two");
        assertThatThrownBy(() -> steps.hasRecords(0, "run-started", "porelo-alpha_one"))
                .as("a record nobody expects")
                .isInstanceOf(AssertionError.class);
        assertThatThrownBy(() -> steps.hasNoRecord("porelo-alpha_one"))
                .isInstanceOf(AssertionError.class);
        record("run-ended", 8);
        assertThatThrownBy(
                        () ->
                                steps.hasRecords(
                                        0, "run-started run-ended run-ended", "porelo-alpha_one"))
                .as("a record that came twice")
                .isInstanceOf(AssertionError.class);
    }

    private RecordSender sender() {
        return new RecordSender(
                URI.create("http://127.0.0.1:" + collector.port()), "sender", "1", "one");
    }

    private void span(final String trace) {
        final SendAnswer answer =
                sender().spans(
                                List.of(
                                        new RecordSender.FinishedSpan(
                                                "task run",
                                                trace,
                                                "6".repeat(16),
                                                Instant.now(),
                                                Instant.now(),
                                                false,
                                                Map.of(
                                                        "porelo.task.id",
                                                        "porelo-alpha_one",
                                                        "porelo.run.id",
                                                        trace,
                                                        "porelo.record.sequence",
                                                        8L))),
                                Duration.ofSeconds(10));
        assertThat(answer).isInstanceOf(SendAnswer.Taken.class);
    }

    private void total(final String outcome, final long runs) {
        final SendAnswer answer =
                sender().totals(
                                List.of(
                                        new RecordSender.Total(
                                                "porelo.task.runs",
                                                "{run}",
                                                runs,
                                                Instant.EPOCH,
                                                Map.of(
                                                        "porelo.project",
                                                        "alpha",
                                                        "porelo.run.outcome",
                                                        outcome))),
                                Duration.ofSeconds(10));
        assertThat(answer).isInstanceOf(SendAnswer.Taken.class);
    }

    @Test
    void aRunsSpanIsFoundOnceAndIsNoRecord() throws Exception {
        record("run-ended", 8);
        span(TRACE);

        steps.hasRunSpans(10, 1, "porelo-alpha_one");
        steps.hasRecords(0, "run-ended", "porelo-alpha_one");
        assertThatThrownBy(() -> steps.hasRunSpans(0, 2, "porelo-alpha_one"))
                .isInstanceOf(AssertionError.class);
        span(TRACE);
        assertThatThrownBy(() -> steps.hasRunSpans(0, 1, "porelo-alpha_one"))
                .as("a span that came twice")
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void theNewestTotalOfEachSeriesCountsOnce() throws Exception {
        total("done", 1);
        total("done", 3);
        total("failed", 2);

        steps.hasTotal(10, "porelo.task.runs", "alpha", 5);
        assertThatThrownBy(() -> steps.hasTotal(0, "porelo.task.runs", "alpha", 6))
                .isInstanceOf(AssertionError.class);
        assertThatThrownBy(() -> steps.hasTotal(0, "porelo.task.runs", "beta", 5))
                .isInstanceOf(AssertionError.class);
    }

    private void record(final String kind, final long number) {
        final SendAnswer answer =
                new RecordSender(
                                URI.create("http://127.0.0.1:" + collector.port()),
                                "sender",
                                "1",
                                "one")
                        .logs(
                                List.of(
                                        new RecordSender.LogRecord(
                                                Instant.now(),
                                                kind,
                                                TRACE,
                                                Map.of(
                                                        "porelo.task.id",
                                                        "porelo-alpha_one",
                                                        "porelo.run.id",
                                                        TRACE,
                                                        "porelo.record.kind",
                                                        kind,
                                                        "porelo.record.sequence",
                                                        number))),
                                Duration.ofSeconds(10));
        assertThat(answer).isInstanceOf(SendAnswer.Taken.class);
    }
}
