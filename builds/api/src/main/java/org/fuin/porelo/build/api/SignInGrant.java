package org.fuin.porelo.build.api;

import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * How an instance grants a token to a person's sign-in: the answer of the review service's optional
 * function {@code sign-in}.
 *
 * <p>It holds no secret: the client id of a sign-in is public, and the addresses are the forge's.
 *
 * @param kind How the person decides: at a code shown on this machine, or in a browser that comes
 *     back to this machine's loopback.
 * @param authorizationUrl The device authorization address for {@link Kind#DEVICE}, the browser
 *     authorization address for {@link Kind#BROWSER}.
 * @param tokenUrl Where the grant is turned into a token and where a token is renewed.
 * @param clientId The client's public id; {@code null} where the instance has none to give, which
 *     Porelo refuses by naming the setting that holds it.
 * @param scopes The scopes the services need, separated by spaces; empty for none.
 */
public record SignInGrant(
        Kind kind,
        String authorizationUrl,
        String tokenUrl,
        @Nullable String clientId,
        String scopes) {

    /** How a person decides a sign-in. */
    public enum Kind {

        /** A code is shown on this machine and typed where the person is: RFC 8628. */
        DEVICE("device"),

        /** The browser is sent to the forge and comes back to this machine's loopback. */
        BROWSER("browser");

        private final String wire;

        Kind(final String wire) {
            this.wire = wire;
        }

        /**
         * Returns the kind's name on the wire.
         *
         * @return It.
         */
        public String wire() {
            return wire;
        }
    }

    /** The most characters an address, a client id or the scopes have. */
    static final int MOST = 2048;

    private static final Pattern ADDRESS = Pattern.compile("https?://[^\\s]{1,2040}");

    /**
     * Refuses an answer that cannot be a grant: an address that is no http(s) address, a client id
     * or scopes with control characters, or anything past its bound.
     */
    public SignInGrant {
        address("authorizationUrl", authorizationUrl);
        address("tokenUrl", tokenUrl);
        if (clientId != null && !plain(clientId)) {
            throw new IllegalArgumentException("a sign-in's client id is plain text");
        }
        if (clientId != null && clientId.isBlank()) {
            clientId = null;
        }
        if (!plain(scopes) && !scopes.isEmpty()) {
            throw new IllegalArgumentException("a sign-in's scopes are plain text");
        }
    }

    private static void address(final String name, final String value) {
        if (!ADDRESS.matcher(value).matches() || value.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("a sign-in's " + name + " is an http(s) address");
        }
    }

    private static boolean plain(final String text) {
        return text.length() <= MOST && text.chars().noneMatch(Character::isISOControl);
    }
}
