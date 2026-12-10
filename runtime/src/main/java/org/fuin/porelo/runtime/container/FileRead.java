package org.fuin.porelo.runtime.container;

/**
 * How reading a file in a task's container ended.
 *
 * @param outcome What the read found.
 * @param exitCode The exit code of the read, for an outcome of {@link Outcome#FAILED}.
 */
public record FileRead(Outcome outcome, int exitCode) {

    /** What a read found. */
    public enum Outcome {
        /** The file was read into the target. */
        READ,
        /** There is no such file. */
        MISSING,
        /** The path is a link, which is never followed. */
        LINKED,
        /** The path is not a regular file. */
        NOT_A_FILE,
        /** The read failed for another reason; its exit code says which. */
        FAILED
    }
}
