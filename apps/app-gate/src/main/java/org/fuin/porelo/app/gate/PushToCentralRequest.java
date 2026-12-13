package org.fuin.porelo.app.gate;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code PushToCentral} asks.
 *
 * @param project The project's name.
 * @param repositories The repositories selected, or {@code null} when the call sent none.
 */
public record PushToCentralRequest(String project, @Nullable List<String> repositories) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest Naming the first field that is missing or of another type.
     */
    public static PushToCentralRequest from(final Map<String, Object> fields) {
        return new PushToCentralRequest(
                RequestFields.text(fields, "project"),
                RequestFields.optionalStrings(fields, "repositories"));
    }

    /**
     * Returns the repositories the push selects.
     *
     * @return Them, empty for every repository of the person's configuration.
     */
    public List<String> selected() {
        return repositories == null ? List.of() : repositories;
    }
}
