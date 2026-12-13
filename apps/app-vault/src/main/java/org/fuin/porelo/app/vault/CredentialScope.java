package org.fuin.porelo.app.vault;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.fuin.porelo.core.credential.Credential;

/**
 * The service, and some of its functions, a credential is narrowed to: the contract's {@code
 * CredentialException}.
 *
 * @param service The service.
 * @param functions Its functions as sent.
 */
public record CredentialScope(String service, List<String> functions) {

    /**
     * Reads the exception a call carries.
     *
     * @param exception The exception's own fields, as the call carried them.
     * @return It.
     * @throws BadRequest Naming a field of the exception that is missing or of another type.
     */
    public static CredentialScope read(final Map<String, Object> exception) {
        return new CredentialScope(
                RequestFields.text(exception, "service"),
                RequestFields.strings(exception, "functions"));
    }

    /**
     * Returns the scope a credential names.
     *
     * @return It.
     */
    public Credential.Scope credential() {
        return new Credential.Scope(service, functions);
    }
}
