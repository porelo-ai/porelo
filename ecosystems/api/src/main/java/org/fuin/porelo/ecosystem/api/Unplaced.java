package org.fuin.porelo.ecosystem.api;

/**
 * Something a plugin read and can place in no part. Never a credential's value.
 *
 * @param file Where it is, relative to the directory or the home.
 * @param line Its line, 0 when the file has no line for it.
 * @param note What it is.
 */
public record Unplaced(String file, int line, String note) {

    /**
     * Constructor.
     *
     * @throws IllegalArgumentException Without a file, or with a negative line.
     */
    public Unplaced {
        if (file.isBlank()) {
            throw new IllegalArgumentException("an unplaced value needs a file");
        }
        if (line < 0) {
            throw new IllegalArgumentException(
                    "an unplaced value in " + file + " has line " + line);
        }
    }
}
