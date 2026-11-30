package org.fuin.porelo.gate.review;

import java.util.Objects;

/** Scanner evidence has a separate read result and cannot enter a comment-only result. */
public record ScannerRead(ScannerPage page, Completeness completeness) {
    /** Refuses missing page data or completeness. */
    public ScannerRead {
        Objects.requireNonNull(page, "page");
        Objects.requireNonNull(completeness, "completeness");
    }
}
