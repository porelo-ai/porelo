package org.fuin.porelo.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A kind is missing only where a request's answer reported it and the reply left it out, so a task
 * whose every request answered in full reads as exact, whatever its agent's format.
 */
class UsageSumsTest {

    private static final String WIDE =
            "{\"time\":\"2026-01-01T10:00:00Z\",\"format\":\"wide\",\"input\":10,"
                    + "\"cache_read\":2,\"cache_write\":3,\"output\":4,\"reasoning\":null,"
                    + "\"reported\":[\"input\",\"cache_read\",\"cache_write\",\"output\"],"
                    + "\"end\":\"complete\"}\n";
    private static final String NARROW =
            "{\"time\":\"2026-01-01T10:00:00Z\",\"format\":\"narrow\",\"input\":10,"
                    + "\"cache_read\":2,\"cache_write\":null,\"output\":4,\"reasoning\":1,"
                    + "\"reported\":[\"input\",\"cache_read\",\"output\",\"reasoning\"],"
                    + "\"end\":\"complete\"}\n";

    private static UsageSums.Totals totals(Path dir, String record) throws Exception {
        final Path file = dir.resolve("usage.jsonl");
        Files.writeString(file, record);
        return UsageSums.read(file, ZoneId.of("UTC")).totals();
    }

    @Test
    void completeRequestsMissNoKindTheirAnswerDoesNotReport(@TempDir Path dir) throws Exception {
        final var totals = totals(dir, WIDE.repeat(3) + NARROW.repeat(3));

        assertThat(totals.fields())
                .as("input, cache read, cache write, output, reasoning")
                .containsExactly(
                        new UsageSums.Count(60L, 0),
                        new UsageSums.Count(12L, 0),
                        new UsageSums.Count(9L, 0),
                        new UsageSums.Count(24L, 0),
                        new UsageSums.Count(3L, 0));
    }

    @Test
    void aKindNoRequestReportedStaysUnknownWithoutBeingMissing(@TempDir Path dir) throws Exception {
        final var totals = totals(dir, WIDE.repeat(3));

        assertThat(totals.fields().get(4))
                .as("reasoning of the wide answers alone")
                .isEqualTo(new UsageSums.Count(null, 0));
    }

    @Test
    void aCutRequestStillMissesAKindItsAnswerReports(@TempDir Path dir) throws Exception {
        final String cut =
                "{\"time\":\"2026-01-01T10:00:00Z\",\"format\":\"wide\",\"input\":7,"
                        + "\"cache_read\":null,\"cache_write\":null,\"output\":null,"
                        + "\"reasoning\":null,"
                        + "\"reported\":[\"input\",\"cache_read\",\"cache_write\",\"output\"],"
                        + "\"end\":\"aborted\"}\n";

        final var totals = totals(dir, WIDE + cut);

        assertThat(totals.fields())
                .containsExactly(
                        new UsageSums.Count(17L, 0),
                        new UsageSums.Count(2L, 1),
                        new UsageSums.Count(3L, 1),
                        new UsageSums.Count(4L, 1),
                        new UsageSums.Count(null, 0));
    }

    @Test
    void aLineThatNamesNoKindsMissesEveryKindItLeftOut(@TempDir Path dir) throws Exception {
        final String unknown =
                "{\"time\":\"2026-01-01T10:00:00Z\",\"format\":\"other\",\"input\":5}\n"
                        + "{\"time\":\"2026-01-01T10:00:00Z\",\"input\":5}\n";

        final var totals = totals(dir, unknown);

        assertThat(totals.fields())
                .containsExactly(
                        new UsageSums.Count(10L, 0),
                        new UsageSums.Count(null, 2),
                        new UsageSums.Count(null, 2),
                        new UsageSums.Count(null, 2),
                        new UsageSums.Count(null, 2));
    }

    @Test
    void theFormatsNameDecidesNothing(@TempDir Path dir) throws Exception {
        // The same name as a format porelo once knew, reporting a different set: the line's kinds
        // rule.
        final String lines =
                "{\"time\":\"2026-01-01T10:00:00Z\",\"format\":\"messages\",\"input\":1,"
                        + "\"output\":2,\"reported\":[\"input\",\"output\"]}\n";

        final var totals = totals(dir, lines);

        assertThat(totals.fields().stream().mapToLong(UsageSums.Count::missing).sum())
                .as("missing over every kind")
                .isZero();
        assertThat(totals.requests()).as("requests").isEqualTo(1);
    }

    @Test
    void reportedKindsThatAreNoListMakeTheLineUnreadable(@TempDir Path dir) throws Exception {
        final String bad =
                "{\"time\":\"2026-01-01T10:00:00Z\",\"input\":5,\"reported\":\"input\"}\n";

        final var totals = totals(dir, bad);

        assertThat(totals.requests()).as("still a request, nothing known of it").isEqualTo(1);
        assertThat(totals.fields().getFirst()).isEqualTo(new UsageSums.Count(null, 1));
    }
}
