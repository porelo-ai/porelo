package org.fuin.porelo.app.vault;

import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.fuin.porelo.app.model.CredentialNeeds;

/**
 * What a call of {@code CredentialCheck} asks.
 *
 * @param need The need to answer.
 */
public record CredentialCheckRequest(CredentialNeeds.Need need) {

    /**
     * Reads a call.
     *
     * <p>Within the need, an absent instance or address is none, and a blank function, account or
     * kind is none.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest Naming {@code need}, for one that is missing, of another shape, or holds a
     *     field that is missing, of another type or an address that starts with a dash.
     * @throws org.fuin.porelo.core.credential.CredentialException For an instance or holder no
     *     credential can have.
     * @throws IllegalArgumentException For a need that names both or neither of instance and
     *     address.
     */
    public static CredentialCheckRequest from(final Map<String, Object> fields) {
        return new CredentialCheckRequest(
                RequestFields.object(fields, "need", CredentialCheckRequest::need));
    }

    private static CredentialNeeds.Need need(final Map<String, Object> need) {
        // Every field is read before any is checked as a credential's, so a malformed field is
        // refused before a well-typed one that no credential can have.
        final CredentialInstance instance =
                RequestFields.optionalObject(need, "instance", CredentialInstance::read);
        final String address = RequestFields.optionalText(need, "address");
        final String service = RequestFields.text(need, "service");
        final String function = RequestFields.absent(need, "function");
        final CredentialHolder holder =
                RequestFields.object(need, "holder", CredentialHolder::read);
        final String account = RequestFields.absent(need, "account");
        final String kind = RequestFields.absent(need, "kind");
        return new CredentialNeeds.Need(
                instance == null ? null : instance.credential(),
                address == null ? null : RequestFields.address(address, "address"),
                service,
                function,
                holder.credential(),
                account,
                kind);
    }
}
