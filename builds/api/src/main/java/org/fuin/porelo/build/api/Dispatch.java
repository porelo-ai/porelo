package org.fuin.porelo.build.api;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Map;
import java.util.regex.Pattern;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.jspecify.annotations.Nullable;

/**
 * What the directory, administration and review list, close and fork dispatch shares: an answer
 * that breaches the contract, and a failure of the adapter, both answered as the interface's {@code
 * Failed}, never with the lent token.
 */
final class Dispatch {

    /** An Ed25519 public key as the directory answers it: no options, no comment, one line. */
    private static final Pattern ED25519 = Pattern.compile("ssh-ed25519 [A-Za-z0-9+/]+={0,2}");

    /** A full commit id: SHA-1 or SHA-256, lower case. */
    private static final Pattern COMMIT = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");

    private Dispatch() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns the interface's {@code Failed} saying why.
     *
     * @param iface The interface.
     * @param message Why; holds no token.
     * @return The error to throw.
     */
    static VarlinkException failed(final String iface, final String message) {
        return new VarlinkException(iface + ".Failed", Map.of("message", message));
    }

    /**
     * Returns the interface's {@code Failed} for a failure of the adapter, its text without the
     * token lent for the call.
     *
     * @param iface The interface.
     * @param failure What the adapter threw.
     * @param token The token lent for the call, or {@code null} when none was.
     * @return The error to throw.
     */
    static VarlinkException failed(
            final String iface, final RuntimeException failure, final @Nullable String token) {
        final String message = failure.getMessage();
        String said = message == null || message.isBlank() ? failure.getClass().getName() : message;
        if (token != null && !token.isEmpty()) {
            said = said.replace(token, "(token)");
        }
        return failed(iface, said);
    }

    /**
     * Refuses a key that is not exactly {@code ssh-ed25519 <base64>}.
     *
     * @param iface The interface.
     * @param key The adapter's answer.
     * @return The key.
     */
    static String ed25519(final String iface, final String key) {
        if (!ED25519.matcher(key).matches()) {
            throw failed(iface, "The adapter answered a key that is not ssh-ed25519 <base64>");
        }
        return key;
    }

    /**
     * Refuses a commit id that is not a full one.
     *
     * @param iface The interface.
     * @param commit The adapter's answer.
     * @return The commit.
     */
    static String commit(final String iface, final String commit) {
        if (!COMMIT.matcher(commit).matches()) {
            throw failed(iface, "The adapter answered a commit that is no full commit id");
        }
        return commit;
    }

    /**
     * Refuses an address that is not https.
     *
     * @param iface The interface.
     * @param address The adapter's answer.
     * @return The address.
     */
    static String https(final String iface, final String address) {
        final URI uri;
        try {
            uri = new URI(address);
        } catch (URISyntaxException ex) {
            throw failed(iface, "The adapter answered an address that is not https");
        }
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null) {
            throw failed(iface, "The adapter answered an address that is not https");
        }
        return address;
    }
}
