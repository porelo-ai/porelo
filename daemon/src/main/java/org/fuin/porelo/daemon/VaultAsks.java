package org.fuin.porelo.daemon;

import java.util.Locale;
import java.util.Map;
import org.fuin.porelo.app.vault.CredentialNeeds;
import org.fuin.porelo.contracts.daemon.common.CredentialHolder;
import org.fuin.porelo.contracts.daemon.common.CredentialInstance;
import org.fuin.porelo.contracts.daemon.common.Failed;
import org.fuin.porelo.contracts.daemon.common.Need;
import org.fuin.porelo.contracts.daemon.vault.CredentialDeclareRequest;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialException;
import org.jspecify.annotations.Nullable;

/**
 * What the vault's calls ask, held to what they decide: which text counts as none, and which
 * instance, holder and source a credential can have.
 *
 * <p>A value no credential can have is answered {@code Failed} with the check's own words, never a
 * value; a text of the wrong form is {@code InvalidParameter} and names its member alone.
 */
final class VaultAsks {

    /** Why a source is refused. */
    private static final String SOURCES = "source is VAULT, FILE, ENVIRONMENT or AGENT";

    private VaultAsks() {}

    /** A text as sent, {@code ""} read as none. */
    static @Nullable String given(final @Nullable String text) {
        return text == null || text.isEmpty() ? null : text;
    }

    /** A text as sent, a blank one read as none. */
    static @Nullable String named(final @Nullable String text) {
        return text == null || text.isBlank() ? null : text;
    }

    /**
     * Refuses an address another program would read as an option.
     *
     * @param address The address.
     * @param member The member it was sent in, by its place in the request.
     * @return The address.
     */
    static String address(final String address, final String member) {
        if (address.startsWith("-")) {
            throw new InvalidParameter(member);
        }
        return address;
    }

    /** The minutes a vault stays open, none for the default. */
    static @Nullable Integer minutes(final @Nullable Long minutes) {
        if (minutes == null) {
            return null;
        }
        if (minutes < Integer.MIN_VALUE || minutes > Integer.MAX_VALUE) {
            throw new InvalidParameter("minutes");
        }
        return minutes.intValue();
    }

    /**
     * Refuses a source, an instance or a holder no credential can have, in this order, before
     * anything else of the declaration is judged.
     *
     * @param request The call.
     */
    static void requireDeclarable(final CredentialDeclareRequest request) {
        try {
            source(request);
            instance(request.instance());
            holder(request.holder());
        } catch (CredentialException ex) {
            throw new Failed(String.valueOf(ex.getMessage()));
        }
    }

    /**
     * Returns the credential a declaration proposes.
     *
     * @param request The call.
     * @return It.
     * @throws org.fuin.porelo.core.credential.CredentialRefusal For an id or kind the record cannot
     *     hold, and the record's other refusals.
     * @throws CredentialException For a record that does not hold together.
     */
    static Credential credential(final CredentialDeclareRequest request) {
        final var exception = request.exception();
        final String account = given(request.account());
        final Map<String, String> parameters = request.parameters();
        return new Credential(
                request.id(),
                instance(request.instance()),
                exception == null
                        ? null
                        : new Credential.Scope(exception.service(), exception.functions()),
                holder(request.holder()),
                account == null ? null : new Credential.Account(null, account),
                request.kind(),
                parameters == null ? Map.of() : parameters,
                Map.of(),
                source(request),
                named(request.location()),
                null,
                false);
    }

    /** The source as the call named it, {@code VAULT} when it named none. */
    static String sourceNamed(final CredentialDeclareRequest request) {
        final String source = given(request.source());
        return source == null ? Credential.Source.VAULT.name() : source;
    }

    /** An instance as sent, an empty path left out. */
    static CredentialInstance echoed(final CredentialInstance instance) {
        return CredentialInstance.builder()
                .adapter(instance.adapter())
                .address(instance.address())
                .path(given(instance.path()))
                .build();
    }

    /** A holder as sent, an empty identity left out. */
    static CredentialHolder echoed(final CredentialHolder holder) {
        return CredentialHolder.builder()
                .kind(holder.kind())
                .identity(given(holder.identity()))
                .build();
    }

    private static Credential.Source source(final CredentialDeclareRequest request) {
        try {
            return Credential.Source.valueOf(sourceNamed(request).toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new CredentialException(SOURCES);
        }
    }

    /**
     * Returns the need a check asks about.
     *
     * @param need The need as sent.
     * @return It; a blank function, account or kind is none.
     */
    static CredentialNeeds.Need need(final Need need) {
        final CredentialInstance instance = need.instance();
        final String address = need.address();
        try {
            return new CredentialNeeds.Need(
                    instance == null ? null : instance(instance),
                    address == null ? null : address(address, "need.address"),
                    need.service(),
                    named(need.function()),
                    holder(need.holder()),
                    named(need.account()),
                    named(need.kind()));
        } catch (CredentialException | IllegalArgumentException ex) {
            throw new Failed(String.valueOf(ex.getMessage()));
        }
    }

    private static Credential.Instance instance(final CredentialInstance instance) {
        return new Credential.Instance(
                instance.adapter(), instance.address(), given(instance.path()));
    }

    private static Credential.Holder holder(final CredentialHolder holder) {
        return new Credential.Holder(holder.kind(), given(holder.identity()));
    }
}
