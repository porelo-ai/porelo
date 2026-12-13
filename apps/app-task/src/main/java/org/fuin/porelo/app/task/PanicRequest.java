package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Panic} asks.
 *
 * @param dryRun Whether only to say what would be stopped.
 */
public record PanicRequest(@Nullable Boolean dryRun) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request; a dryRun that is not a boolean reads as {@code null}.
     */
    public static PanicRequest from(final Map<String, Object> fields) {
        return new PanicRequest(RequestFields.optionalFlag(fields, "dryRun"));
    }

    /**
     * Whether the call only asks what would be stopped.
     *
     * @return True only for a dryRun sent as {@code true}.
     */
    public boolean previewOnly() {
        return Boolean.TRUE.equals(dryRun);
    }
}
