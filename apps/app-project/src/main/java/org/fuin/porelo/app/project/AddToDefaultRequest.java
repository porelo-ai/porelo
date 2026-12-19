package org.fuin.porelo.app.project;

import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code AddToDefault} asks.
 *
 * @param upstream The repository's address, which git takes as an argument.
 * @param name The name it gets in 'default', or {@code null} to name it after its address.
 * @param checkout An absolute path in the checkout whose kept subtree addresses are taken over, or
 *     {@code null}.
 */
public record AddToDefaultRequest(
        String upstream, @Nullable String name, @Nullable String checkout) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request; a name that is empty reads as {@code null}.
     * @throws org.fuin.porelo.app.base.BadRequest For an upstream git would read as an option, and
     *     for a checkout that is no absolute path.
     */
    public static AddToDefaultRequest from(final Map<String, Object> fields) {
        final AddToDefaultRequest request =
                new AddToDefaultRequest(
                        RequestFields.address(fields, "upstream"),
                        RequestFields.empty(fields, "name"),
                        RequestFields.absent(fields, "checkout"));
        request.place();
        return request;
    }

    /**
     * Returns the path in the checkout.
     *
     * @return It, or {@code null} when no checkout was named.
     */
    @Nullable Path place() {
        return checkout == null ? null : SubtreePlace.named(checkout, null, null).checkout();
    }
}
