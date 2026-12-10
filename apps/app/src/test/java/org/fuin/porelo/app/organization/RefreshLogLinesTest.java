package org.fuin.porelo.app.organization;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** Harm guarded: a line in the organization refresh log that says neither when nor why. */
class RefreshLogLinesTest {

    private final StringWriter log = new StringWriter();

    private final Clock clock =
            Clock.fixed(Instant.parse("2026-01-02T03:04:05.678Z"), ZoneOffset.ofHours(2));

    // A message of several lines would leave all but its first without time, entry or cause.
    @Test
    void everyLineOfAMessageIsPrefixed() {
        final PrintWriter err =
                new PrintWriter(
                        new RefreshLogLines(
                                log, () -> "entry=forge-example cause=key-refused", clock),
                        true);
        err.println("porelo: first\r\n       second");
        assertThat(log.toString())
                .as("each line its own prefix, the time in UTC to the second")
                .isEqualTo(
                        "2026-01-02T03:04:05Z entry=forge-example cause=key-refused porelo: first\n"
                                + "2026-01-02T03:04:05Z entry=forge-example cause=key-refused        second\n");
    }

    // Text flushed without its line's end would reach the log with no prefix at all.
    @Test
    void anOpenLineIsWrittenWholeWhenFlushed() {
        final PrintWriter err =
                new PrintWriter(new RefreshLogLines(log, () -> "entry=none cause=unknown", clock));
        err.print("half a line");
        err.flush();
        err.print("the rest\n");
        err.flush();
        assertThat(log.toString())
                .isEqualTo(
                        "2026-01-02T03:04:05Z entry=none cause=unknown half a line\n"
                                + "2026-01-02T03:04:05Z entry=none cause=unknown the rest\n");
    }
}
