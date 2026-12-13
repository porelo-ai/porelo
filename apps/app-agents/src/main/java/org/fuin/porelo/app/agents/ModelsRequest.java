package org.fuin.porelo.app.agents;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Models} asks.
 *
 * @param provider The provider, by the name Providers reports; "" when the call named none.
 * @param agent The agent whose declared models stand in, or {@code null} to ask only the provider.
 * @param fresh Whether to ask the provider now; {@code null} reads as false.
 */
public record ModelsRequest(String provider, @Nullable String agent, @Nullable Boolean fresh) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws org.fuin.porelo.app.base.BadRequest For an agent sent as anything but a string.
     */
    public static ModelsRequest from(final Map<String, Object> fields) {
        return new ModelsRequest(
                RequestFields.text(fields, "provider"),
                RequestFields.textOrNothing(fields, "agent"),
                RequestFields.optionalFlag(fields, "fresh"));
    }

    /**
     * Whether the call asks the provider now.
     *
     * @return True only for a fresh sent as {@code true}.
     */
    public boolean freshAsked() {
        return Boolean.TRUE.equals(fresh);
    }
}
