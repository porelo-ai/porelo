package org.fuin.porelo.build.api;

import org.fuin.porelo.contracts.http.InvalidParameter;
import org.jspecify.annotations.Nullable;

/** Holds a forge service call's members to what the contract's shapes do not say. */
final class Parameters {

    private Parameters() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns the call's API, which may be empty for the forge's own, and the token lent.
     *
     * @param api The API.
     * @param token The token.
     * @return Them.
     * @throws InvalidParameter Naming the token when it is blank.
     */
    static ForgeAccess access(final String api, final String token) {
        return new ForgeAccess(api, required(token, "token"));
    }

    /**
     * Returns the call's API, which is never empty, and the token lent.
     *
     * @param api The API.
     * @param token The token.
     * @return Them.
     * @throws InvalidParameter Naming the API, or the token, when it is blank.
     */
    static ForgeAccess accessAt(final String api, final String token) {
        return new ForgeAccess(required(api, "api"), required(token, "token"));
    }

    /**
     * Returns the call's API, which is never empty, and the token lent, if any.
     *
     * @param api The API.
     * @param token The token, or {@code null} when none was lent.
     * @return Them.
     * @throws InvalidParameter Naming the API when it is blank, or the token when it is given
     *     blank.
     */
    static OptionalAccess optionalAccess(final String api, final @Nullable String token) {
        return new OptionalAccess(required(api, "api"), optional(token, "token"));
    }

    /**
     * Refuses a blank text.
     *
     * @param value What the call gave.
     * @param name The member's name.
     * @return It.
     * @throws InvalidParameter Naming it when it is blank.
     */
    static String required(final String value, final String name) {
        if (value.isBlank()) {
            throw new InvalidParameter(name);
        }
        return value;
    }

    /**
     * Refuses a text the call may leave out but gave blank: absent and blank never mean the same.
     *
     * @param value What the call gave, or {@code null}.
     * @param name The member's name.
     * @return It.
     * @throws InvalidParameter Naming it when it is given blank.
     */
    static @Nullable String optional(final @Nullable String value, final String name) {
        return value == null ? null : required(value, name);
    }
}
