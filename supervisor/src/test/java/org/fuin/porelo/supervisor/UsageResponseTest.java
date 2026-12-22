package org.fuin.porelo.supervisor;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.UsageSums;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class UsageResponseTest {
    private static final String ANSWER =
            """
            event: start
            data: usage- model=answered-model input=70 cache=30 output=1

            event: delta
            data: usage- output=20 stop=end_turn

            event: stop
            data: usage-end

            """;

    private Path record(Path dir, String answer, int chunk, int status) {
        final Path file = dir.resolve("usage.jsonl");
        final var observation =
                new UsageObservation(
                        new UsageReading(
                                "test-adapter",
                                "/v1/example?beta=true",
                                "{\"model\":\"requested-model\",\"stream\":true}"
                                        .getBytes(StandardCharsets.UTF_8),
                                false,
                                new NeutralReader(),
                                java.util.List.of(),
                                line -> {}),
                        new VaultProxy.Usage(
                                file, "test-worker", "example", "test-entry", null, null, null),
                        "example",
                        "test-entry",
                        "",
                        "");
        // The broker supplies false for an application/json response, even to a streamed request.
        observation.start(false, status);
        final byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
        for (int at = 0; at < bytes.length; ) {
            final int length = Math.min(at == 0 ? chunk : 8192, bytes.length - at);
            final byte[] part = java.util.Arrays.copyOfRange(bytes, at, at + length);
            observation.accept(part, part.length);
            at += length;
        }
        observation.finish(true);
        observation.awaitUntil(System.nanoTime() + TimeUnit.SECONDS.toNanos(5));
        return file;
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 7, 8192})
    void aStreamLabeledJsonKeepsItsModelAndBillableTokens(int chunk, @TempDir Path dir)
            throws Exception {
        // Lost response framing must not erase the model and durable billing counts.
        final Path file = record(dir, ANSWER, chunk, 200);
        final var lines = Files.readAllLines(file);
        assertThat(lines).hasSize(1);
        final var line = (Map<?, ?>) Json.parseDecimals(lines.getFirst());
        assertThat(line.get("model_asked")).isEqualTo("requested-model");
        assertThat(line.get("model_answered")).isEqualTo("answered-model");
        assertThat(line.get("end")).isEqualTo("complete");
        for (final var count : Map.of("input", 70L, "cache_read", 30L, "output", 20L).entrySet())
            assertThat(line.get(count.getKey()))
                    .isEqualTo(java.math.BigDecimal.valueOf(count.getValue()));
        assertThat(line.get("reasoning")).isNull();
        final var usage = UsageSums.read(file, ZoneId.of("UTC"));
        assertThat(usage.state()).isEqualTo("available");
        assertThat(usage.models())
                .extracting(UsageSums.Group::name)
                .containsExactly("answered-model");
        assertThat(usage.totals())
                .isEqualTo(
                        new UsageSums.Totals(
                                1,
                                java.util.List.of(
                                        new UsageSums.Count(70L, 0),
                                        new UsageSums.Count(30L, 0),
                                        // The format carries no cache write: unknown, never
                                        // missing.
                                        new UsageSums.Count(null, 0),
                                        new UsageSums.Count(20L, 0),
                                        new UsageSums.Count(null, 0))));
    }

    @Test
    void aFailedAnswerIsAnErrorAndItsKindsAreMissingNotZero(@TempDir Path dir) throws Exception {
        final Path file = record(dir, "event: error\ndata: usage-error PRIVATE_ERROR\n\n", 1, 200);
        final String json = Files.readString(file);
        assertThat(json).doesNotContain("PRIVATE_ERROR");
        final var line = (Map<?, ?>) Json.parseDecimals(json);
        assertThat(line.get("end")).isEqualTo("error");
        assertThat(line.get("model_answered")).isNull();
        final var usage = UsageSums.read(file, ZoneId.of("UTC"));
        assertThat(usage.totals().requests()).isEqualTo(1);
        assertThat(usage.models()).extracting(UsageSums.Group::name).containsExactly("unknown");
        assertThat(usage.totals().fields())
                .as("the kinds the format reports are missing; the ones it never reports are not")
                .containsExactly(
                        new UsageSums.Count(null, 1),
                        new UsageSums.Count(null, 1),
                        new UsageSums.Count(null, 0),
                        new UsageSums.Count(null, 1),
                        new UsageSums.Count(null, 0));
    }

    @Test
    void aRejectedRequestDoesNotInventAnAnsweringModelOrFreeTokens(@TempDir Path dir)
            throws Exception {
        final Path file = record(dir, "{\"error\":\"PRIVATE_ERROR usage-error\"}", 7, 401);
        final String json = Files.readString(file);
        assertThat(json).doesNotContain("PRIVATE_ERROR");
        final var line = (Map<?, ?>) Json.parseDecimals(json);
        assertThat(line.get("end")).isEqualTo("error");
        assertThat(line.get("model_answered")).isNull();
        assertThat(UsageSums.read(file, ZoneId.of("UTC")).totals().requests()).isEqualTo(1);
    }

    @Test
    void aLineThatNamesNoKindsCountsEveryKindMissing(@TempDir Path dir) throws Exception {
        // Usage unknown: no adapter answer, so nothing says which kinds the answer would have
        // carried.
        final Path file = dir.resolve("usage.jsonl");
        Files.writeString(file, "{\"time\":\"2026-01-01T00:00:00Z\",\"input\":null}\n");

        assertThat(UsageSums.read(file, ZoneId.of("UTC")).totals().fields())
                .allSatisfy(count -> assertThat(count.missing()).isEqualTo(1));
    }
}
