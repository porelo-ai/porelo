package org.fuin.porelo.app.project;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Prune} asks.
 *
 * @param apply Whether to remove what is found; {@code null} reads as false.
 * @param includingWork Whether work nobody reviewed goes too; {@code null} reads as false.
 */
public record PruneRequest(@Nullable Boolean apply, @Nullable Boolean includingWork) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request; a value that is no boolean reads as {@code null}.
     */
    public static PruneRequest from(final Map<String, Object> fields) {
        return new PruneRequest(
                RequestFields.optionalFlag(fields, "apply"),
                RequestFields.optionalFlag(fields, "includingWork"));
    }

    /**
     * Whether the call removes what is found.
     *
     * @return True only for an apply sent as {@code true}.
     */
    public boolean applied() {
        return Boolean.TRUE.equals(apply);
    }

    /**
     * Whether work nobody reviewed goes too.
     *
     * @return True only for an includingWork sent as {@code true}.
     */
    public boolean work() {
        return Boolean.TRUE.equals(includingWork);
    }
}
