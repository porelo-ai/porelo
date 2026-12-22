package org.fuin.porelo.ecosystem.api;

import java.util.List;

/**
 * What a plugin recognized in a directory.
 *
 * @param findings The values it recognized.
 * @param unplaced What it read and can place in no part.
 */
public record Detection(List<Finding> findings, List<Unplaced> unplaced) {

    /** Constructor. */
    public Detection {
        findings = List.copyOf(findings);
        unplaced = List.copyOf(unplaced);
    }
}
