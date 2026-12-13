package org.fuin.porelo.app.gate;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * The gate a call of a method that is not read as a request record names, read as the request
 * records read it.
 *
 * @param project The project's name; "" when the call named none.
 * @param upstream The upstream, or {@code null} when the call sent no string.
 * @param repository The repository, or {@code null} when the call sent no string.
 */
public record GateAddress(String project, @Nullable String upstream, @Nullable String repository)
        implements GateNaming {

    /**
     * Reads a call's gate.
     *
     * @param fields What the call carried.
     * @return The gate it names.
     */
    public static GateAddress from(final Map<String, Object> fields) {
        return new GateAddress(
                RequestFields.text(fields, "project"),
                RequestFields.optionalText(fields, "upstream"),
                RequestFields.optionalText(fields, "repository"));
    }
}
