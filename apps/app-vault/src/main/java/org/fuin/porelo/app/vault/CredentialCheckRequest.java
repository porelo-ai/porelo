package org.fuin.porelo.app.vault;

import java.util.LinkedHashMap;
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
     * <p>Within the need, an absent instance or address is none, an address of another type is "",
     * and service, function, account and kind read as text that may be absent.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest Naming {@code need}, {@code instance}, {@code address}, {@code holder} or
     *     a field of these.
     * @throws org.fuin.porelo.core.credential.CredentialException For an instance or holder no
     *     credential can have.
     * @throws IllegalArgumentException For a need that names both or neither of instance and
     *     address.
     */
    public static CredentialCheckRequest from(final Map<String, Object> fields) {
        if (!(fields.get("need") instanceof Map<?, ?> raw)) {
            throw new BadRequest("need");
        }
        final Map<String, Object> need = new LinkedHashMap<>();
        raw.forEach((name, value) -> need.put(String.valueOf(name), value));
        return new CredentialCheckRequest(
                new CredentialNeeds.Need(
                        need.get("instance") == null
                                ? null
                                : CredentialInstance.read(need.get("instance")).credential(),
                        need.get("address") == null ? null : RequestFields.address(need, "address"),
                        RequestFields.text(need, "service"),
                        RequestFields.absent(need, "function"),
                        CredentialHolder.read(need.get("holder")).credential(),
                        RequestFields.absent(need, "account"),
                        RequestFields.absent(need, "kind")));
    }
}
