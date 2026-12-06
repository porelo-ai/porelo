package org.fuin.porelo.app.task;

import java.util.Objects;

/**
 * One thing a start says while it runs, kept with the stream it goes to, so a command line still
 * keeps progress on its output and warnings on its error stream.
 *
 * @param stream Where it goes.
 * @param kind What it is.
 * @param text Its text: a line without its end for {@link Kind#SAID} and {@link Kind#WARNING},
 *     empty for {@link Kind#BLANK}, and the characters as printed, line ends included, for {@link
 *     Kind#PRINTED}.
 */
public record Notice(Stream stream, Kind kind, String text) {

    /** The stream a notice goes to. */
    public enum Stream {
        /** Progress. */
        OUT,
        /** Warnings and refusals. */
        ERR
    }

    /** What a notice is. */
    public enum Kind {
        /** A line of progress. */
        SAID,
        /** An empty line between parts of the progress. */
        BLANK,
        /** A line that warns, on the error stream. */
        WARNING,
        /**
         * Text a part of the start printed to a writer, as it printed it: a line, several, or the
         * start of one, such as a question waiting for its answer.
         */
        PRINTED
    }

    /**
     * Checks that the kind fits its stream and its text.
     *
     * @param stream Where it goes.
     * @param kind What it is.
     * @param text Its text.
     */
    public Notice {
        Objects.requireNonNull(stream, "a notice goes to a stream");
        Objects.requireNonNull(kind, "a notice has a kind");
        Objects.requireNonNull(text, "a notice has a text, empty for a blank line");
        switch (kind) {
            case SAID, BLANK -> {
                if (stream != Stream.OUT) {
                    throw new IllegalArgumentException(kind + " goes to the output");
                }
            }
            case WARNING -> {
                if (stream != Stream.ERR) {
                    throw new IllegalArgumentException("a warning goes to the error stream");
                }
            }
            case PRINTED -> {
                // Either stream, any text.
            }
        }
        if (kind == Kind.BLANK && !text.isEmpty()) {
            throw new IllegalArgumentException("a blank line has no text");
        }
    }

    /**
     * A line of progress.
     *
     * @param line The line, without its end.
     * @return The notice.
     */
    public static Notice said(final String line) {
        return new Notice(Stream.OUT, Kind.SAID, line);
    }

    /**
     * An empty line of progress.
     *
     * @return The notice.
     */
    public static Notice blank() {
        return new Notice(Stream.OUT, Kind.BLANK, "");
    }

    /**
     * A line that warns.
     *
     * @param line The line, without its end.
     * @return The notice.
     */
    public static Notice warning(final String line) {
        return new Notice(Stream.ERR, Kind.WARNING, line);
    }

    /**
     * Text a part of the start printed to a writer.
     *
     * @param stream The writer's stream.
     * @param text The characters, as printed.
     * @return The notice.
     */
    public static Notice printed(final Stream stream, final String text) {
        return new Notice(stream, Kind.PRINTED, text);
    }
}
