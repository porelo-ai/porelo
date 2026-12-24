package org.fuin.porelo.app.export;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.telemetry.RecordSender.FinishedSpan;
import org.fuin.porelo.telemetry.SendAnswer;
import org.jspecify.annotations.Nullable;

/**
 * The line that ends a run as the run's one span.
 *
 * <p>Its ids are made from the run's alone, so a span sent twice is the same span.
 */
final class SpanSignal implements ExportSignal<FinishedSpan> {

    @Override
    public String word() {
        return ExportPositions.SPANS;
    }

    @Override
    public boolean goesTo(final ExportDestination destination) {
        return destination.kinds().contains(ExportKind.LIFECYCLE);
    }

    @Override
    public @Nullable FinishedSpan of(final Map<String, Object> line, final Instant at) {
        final Map<?, ?> values = ExportLine.values(line);
        final String run = ExportLine.run(line);
        // Only the line that ended the run holds its start.
        final Instant began =
                values.get("began") instanceof String text ? ExportLine.instant(text) : null;
        if (run == null || began == null) {
            return null;
        }
        return new FinishedSpan(
                "task run",
                run,
                id(run),
                began,
                // The clock may have been set back while the run was open.
                at.isBefore(began) ? began : at,
                "failed".equals(ExportLine.outcome(values)),
                ExportLine.about(line));
    }

    /** The span's id: the first 8 bytes of a hash of the run's, which is never all zero. */
    private static String id(final String run) {
        final byte[] hash;
        try {
            hash =
                    MessageDigest.getInstance("SHA-256")
                            .digest(("task run " + run).getBytes(StandardCharsets.UTF_8));
        } catch (final NoSuchAlgorithmException ex) {
            throw new IllegalStateException("every Java has SHA-256", ex);
        }
        final String id = HexFormat.of().formatHex(hash, 0, 8);
        return id.equals("0".repeat(16)) ? "0".repeat(15) + "1" : id;
    }

    @Override
    public SendAnswer send(
            final ExportCollector collector,
            final ExportDestination destination,
            final ExportProgress before,
            final List<FinishedSpan> batch,
            final Duration within) {
        return collector.spans(batch, within);
    }
}
