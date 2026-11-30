package org.fuin.porelo.gate.review;

import java.util.Objects;

/** A scanner identity selected by the host, never a report's claimed tool name. */
public record Scanner(String id) {
    /** Refuses an identity that cannot be safely carried in the worker protocol. */
    public Scanner {
        Objects.requireNonNull(id, "id");
        if (!id.matches("[A-Za-z0-9._-]{1,128}")) {
            throw new IllegalArgumentException("invalid scanner identity");
        }
    }
}
