package org.fuin.porelo.app.vault;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.core.credential.Credential;
import org.jspecify.annotations.Nullable;

/**
 * The service, and some of its functions, a credential is narrowed to: the contract's {@code
 * CredentialException}.
 *
 * @param service The service.
 * @param functions Its functions as sent; empty when no list was sent.
 */
public record CredentialScope(String service, List<String> functions) {

    /**
     * Reads the exception a call carries.
     *
     * @param exception What the call carried under {@code exception}.
     * @return It.
     * @throws BadRequest Naming {@code exception.service} or {@code exception.functions}, for a
     *     service or function that is no string.
     */
    public static CredentialScope read(final Map<?, ?> exception) {
        return new CredentialScope(
                CredentialHolder.given(exception.get("service"), "exception.service"),
                exception.get("functions") instanceof List<?> functions
                        ? functions.stream()
                                .map(
                                        function ->
                                                CredentialHolder.given(
                                                        function, "exception.functions"))
                                .toList()
                        : List.of());
    }

    /**
     * Returns the scope a credential names.
     *
     * @return It.
     */
    public Credential.Scope credential() {
        return new Credential.Scope(service, functions);
    }

    /**
     * Reads an exception that may be absent.
     *
     * @param value What the call carried under {@code exception}.
     * @return It, or {@code null} when no object was sent.
     */
    static @Nullable CredentialScope optional(final @Nullable Object value) {
        return value instanceof Map<?, ?> exception ? read(exception) : null;
    }
}
