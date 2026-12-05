package org.fuin.porelo.core.credential;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * What a use of a credential states: the instance it reaches, the service and function it serves,
 * whose credential it must be and, where an act depends on one, the account.
 *
 * <p>Nothing here names a credential: the need is answered from the records of the instance by
 * {@link CredentialRegistry#answer}, and the instance's path is where below its address the act
 * happens, such as the repository's path.
 *
 * @param instance The adapter, the address of its instance and the path below it the act is at.
 * @param service The service the credential is used with, such as {@code git} or {@code review}.
 * @param function The function of that service, or {@code null} for the whole service, as git's
 *     credential helper cannot say whether it fetches or pushes.
 * @param holder Whose credential it must be.
 * @param account The login it must be, or {@code null} when any account of the holder will do.
 * @param kind The kind it must be, or {@code null} when the service's kinds decide.
 */
public record CredentialNeed(
        Credential.Instance instance,
        String service,
        @Nullable String function,
        Credential.Holder holder,
        @Nullable String account,
        @Nullable String kind) {

    /** Refuses a blank service, function, account or kind. */
    public CredentialNeed {
        Objects.requireNonNull(instance, "instance");
        Objects.requireNonNull(holder, "holder");
        if (service.isBlank()
                || function != null && function.isBlank()
                || account != null && account.isBlank()
                || kind != null && kind.isBlank()) {
            throw new CredentialException("a need names its service, function, account and kind");
        }
    }

    /**
     * Returns the need in words, for a refusal: what is used where, by whom.
     *
     * @return The words; they hold no secret.
     */
    public String words() {
        return (function == null ? "the service " + service : service + ": " + function)
                + " at "
                + instance.adapter()
                + "@"
                + instance.prefix()
                + " for "
                + holder.kind().toLowerCase(java.util.Locale.ROOT)
                + (holder.identity() == null ? "" : " " + holder.identity())
                + (account == null ? "" : " as " + account)
                + (kind == null ? "" : " with a " + kind);
    }
}
