package org.fuin.porelo.app.export;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.kernel.PoreloPaths;

/**
 * How far each signal of each destination is, in a file {@code porelod} alone writes: by the
 * destination's id, then by the signal.
 */
final class ExportPositions {

    /** The signal of the log records. */
    static final String LOGS = "logs";

    /** The signal of the spans. */
    static final String SPANS = "spans";

    /** The signal of the metrics. */
    static final String METRICS = "metrics";

    private static final String TOTALS = "totals";

    private final Path file;

    ExportPositions(final Path file) {
        this.file = file;
    }

    static ExportPositions of(final PoreloPaths paths) {
        return new ExportPositions(paths.xdg().state().resolve("telemetry-export-positions.json"));
    }

    /**
     * Returns every kept position.
     *
     * @return Them; none without a file.
     * @throws IOException The file cannot be read or holds something else.
     */
    Map<String, Map<String, ExportProgress>> read() throws IOException {
        return ExportFile.read(
                file,
                Map.of(),
                content -> {
                    final Map<String, Map<String, ExportProgress>> found = new LinkedHashMap<>();
                    content.forEach(
                            (id, signals) -> {
                                final Map<String, ExportProgress> each = new LinkedHashMap<>();
                                ((Map<?, ?>) signals)
                                        .forEach(
                                                (signal, kept) ->
                                                        each.put(
                                                                (String) signal,
                                                                progress((Map<?, ?>) kept)));
                                found.put((String) id, each);
                            });
                    return found;
                });
    }

    /** Replaces every kept position. */
    void write(final Map<String, Map<String, ExportProgress>> positions) throws IOException {
        final Map<String, Object> content = new LinkedHashMap<>();
        positions.forEach(
                (id, signals) -> {
                    final Map<String, Object> each = new LinkedHashMap<>();
                    signals.forEach((signal, progress) -> each.put(signal, written(progress)));
                    content.put(id, each);
                });
        ExportFile.write(file, content);
    }

    /** How far a signal of a destination is: where it starts until something is kept of it. */
    static ExportProgress of(
            final Map<String, Map<String, ExportProgress>> positions,
            final ExportDestination destination,
            final String signal) {
        final ExportProgress kept = positions.getOrDefault(destination.id(), Map.of()).get(signal);
        return kept == null ? ExportProgress.behind(destination.start()) : kept;
    }

    private static Map<String, Object> written(final ExportProgress progress) {
        final Map<String, Object> written = new LinkedHashMap<>();
        written.put("number", progress.done().number());
        written.put("hash", progress.done().hash());
        written.put("sent", progress.sent());
        written.put("refused", progress.refused());
        final ExportProgress.Refusal last = progress.last();
        if (last != null) {
            written.put(
                    "last",
                    Map.of(
                            "at",
                            last.at().toString(),
                            "status",
                            Long.valueOf(last.status()),
                            "words",
                            last.words()));
        }
        if (!progress.totals().equals(ExportTotals.NONE)) {
            written.put(TOTALS, progress.totals().written());
        }
        return written;
    }

    private static ExportProgress progress(final Map<?, ?> kept) {
        final Map<?, ?> last = ExportFile.object(kept, "last");
        return new ExportProgress(
                ExportFile.mark(kept),
                ExportFile.number(kept, "sent"),
                ExportFile.number(kept, "refused"),
                last == null
                        ? null
                        : new ExportProgress.Refusal(
                                Instant.parse(ExportFile.text(last, "at")),
                                Math.toIntExact(ExportFile.number(last, "status")),
                                ExportFile.text(last, "words")),
                kept.get(TOTALS) == null
                        ? ExportTotals.NONE
                        : ExportTotals.read((List<?>) kept.get(TOTALS)));
    }
}
