package org.fuin.porelo.gate.review;

import java.io.IOException;

/** A fixed refusal word; neither parser messages nor report values leave the worker. */
public final class ScannerRefused extends IOException {
    @java.io.Serial private static final long serialVersionUID = 1L;

    /** Constructs a refusal from one of the importer's fixed rule words. */
    public ScannerRefused(String rule) {
        super(rule);
    }
}
