package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Remove} asks.
 *
 * @param task The task's container name.
 * @param rescue Whether to keep its unpushed work under a ref first.
 * @param force Whether to remove it although it holds work.
 */
public record RemoveRequest(String task, @Nullable Boolean rescue, @Nullable Boolean force) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static RemoveRequest from(final Map<String, Object> fields) {
        return new RemoveRequest(
                RequestFields.text(fields, "task"),
                RequestFields.optionalFlag(fields, "rescue"),
                RequestFields.optionalFlag(fields, "force"));
    }

    /**
     * Whether the call asks for the work's rescue.
     *
     * @return True only for a rescue sent as {@code true}.
     */
    public boolean rescued() {
        return Boolean.TRUE.equals(rescue);
    }

    /**
     * Whether the call forces the removal.
     *
     * @return True only for a force sent as {@code true}.
     */
    public boolean forced() {
        return Boolean.TRUE.equals(force);
    }
}
