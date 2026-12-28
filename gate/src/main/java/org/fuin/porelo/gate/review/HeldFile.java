package org.fuin.porelo.gate.review;

import org.jspecify.annotations.Nullable;

/**
 * The file a held comment refers to, on both sides of its change.
 *
 * @param commit The item's commit, which the new side was read at.
 * @param base The commit the old side is read at, or null when the push has none or it is not
 *     known.
 * @param before The file at the base, or null when there is none.
 * @param after The file at the commit, or null when there is none.
 */
public record HeldFile(
        String commit, @Nullable String base, @Nullable Content before, @Nullable Content after) {

    /** One side's file: its bytes, or why they are withheld. */
    public sealed interface Content {}

    /**
     * A file's bytes, exactly as the commit has them.
     *
     * @param bytes They.
     */
    public record Whole(byte[] bytes) implements Content {}

    /** Why a file's bytes are not given. */
    public enum Withheld implements Content {
        /** Above {@link HeldFiles#MOST}, or Git met its limit of memory or time. */
        TOO_LARGE,
        /** A link, there or above it, a submodule or a directory; never followed. */
        NOT_A_REGULAR_FILE,
        /**
         * The mirror no longer holds the side's commit, or which base the item had was never kept.
         */
        COMMIT_GONE
    }
}
