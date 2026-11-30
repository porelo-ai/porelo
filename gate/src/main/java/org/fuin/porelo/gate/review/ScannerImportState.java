package org.fuin.porelo.gate.review;

import java.util.List;

/** Durable import outcome; held or failed imports expose no page prefix. */
public record ScannerImportState(String id, Status status, String reason, List<String> hashes) {
    /** Import state, separate from a review's decision or its threads. */
    public enum Status {
        HELD,
        PARTIAL,
        FAILED,
        COMPLETE
    }

    /** Copies the published page hashes. */
    public ScannerImportState {
        hashes = List.copyOf(hashes);
    }
}
