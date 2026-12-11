package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.AnswerUsage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Prevents unbounded observation and false certainty: the proxy frames what it saw and hands it to
 * the adapter, and keeps only how the answer ended.
 */
class UsageReadingTest {

    private final NeutralReader reader = new NeutralReader();

    private final List<String> logs = new ArrayList<>();

    private UsageReading reading(boolean stream, UsageReader with) {
        final UsageReading reading =
                new UsageReading(
                        "test-adapter",
                        "/v1/example?x=1",
                        "{\"model\":\"asked\"}".getBytes(StandardCharsets.UTF_8),
                        false,
                        with,
                        java.util.List.of(),
                        logs::add);
        reading.start(stream, 200);
        return reading;
    }

    private static void feed(UsageReading reading, String value) {
        final byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        for (int at = 0; at < bytes.length; at += 7) {
            final byte[] part =
                    java.util.Arrays.copyOfRange(bytes, at, Math.min(at + 7, bytes.length));
            reading.accept(part, part.length);
        }
    }

    @Test
    void theAdapterIsHandedTheEventBlocksInOrderAsReceivedWithoutTheirBlankLine() {
        final UsageReading reading = reading(true, reader);
        feed(
                reading,
                "event: a\r\ndata: usage- input=1\r\n\r\ndata: one\ndata: two\n\ndata: usage-end\n\n");

        reading.finish(null);

        assertThat(reader.calls).hasSize(1);
        final NeutralReader.Call call = reader.calls.getFirst();
        assertThat(call.events())
                .as("each block with its own lines, joined by a line feed, no closing blank line")
                .containsExactly(
                        "event: a\ndata: usage- input=1",
                        "data: one\ndata: two",
                        "data: usage-end");
        assertThat(call.target()).as("path and query").isEqualTo("/v1/example?x=1");
        assertThat(call.request()).as("the request as given").isEqualTo("{\"model\":\"asked\"}");
        assertThat(call.stream()).isTrue();
    }

    @Test
    void anAnswerLabeledJsonThatOpensAsEventsIsHandedOverAsAStream() {
        // The label said no stream; the opening bytes show one, and the adapter is told so.
        final UsageReading reading = reading(false, reader);
        feed(reading, "data: usage- input=1\n\ndata: usage-end\n\n");

        reading.finish(null);

        assertThat(reader.calls.getFirst().stream()).isTrue();
        assertThat(reader.calls.getFirst().events())
                .containsExactly("data: usage- input=1", "data: usage-end");
    }

    @Test
    void anAnswerNotStreamedIsOneElementHoldingTheWholeBody() {
        final UsageReading reading = reading(false, reader);
        feed(reading, "{\"text\":\"usage- input=3 output=4\"}");

        final var line = reading.finish(null);

        assertThat(reader.calls.getFirst().events())
                .containsExactly("{\"text\":\"usage- input=3 output=4\"}");
        assertThat(reader.calls.getFirst().stream()).isFalse();
        assertThat(line.get("input")).as("the adapter's count").isEqualTo(3L);
        assertThat(line.get("output")).isEqualTo(4L);
        assertThat(line.get("format"))
                .as("the adapter's own name of the format")
                .isEqualTo("neutral");
    }

    @Test
    void theRecordedKindsAreTheOnesTheAdapterReports() {
        final UsageReading reading = reading(false, reader);
        feed(reading, "usage- input=3 output=4");

        assertThat(reading.finish(null).get("reported"))
                .as("named as the line's own fields are")
                .isEqualTo(List.of("input", "cache_read", "output"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anOversizedBodyOrEventCallsNothingAndHasUnknownCounts(boolean stream) {
        final UsageReading reading = reading(stream, reader);
        feed(
                reading,
                (stream ? "data: " : "")
                        + "usage- "
                        + "x".repeat(UsageReading.LIMIT)
                        + " input=999"
                        + (stream ? "\n\n" : ""));

        final var line = reading.finish(null);

        assertThat(reader.calls).as("an overflow calls nothing").isEmpty();
        assertThat(line.get("input")).as("unknown").isNull();
        assertThat(line.get("end"))
                .as("a fully relayed answer is complete even when its usage is unknown")
                .isEqualTo("complete");
    }

    @Test
    void aStreamOverTheWholeAnswerBoundCallsNothing() {
        final UsageReading reading = reading(true, reader);
        final String block = "data: " + "x".repeat(UsageReading.LIMIT / 2) + "\n\n";
        for (int i = 0; i <= UsageReading.ANSWER_LIMIT / (UsageReading.LIMIT / 2); i++) {
            feed(reading, block);
        }

        assertThat(reading.finish(null).get("input")).isNull();
        assertThat(reader.calls).isEmpty();
    }

    @Test
    void eventsThatTogetherPassTheCallLimitAreNotHandedOverAndOneWarningNamesTheAdapter() {
        final UsageReading reading = reading(true, reader);
        final String block = "data: " + "x".repeat(900 * 1024) + "\n\n";
        for (int i = 0; i < 5; i++) {
            feed(reading, block);
        }

        final var line = reading.finish(null);

        assertThat(reader.calls).as("the call would pass the interface's message limit").isEmpty();
        assertThat(line.get("input")).isNull();
        assertThat(line.get("end")).as("the relay itself completed").isEqualTo("complete");
        assertThat(logs).hasSize(1);
        assertThat(logs.getFirst()).contains("test-adapter");
    }

    @Test
    void aRequestThatWouldPassTheCallLimitIsHandedOverEmptyNeverCut() {
        final byte[] big = new byte[UsageReading.CALL_LIMIT];
        java.util.Arrays.fill(big, (byte) 'x');
        final UsageReading reading =
                new UsageReading(
                        "test-adapter",
                        "/v1/example",
                        big,
                        false,
                        reader,
                        java.util.List.of(),
                        logs::add);
        reading.start(false, 200);
        feed(reading, "usage- input=3 output=4");

        final var line = reading.finish(null);

        assertThat(reader.calls.getFirst().request()).isEmpty();
        assertThat(line.get("input")).as("still counted").isEqualTo(3L);
        assertThat(logs).isEmpty();
    }

    @Test
    void aStreamThatEndsWithoutItsClosingBlankLineStillHandsOverItsLastBlock() {
        final UsageReading reading = reading(true, reader);
        feed(reading, "data: usage- input=1\n\ndata: usage-end output=2");

        final var line = reading.finish(null);

        assertThat(reader.calls.getFirst().events())
                .containsExactly("data: usage- input=1", "data: usage-end output=2");
        assertThat(line.get("output")).isEqualTo(2L);
    }

    @Test
    void theWholeAnswerBoundCountsBytesNotCharacters() {
        final UsageReading reading = reading(true, reader);
        // Three bytes a character: counted as characters these would stay far under the bound.
        final String block = "data: " + "\u20ac".repeat(UsageReading.LIMIT / 3 - 16) + "\n\n";
        for (int i = 0; i <= UsageReading.ANSWER_LIMIT / (UsageReading.LIMIT - 64); i++) {
            feed(reading, block);
        }

        reading.finish(null);

        assertThat(reader.calls).isEmpty();
        assertThat(logs).as("past the bound: observed no more, no warning").isEmpty();
    }

    @Test
    void anAdapterThatFailsLeavesUsageUnknownWithOneWarningNamingNoAnswerBytes() {
        final UsageReading reading =
                reading(
                        false,
                        (target, request, stream, events, status, headers) -> {
                            throw new IllegalStateException("PRIVATE_ANSWER_TEXT");
                        });
        feed(reading, "usage- input=3");

        final var line = reading.finish(null);

        assertThat(line.get("input")).isNull();
        assertThat(line.get("end")).as("the relay itself completed").isEqualTo("complete");
        assertThat(logs).hasSize(1);
        assertThat(logs.getFirst()).doesNotContain("PRIVATE_ANSWER_TEXT").contains("read-usage");
    }

    @Test
    void anAdapterThatReadsNothingOrIsAbsentLeavesUsageUnknown() {
        final UsageReading none = reading(false, (t, r, s, e, c, h) -> null);
        feed(none, "usage- input=3");
        assertThat(none.finish(null).get("input")).isNull();

        final UsageReading absent = reading(false, null);
        feed(absent, "usage- input=3");
        assertThat(absent.finish(null).get("input")).isNull();
    }

    @Test
    void theEndIsComposedFromTheStatusTheReaderAndWhoClosedTheAnswer() {
        final UsageReading complete = reading(true, reader);
        feed(complete, "data: usage-end input=1\n\n");
        assertThat(complete.finish(null).get("end")).isEqualTo("complete");

        final UsageReading unfinished = reading(true, reader);
        feed(unfinished, "data: usage- input=1\n\n");
        assertThat(unfinished.finish(null).get("end"))
                .as("the format's own end mark was not seen")
                .isEqualTo("aborted");

        final UsageReading cut = reading(true, reader);
        feed(cut, "data: usage-end input=1\n\n");
        final var cutLine = cut.finish("agent");
        assertThat(cutLine.get("end")).as("closed early").isEqualTo("aborted");
        assertThat(cutLine.get("closed_by")).isEqualTo("agent");

        final UsageReading failed = reading(true, reader);
        feed(failed, "data: usage-end usage-error\n\n");
        assertThat(failed.finish(null).get("end"))
                .as("the adapter saw an error")
                .isEqualTo("error");

        final UsageReading status = reading(false, reader);
        status.start(false, 429);
        feed(status, "usage-end");
        assertThat(status.finish(null).get("end")).as("a non-2xx status").isEqualTo("error");

        final UsageReading withheld = reading(false, reader);
        feed(withheld, "usage-end");
        withheld.withhold();
        assertThat(withheld.finish(null).get("end"))
                .as("an answer the agent never got")
                .isEqualTo("error");
    }

    @Test
    void aReportedCostKeepsItsExactText() {
        final UsageReading reading = reading(false, reader);
        feed(reading, "usage-end cost=0.0123");

        assertThat(reading.finish(null).get("reported_cost")).isEqualTo(Map.of("cost", "0.0123"));
    }

    @Test
    void whatTheAdapterAnswersIsWhatTheLineHolds() {
        final AnswerUsage answer =
                new AnswerUsage(
                        "x",
                        "a",
                        "b",
                        1L,
                        2L,
                        3L,
                        4L,
                        5L,
                        List.of("input"),
                        Map.of("t", 2L),
                        Map.of(),
                        "stop",
                        true,
                        false,
                        null,
                        null);
        final UsageReading reading = reading(false, (t, r, s, e, c, h) -> answer);
        feed(reading, "{}");

        final var line = reading.finish(null);

        assertThat(line)
                .containsEntry("model_asked", "a")
                .containsEntry("model_answered", "b")
                .containsEntry("input", 1L)
                .containsEntry("cache_read", 2L)
                .containsEntry("cache_write", 3L)
                .containsEntry("output", 4L)
                .containsEntry("reasoning", 5L)
                .containsEntry("tools", Map.of("t", 2L))
                .containsEntry("finish_reason", "stop");
    }

    @Test
    void onlyTheDeclaredHeadersAndTheStatusReachTheAdapter() {
        final java.util.List<String> seen = new ArrayList<>();
        final UsageReading reading =
                new UsageReading(
                        "test-adapter",
                        "/v1/example",
                        new byte[0],
                        false,
                        (target, request, stream, events, status, headers) -> {
                            seen.add(status + " " + new java.util.TreeMap<>(headers));
                            return null;
                        },
                        List.of("retry-after", "x-limit-reset"),
                        logs::add);
        reading.start(false, 429);
        reading.headers(
                java.util.Map.of(
                        "Retry-After", List.of("30"),
                        "authorization", List.of("Bearer secret-marker"),
                        "set-cookie", List.of("session=secret-marker"),
                        "x-other", List.of("other")));
        feed(reading, "{}");
        reading.finish(null);

        assertThat(seen)
                .as("the status as the provider sent it, and of the headers only the declared one")
                .containsExactly("429 {retry-after=30}");
    }
}
