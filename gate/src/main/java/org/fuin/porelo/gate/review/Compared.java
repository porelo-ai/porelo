package org.fuin.porelo.gate.review;

import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * What a held item's run compared its commit with, kept with the item, so a later run at the place
 * does not take it away.
 *
 * @param base The commit, in full, or null when the run's push has none to compare with.
 */
public record Compared(@Nullable String base) {

    private static final Pattern COMMIT = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");

    /** Refuses a commit not in full. */
    public Compared {
        if (base != null && !COMMIT.matcher(base).matches()) {
            throw new IllegalArgumentException("the base is not a full commit id");
        }
    }
}
