package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Prepare} asks.
 *
 * @param project The project, by name or by the path this machine reports; "" when the call named
 *     none or sent no string.
 * @param agent The agent, or {@code null} when none, a blank one or no string was sent.
 * @param rebuild How much to build again, or {@code null} when none or no string was sent.
 * @param dryRun Whether only to say what would be built, or {@code null}.
 */
public record PrepareRequest(
        String project,
        @Nullable String agent,
        @Nullable String rebuild,
        @Nullable Boolean dryRun) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static PrepareRequest from(final Map<String, Object> fields) {
        return new PrepareRequest(
                RequestFields.text(fields, "project"),
                RequestFields.absent(fields, "agent"),
                RequestFields.optionalText(fields, "rebuild"),
                RequestFields.optionalFlag(fields, "dryRun"));
    }
}
