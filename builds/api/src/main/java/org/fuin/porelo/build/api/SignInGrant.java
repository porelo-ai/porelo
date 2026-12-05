package org.fuin.porelo.build.api;

import java.util.LinkedHashMap;
import java.util.Map;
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

        static Kind of(final @Nullable Object wire) {
            for (final Kind kind : values()) {
                if (kind.wire.equals(wire)) {
                    return kind;
                }
            }
            throw new IllegalArgumentException("a sign-in's kind is device or browser");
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

    /**
     * Returns the grant as the contract carries it.
     *
     * @return The answer's fields.
     */
    public Map<String, Object> asMap() {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("kind", kind.wire());
        map.put("authorizationUrl", authorizationUrl);
        map.put("tokenUrl", tokenUrl);
        if (clientId != null) {
            map.put("clientId", clientId);
        }
        map.put("scopes", scopes);
        return map;
    }

    /**
     * Reads a grant from the contract's answer.
     *
     * @param answer The answer's fields.
     * @return The grant.
     * @throws IllegalArgumentException When a field is missing or out of its shape.
     */
    public static SignInGrant of(final Map<String, Object> answer) {
        final Object client = answer.get("clientId");
        if (client != null && !(client instanceof String)) {
            throw new IllegalArgumentException("a sign-in's client id is text");
        }
        return new SignInGrant(
                Kind.of(answer.get("kind")),
                text(answer, "authorizationUrl"),
                text(answer, "tokenUrl"),
                (String) client,
                answer.get("scopes") == null ? "" : text(answer, "scopes"));
    }

    private static String text(final Map<String, Object> answer, final String name) {
        if (!(answer.get(name) instanceof String value)) {
            throw new IllegalArgumentException("a sign-in answers no " + name);
        }
        return value;
    }
}
