package org.fuin.porelo.ecosystem.api;

import org.fuin.porelo.contracts.base.Reading;

/** Reads a document written by hand as the contract's client and server do. */
final class WireDocuments {

    private WireDocuments() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns what was read.
     *
     * @param <T> The contract's record.
     * @param reading What reading the document gave.
     * @return The record.
     * @throws IllegalArgumentException Naming every fault, when the document is none.
     */
    static <T> T read(final Reading<T> reading) {
        final T value = reading.value();
        if (value == null) {
            throw new IllegalArgumentException(String.valueOf(reading.faults()));
        }
        return value;
    }
}
