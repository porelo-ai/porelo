package org.fuin.porelo.app.project;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code AddToDefault} asks.
 *
 * @param upstream The repository's address, which git takes as an argument; "" when the call named
 *     none.
 * @param name The name it gets in 'default', or {@code null} to name it after its address.
 */
public record AddToDefaultRequest(String upstream, @Nullable String name) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request; a name that is empty or no string reads as {@code null}.
     * @throws org.fuin.porelo.app.base.BadRequest For an upstream git would read as an option.
     */
    public static AddToDefaultRequest from(final Map<String, Object> fields) {
        return new AddToDefaultRequest(
                RequestFields.address(fields, "upstream"), RequestFields.empty(fields, "name"));
    }
}
