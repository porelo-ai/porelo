package org.fuin.porelo.app.egress;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code SetClearance} asks.
 *
 * @param task The running task, by name.
 * @param mode The mode to set.
 * @param dryRun Whether only to say what would change; {@code null} reads as false.
 */
public record SetClearanceRequest(String task, String mode, @Nullable Boolean dryRun) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static SetClearanceRequest from(final Map<String, Object> fields) {
        return new SetClearanceRequest(
                RequestFields.text(fields, "task"),
                RequestFields.text(fields, "mode"),
                RequestFields.optionalFlag(fields, "dryRun"));
    }

    /**
     * Whether the call asks only for a preview.
     *
     * @return True only for a dryRun sent as {@code true}.
     */
    public boolean preview() {
        return Boolean.TRUE.equals(dryRun);
    }
}
