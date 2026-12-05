package org.fuin.porelo.build.api;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * The forge's API and, where Porelo lends one, the token for one call that may also be asked
 * without a token; an adapter keeps neither.
 *
 * @param api The instance's address as the credential names it.
 * @param token The token, lent for this call alone; {@code null} when the call is asked without
 *     one, and then the adapter reads only what the instance shows without a token.
 */
public record OptionalAccess(String api, @Nullable String token) {

    /**
     * Refuses a blank token: a token is lent whole or not at all.
     *
     * @param api The API.
     * @param token The token, or {@code null}.
     */
    public OptionalAccess {
        Objects.requireNonNull(api, "api");
        if (token != null && token.isBlank()) {
            throw new IllegalArgumentException("A token lent for a call is not blank");
        }
    }

    /** Never the token: an access ends up in a message, and a message in a log. */
    @Override
    public String toString() {
        return "OptionalAccess[api=" + api + ", token=" + (token == null ? "none" : "lent") + "]";
    }
}
