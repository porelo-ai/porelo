package org.fuin.porelo.gate.review;

import java.util.List;

/** One translated page; a parent must validate the entire sequence before publication. */
public record ScannerPage(
        List<ScannerFinding> findings,
        int runIndex,
        int runCount,
        int pageIndex,
        int pageCount,
        int inputResults,
        int emittedResults,
        int withheldResults) {
    /** Copies evidence so a caller cannot mutate a translated page. */
    public ScannerPage {
        findings = List.copyOf(findings);
    }
}
