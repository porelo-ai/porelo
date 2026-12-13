package org.fuin.porelo.app.task;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Label} asks.
 *
 * @param task The task's container name; "" when the call sent none.
 * @param label The caption, or {@code null} when the call sent none or no string.
 */
public record LabelRequest(String task, @Nullable String label) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static LabelRequest from(final Map<String, Object> fields) {
        return new LabelRequest(
                RequestFields.text(fields, "task"), RequestFields.optionalText(fields, "label"));
    }

    /**
     * Returns the caption to set.
     *
     * @return It, "" when the call sent none, which takes a caption away.
     */
    public String caption() {
        return label == null ? "" : label;
    }
}
