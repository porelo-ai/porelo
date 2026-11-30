package org.fuin.porelo.gate.review;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** Imported evidence without comment, thread, approval, or resolution authority. */
public record ScannerFinding(
        Scanner scanner,
        String rule,
        String level,
        Body body,
        @Nullable LineAnchor anchor,
        int resultIndex,
        boolean importedSuppression) {
    /** Refuses missing fields and classifications outside the scanner profile. */
    public ScannerFinding {
        Objects.requireNonNull(scanner, "scanner");
        Objects.requireNonNull(rule, "rule");
        Objects.requireNonNull(body, "body");
        if (!java.util.Set.of("error", "warning", "note").contains(level) || resultIndex < 0) {
            throw new IllegalArgumentException("invalid scanner finding");
        }
    }
}
