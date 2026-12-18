package org.fuin.porelo.app.project;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import org.fuin.porelo.app.base.ForgeAdapters;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.ForgeServices;
import org.fuin.porelo.app.model.MissingCredential;
import org.fuin.porelo.app.model.NeedCredentials;
import org.fuin.porelo.app.project.ForgeRefusal.Reason;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.core.credential.CredentialNeed;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.credential.CredentialRegistry;
import org.fuin.porelo.core.credential.NoCredential;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.jspecify.annotations.Nullable;

/**
 * The one place that says which forge instances the person has an identity at, and lends a token
 * for each: the instances the person's declared credentials name, never an address a client sent.
 */
public final class ForgeInstances {

    private static final String SERVICE = "directory";

    private static final String FUNCTION = "reachable";

    private final Parts parts;

    /**
     * What this needs of the machine.
     *
     * @param registry The declared credentials.
     * @param forges The installed forge adapters.
     * @param needs Finds and reads a credential.
     * @param vaultShut Whether the vault cannot be read now.
     * @param provider Whether an adapter's name is a model provider's, whose key is no forge's.
     */
    record Parts(
            CredentialRegistry registry,
            ForgeServices.Installed forges,
            NeedCredentials needs,
            BooleanSupplier vaultShut,
            Predicate<String> provider) {

        static Parts of(final PoreloContext context, final ForgeServices.Installed forges) {
            final CredentialRegistry registry = context.credentialRegistry();
            return new Parts(
                    registry,
                    forges,
                    forges.needs(registry),
                    () -> context.readableCredentials().isEmpty(),
                    name -> context.providers().containsKey(name));
        }
    }

    /**
     * An instance, with the token to ask it with or why there is none.
     *
     * @param adapter The adapter the credential names.
     * @param address The instance's address.
     * @param credential The record that answers, or {@code null} with a refusal.
     * @param token The token, or {@code null} with a refusal.
     * @param refusal Why it is not asked, or {@code null} with a token.
     */
    record Instance(
            String adapter,
            String address,
            @Nullable String credential,
            @Nullable String token,
            @Nullable ForgeRefusal refusal) {

        /** Names no token. */
        @Override
        public String toString() {
            return "Instance[" + adapter + "@" + address + "]";
        }
    }

    ForgeInstances(final Parts parts) {
        this.parts = parts;
    }

    private record Named(String adapter, String address) {}

    /**
     * Returns the instances the person's credentials name, each once, in the order they are
     * declared.
     *
     * @param chosen The one to return, as its address is spelled, or {@code null} for all.
     * @return Them; empty when the person has an identity at none, or not at the one chosen.
     */
    List<Instance> all(final @Nullable String chosen) {
        final Set<Named> named = new LinkedHashSet<>();
        for (final Credential each : parts.registry().all()) {
            if ("PERSON".equals(each.holder().kind())
                    && (installed(each.instance().adapter()) != null || left(each))
                    && (chosen == null || chosen.equals(each.instance().address()))) {
                named.add(new Named(each.instance().adapter(), each.instance().address()));
            }
        }
        final List<Instance> instances = new ArrayList<>();
        for (final Named each : named) {
            instances.add(instance(each.adapter(), each.address()));
        }
        return instances;
    }

    /**
     * Whether a credential is for an instance whose adapter is gone from this machine. One limited
     * to another service would list nothing with the adapter either, so it is not named.
     */
    private boolean left(final Credential each) {
        final String adapter = each.instance().adapter();
        return !parts.forges().present(adapter)
                && (each.exception() == null || SERVICE.equals(each.exception().service()))
                && !parts.provider().test(adapter);
    }

    /** The forge adapter of a name; a credential for a model's provider names none. */
    private ForgeAdapters.@Nullable Described installed(final String adapter) {
        return parts.forges().adapters().stream()
                .filter(each -> each.name().equals(adapter))
                .findFirst()
                .orElse(null);
    }

    private Instance instance(final String adapter, final String address) {
        final ForgeRefusal unasked = unasked(adapter, address);
        if (unasked != null) {
            return new Instance(adapter, address, null, null, unasked);
        }
        final CredentialNeed need =
                new CredentialNeed(
                        new Credential.Instance(adapter, address, null),
                        SERVICE,
                        FUNCTION,
                        NeedCredentials.PERSON,
                        null,
                        null);
        final Credential answering;
        try {
            answering = parts.needs().answer(need);
        } catch (final NoCredential ex) {
            return refused(need, Reason.NO_CREDENTIAL, "", missing(need, null));
        } catch (final CredentialException ex) {
            return refused(
                    need,
                    Reason.NO_CREDENTIAL,
                    "more than one credential answers for it equally; narrow one of them",
                    null);
        }
        final String token;
        try {
            token = parts.needs().value(answering, null);
        } catch (final CredentialRefusal ex) {
            return "CREDENTIAL_ENDED".equals(ex.outcome())
                    ? refused(
                            need,
                            Reason.CREDENTIAL_REFUSED,
                            "the sign-in there has ended; sign in again",
                            null)
                    : refused(
                            need,
                            Reason.UNREACHABLE,
                            "the sign-in there is due and could not be renewed now",
                            null);
        } catch (final RuntimeException ex) {
            return refused(
                    need,
                    Reason.NO_CREDENTIAL,
                    "the credential's value could not be read",
                    missing(need, answering));
        }
        if (token != null) {
            return new Instance(adapter, address, answering.id(), token, null);
        }
        return answering.source() == Credential.Source.VAULT && parts.vaultShut().getAsBoolean()
                ? refused(
                        need,
                        Reason.VAULT_LOCKED,
                        "its credential lies in the vault, which is locked",
                        null)
                : refused(need, Reason.NO_CREDENTIAL, "", missing(need, answering));
    }

    /** Why an instance is asked nothing, judged before any token is read for it. */
    private @Nullable ForgeRefusal unasked(final String adapter, final String address) {
        if (!address.startsWith("https://")) {
            return new ForgeRefusal(
                    address,
                    Reason.UNREACHABLE,
                    "it is not reached over https, so no token is sent there",
                    null);
        }
        final ForgeAdapters.Described found = installed(adapter);
        if (found == null) {
            return new ForgeRefusal(
                    address,
                    Reason.NOT_SUPPORTED,
                    "the adapter " + adapter + " is not installed",
                    null);
        }
        final AdapterDescription description = found.description();
        if (description == null) {
            return new ForgeRefusal(
                    address,
                    Reason.UNREACHABLE,
                    "the adapter " + adapter + " cannot be used; 'porelo forge list' says why",
                    null);
        }
        if (!description.serves(SERVICE, FUNCTION)) {
            return notSupported(adapter, address);
        }
        if (!parts.forges().covers(adapter, address)) {
            return new ForgeRefusal(
                    address,
                    Reason.NOT_SUPPORTED,
                    "the adapter "
                            + adapter
                            + " is not the one for this instance, so no token is lent to it",
                    null);
        }
        return null;
    }

    /**
     * Returns the refusal of an instance whose adapter lists no repositories.
     *
     * @param adapter The adapter.
     * @param address The instance.
     * @return The refusal.
     */
    static ForgeRefusal notSupported(final String adapter, final String address) {
        return new ForgeRefusal(
                address,
                Reason.NOT_SUPPORTED,
                "the adapter " + adapter + " lists no repositories",
                null);
    }

    private static Instance refused(
            final CredentialNeed need,
            final Reason reason,
            final String detail,
            final @Nullable MissingCredential missing) {
        return new Instance(
                need.instance().adapter(),
                need.instance().address(),
                null,
                null,
                new ForgeRefusal(
                        need.instance().address(),
                        reason,
                        missing != null && detail.isEmpty() ? missing.words() : detail,
                        missing));
    }

    private static MissingCredential missing(
            final CredentialNeed need, final @Nullable Credential found) {
        return new MissingCredential(
                SERVICE,
                found == null ? null : found.id(),
                need,
                need.instance().adapter(),
                MissingCredential.declaration(need, found, null),
                "ask-again");
    }
}
