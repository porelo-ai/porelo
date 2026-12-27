package org.fuin.porelo.app.export;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.telemetry.RecordSender.FinishedSpan;
import org.fuin.porelo.telemetry.RecordSender.LogRecord;
import org.fuin.porelo.telemetry.RecordSender.Total;
import org.fuin.porelo.telemetry.SendAnswer;
import org.fuin.porelo.wire.LimitFactors;

/**
 * An event log, porelod's sender and one collector that answers what a test says and keeps what it
 * took as a collector does: a span by its ids, a total by its series alone.
 */
final class ExportBench {

    static final Instant ADDED = Instant.parse("2001-02-03T04:05:06Z");

    static final SendAnswer TAKEN = new SendAnswer.Taken();

    static final SendAnswer SILENT = new SendAnswer.NotTaken(0, "no connection", null);

    /** What makes a point one of a series: its name, its start and its attributes. */
    private record Series(String name, Instant since, Map<String, ?> attributes) {}

    private final Path dir;

    private final ExportSettings settings;

    private ExportSender sender;

    private long nanos;

    final EventLog log;

    final List<String> said = new ArrayList<>();

    /** What the collector answers to each signal. */
    final Map<String, SendAnswer> answers = new HashMap<>();

    final List<LogRecord> logs = new ArrayList<>();

    /** Every span taken, one that came twice twice. */
    final List<FinishedSpan> spans = new ArrayList<>();

    /** Every batch of totals sent, taken or not. */
    final List<List<Total>> asked = new ArrayList<>();

    private final Map<Series, Long> totals = new HashMap<>();

    ExportBench(final Path dir) {
        this.dir = dir;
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
        sender = porelod();
    }

    private ExportSender porelod() {
        return new ExportSender(
                new ExportSender.Parts(
                        log,
                        dir.resolve("events.jsonl"),
                        settings,
                        positions(),
                        destination -> collector(),
                        LimitFactors.DEFAULT,
                        () -> nanos,
                        said::add));
    }

    ExportPositions positions() {
        return new ExportPositions(dir.resolve("positions.json"));
    }

    private ExportCollector collector() {
        return new ExportCollector() {
            @Override
            public SendAnswer logs(final List<LogRecord> batch, final Duration within) {
                final SendAnswer answer = answers.getOrDefault(ExportPositions.LOGS, TAKEN);
                if (answer == TAKEN) {
                    logs.addAll(batch);
                }
                return answer;
            }

            @Override
            public SendAnswer spans(final List<FinishedSpan> batch, final Duration within) {
                final SendAnswer answer = answers.getOrDefault(ExportPositions.SPANS, TAKEN);
                if (answer == TAKEN) {
                    spans.addAll(batch);
                }
                return answer;
            }

            @Override
            public SendAnswer totals(final List<Total> batch, final Duration within) {
                final SendAnswer answer = answers.getOrDefault(ExportPositions.METRICS, TAKEN);
                asked.add(batch);
                if (answer == TAKEN) {
                    batch.forEach(
                            each ->
                                    totals.put(
                                            new Series(
                                                    each.name(), each.since(), each.attributes()),
                                            each.value()));
                }
                return answer;
            }
        };
    }

    void destination(final ExportKind... kinds) throws IOException {
        settings.add(
                new ExportDestination(
                        "a",
                        URI.create("http://a.example.org:4318"),
                        Set.of(kinds),
                        Set.of("alpha", "beta"),
                        ExportMark.NONE,
                        ADDED));
    }

    /** Ends porelod and starts it anew. */
    void again() {
        sender = porelod();
    }

    /** Passes until nothing more is to do at once. */
    void run() {
        for (int i = 0; sender.pass(); i++) {
            assertThat(i).as("passes without an end").isLessThan(5000);
        }
    }

    void later(final int seconds) {
        nanos += Duration.ofSeconds(seconds).toNanos();
        run();
    }

    /** The sum of a metric over its series that hold these attributes, or -1 without one. */
    long total(final String name, final Map<String, ?> attributes) {
        final List<Long> found =
                totals.entrySet().stream()
                        .filter(each -> each.getKey().name().equals(name))
                        .filter(
                                each ->
                                        each.getKey()
                                                .attributes()
                                                .entrySet()
                                                .containsAll(attributes.entrySet()))
                        .map(Map.Entry::getValue)
                        .toList();
        return found.isEmpty() ? -1 : found.stream().mapToLong(Long::longValue).sum();
    }

    long total(final String name) {
        return total(name, Map.of());
    }

    ExportProgress kept(final String signal) throws IOException {
        final Map<String, ExportProgress> signals = positions().read().getOrDefault("a", Map.of());
        return signals.getOrDefault(signal, ExportProgress.behind(ExportMark.NONE));
    }

    /** Appends the line that ends a run. */
    void ended(final String kind, final String run, final Map<String, Object> values)
            throws IOException {
        log.append(kind, "alpha", "porelo-alpha_one", "marker-text", run, values);
    }

    /** Appends the numbers of a run. */
    void numbers(final String project, final Map<String, Object> values) throws IOException {
        log.append(
                EventLog.RUN_NUMBERS,
                project,
                "porelo-" + project + "_one",
                "marker-text",
                "7".repeat(32),
                values);
    }
}
