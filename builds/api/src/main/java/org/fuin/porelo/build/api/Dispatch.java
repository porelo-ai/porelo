package org.fuin.porelo.build.api;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.fuin.porelo.contracts.adapter.common.Failed;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/**
 * What the forge services share in answering: an answer of the adapter's that breaches the
 * contract, and a failure of the adapter, both answered as {@code Failed}, never with the lent
 * token.
 */
final class Dispatch {

    /** An Ed25519 public key as the directory answers it: no options, no comment, one line. */
    private static final Pattern ED25519 = Pattern.compile("ssh-ed25519 [A-Za-z0-9+/]+={0,2}");

    /** A host's public key as the directory answers it: its type and its base64, one line. */
    private static final Pattern HOST_KEY =
            Pattern.compile("[a-z0-9][a-z0-9@.-]{0,63} [A-Za-z0-9+/]{1,16384}={0,2}");

    /** A full commit id: SHA-1 or SHA-256, lower case. */
    private static final Pattern COMMIT = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");

    private Dispatch() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Asks the adapter, and answers what it throws as an error of the contract.
     *
     * @param <T> What it answers.
     * @param token The token lent for the call, or {@code null} when none was.
     * @param refusal Gives the contract's error for a refusal of the service's, or {@code null} for
     *     any other failure.
     * @param call The question.
     * @return The answer.
     */
    static <T extends @Nullable Object> T answering(
            final @Nullable String token,
            final Function<RuntimeException, @Nullable ContractException> refusal,
            final Supplier<T> call) {
        try {
            return call.get();
        } catch (ContractException | FunctionNotSupported ex) {
            throw ex;
        } catch (RuntimeException ex) {
            final ContractException refused = refusal.apply(ex);
            throw refused == null ? failed(ex, token) : refused;
        }
    }

    /**
     * Returns {@code Failed} for a failure of the adapter, its text without the token.
     *
     * @param failure What the adapter threw.
     * @param token The token lent for the call, or {@code null} when none was.
     * @return The error to throw.
     */
    private static Failed failed(final RuntimeException failure, final @Nullable String token) {
        final String message = failure.getMessage();
        final String said =
                message == null || message.isBlank() ? failure.getClass().getName() : message;
        return new Failed(token == null || token.isEmpty() ? said : said.replace(token, "(token)"));
    }

    /**
     * Refuses a key that is not exactly {@code ssh-ed25519 <base64>}.
     *
     * @param key The adapter's answer.
     * @return The key.
     */
    static String ed25519(final String key) {
        if (!ED25519.matcher(key).matches()) {
            throw new Failed("The adapter answered a key that is not ssh-ed25519 <base64>");
        }
        return key;
    }

    /**
     * Refuses a host's key that is not exactly {@code <type> <base64>}.
     *
     * @param key The adapter's answer.
     * @return The key.
     */
    static String hostKey(final String key) {
        if (!HOST_KEY.matcher(key).matches()) {
            throw new Failed("The adapter answered a host key that is not <type> <base64>");
        }
        return key;
    }

    /**
     * Refuses a commit id that is not a full one.
     *
     * @param commit The adapter's answer.
     * @return The commit.
     */
    static String commit(final String commit) {
        if (!COMMIT.matcher(commit).matches()) {
            throw new Failed("The adapter answered a commit that is no full commit id");
        }
        return commit;
    }

    /**
     * Refuses an address that is not https.
     *
     * @param address The adapter's answer.
     * @return The address.
     */
    static String https(final String address) {
        final URI uri;
        try {
            uri = new URI(address);
        } catch (URISyntaxException ex) {
            throw new Failed("The adapter answered an address that is not https");
        }
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null) {
            throw new Failed("The adapter answered an address that is not https");
        }
        return address;
    }
}
