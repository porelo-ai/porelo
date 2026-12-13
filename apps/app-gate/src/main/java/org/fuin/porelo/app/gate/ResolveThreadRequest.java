package org.fuin.porelo.app.gate;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code ResolveThread} asks.
 *
 * @param project The project's name; "" when the call sent no string.
 * @param repository The repository; "" when the call sent no string.
 * @param name The waiting push; "" when the call sent no string.
 * @param thread The thread; "" when the call sent no string.
 * @param reopen Whether to open the thread again, or {@code null} when the call sent no boolean.
 */
public record ResolveThreadRequest(
        String project, String repository, String name, String thread, @Nullable Boolean reopen)
        implements WaitingPushNaming {

    /**
     * Reads a call; never refuses one.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static ResolveThreadRequest from(final Map<String, Object> fields) {
        return new ResolveThreadRequest(
                RequestFields.text(fields, "project"),
                RequestFields.text(fields, "repository"),
                RequestFields.text(fields, "name"),
                RequestFields.text(fields, "thread"),
                RequestFields.optionalFlag(fields, "reopen"));
    }

    /**
     * Returns whether the thread is opened again rather than resolved.
     *
     * @return True only when the call said so.
     */
    public boolean reopening() {
        return Boolean.TRUE.equals(reopen);
    }
}
