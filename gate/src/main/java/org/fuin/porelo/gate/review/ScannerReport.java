package org.fuin.porelo.gate.review;

import java.util.List;
import org.jspecify.annotations.Nullable;

/** Bounded worker projection, before the profile writer and the single translator. */
public record ScannerReport(List<ScanRun> runs) {
    /** Copies the projected runs. */
    public ScannerReport {
        runs = List.copyOf(runs);
    }

    /** A raw run's explicit completeness and counted results, including results not emitted. */
    public record ScanRun(
            List<Diagnostic> diagnostics, int inputResults, Completeness completeness) {
        /** Copies the projected diagnostics. */
        public ScanRun {
            diagnostics = List.copyOf(diagnostics);
        }
    }

    /** Safe plain text and a logical path, with no content or executable report fields. */
    public record Diagnostic(
            String rule,
            String level,
            String text,
            @Nullable String path,
            int start,
            int end,
            int index,
            boolean suppressed,
            boolean withheld) {}
}
