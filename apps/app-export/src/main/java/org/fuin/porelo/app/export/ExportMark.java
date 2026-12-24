package org.fuin.porelo.app.export;

/**
 * A line of the event log, by its number and its hash, so that another log is told from this one.
 *
 * @param number Its number; 0 stands before the first line.
 * @param hash Its hash, empty before the first line.
 */
record ExportMark(long number, String hash) {

    /** Before the first line. */
    static final ExportMark NONE = new ExportMark(0, "");
}
