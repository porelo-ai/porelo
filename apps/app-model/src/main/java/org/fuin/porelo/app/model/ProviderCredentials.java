package org.fuin.porelo.app.model;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.fuin.porelo.agent.api.ProviderDefinition;
import org.fuin.porelo.app.account.CredentialRecords;
import org.fuin.porelo.app.account.CredentialSecrets;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.account.VaultReading;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.ProviderViews;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialKindUnsaid;
import org.fuin.porelo.core.credential.CredentialNeed;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.credential.CredentialRegistry;
import org.fuin.porelo.core.credential.NoCredential;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultFile;
import org.jspecify.annotations.Nullable;

/**
 * A model provider's credential as a record found by what a call needs: the provider at its
 * upstream, the {@code model} service and its {@code call} function, the person, and the kind.
 *
 * <p>The provider's file plays the adapter for the {@code model} service, so a record's instance
 * names the provider and its upstream. A key and a subscription of one provider are two records of
 * two kinds; which one a call uses is the kind its start settled, else the agent's preference, and
 * two kinds without a preference are refused naming both. Nothing here reads a secret except {@link
 * #lend}, which reads one only as bound to the record's present fields.
 */
public final class ProviderCredentials {

    /** The service a provider's file describes. */
    public static final String SERVICE = "model";

    /** The one function of that service: a request to the provider's API. */
    public static final String FUNCTION = "call";

    /** The kind of a key a person created. */
    public static final String API_KEY = "api-key";

    /** The kind of a subscription's sign-in that is renewed. */
    public static final String OAUTH = "oauth";

    /** The kind of a subscription's token that is not renewed. */
    public static final String ACCESS_TOKEN = "access-token";

    /** The kinds a provider takes, a subscription's before a key's. */
    public static final List<String> KINDS = ProviderViews.KINDS;

    /** The secret part holding the token sent to the provider. */
    public static final String TOKEN = ProviderViews.TOKEN;

    /** The secret part holding the refresh token a sign-in is renewed with. */
    public static final String REFRESH = ProviderViews.REFRESH;

    /** The secret part holding the client secret a sign-in is renewed with. */
    public static final String CLIENT_SECRET = ProviderViews.CLIENT_SECRET;

    /** The parameter naming where a sign-in is renewed. */
    public static final String TOKEN_URL = ProviderViews.TOKEN_URL;

    /** The parameter naming the client a sign-in is renewed as. */
    public static final String CLIENT_ID = ProviderViews.CLIENT_ID;

    private final PoreloContext context;

    private final NeedCredentials needs;

    /**
     * Constructor.
     *
     * @param context The machine.
     */
    public ProviderCredentials(final PoreloContext context) {
        this(context, new NeedCredentials(context));
    }

    /**
     * Constructor with the lookup to use.
     *
     * @param context The machine.
     * @param needs Answers a need from the records.
     */
    public ProviderCredentials(final PoreloContext context, final NeedCredentials needs) {
        this.context = context;
        this.needs = needs;
    }

    /**
     * Says whether a record is a model credential: its instance is a provider this machine knows,
     * also one whose file is refused.
     *
     * @param context The machine.
     * @param record The record.
     * @return Whether it is.
     */
    public static boolean isModel(final PoreloContext context, final Credential record) {
        return context.declaredProviders().isProvider(record.instance().adapter());
    }

    /**
     * Refuses a kind a provider does not take.
     *
     * @param record A model credential.
     * @throws CredentialRefusal Naming the kind.
     */
    public static void requireKind(final Credential record) {
        if (!KINDS.contains(record.kind())) {
            throw new CredentialRefusal(
                    "KIND_REFUSED",
                    "service "
                            + SERVICE
                            + " takes "
                            + String.join(", ", KINDS)
                            + ", not "
                            + record.kind());
        }
    }

    /**
     * Returns the instance a provider is: the provider at its upstream.
     *
     * @param provider The provider.
     * @return Its name as the adapter, and its upstream's origin as the address.
     */
    public static Credential.Instance instance(final ProviderDefinition provider) {
        return ProviderViews.instance(provider);
    }

    /**
     * States what a call to a provider needs.
     *
     * @param provider The provider.
     * @param kind The kind the start settled, or {@code null} when it named none.
     * @return The need, of the person.
     */
    public static CredentialNeed need(
            final ProviderDefinition provider, final @Nullable String kind) {
        return new CredentialNeed(
                instance(provider), SERVICE, FUNCTION, NeedCredentials.PERSON, null, kind);
    }

    /**
     * Finds the record a call to a provider uses.
     *
     * <p>A start that names a kind gets a record of it. One that names none takes the agent's
     * preference, the first of its kinds a record answers, when two kinds answer; without one it is
     * refused naming both kinds. The agent's own name answers nothing.
     *
     * @param provider The provider.
     * @param kind The kind the start named, or {@code null}.
     * @param preference The kinds the agent prefers, first first; empty when it says none.
     * @return The record.
     * @throws NoCredential When no record answers.
     * @throws CredentialKindUnsaid When two kinds answer and nothing settles between them.
     */
    public Credential answer(
            final ProviderDefinition provider,
            final @Nullable String kind,
            final List<String> preference) {
        final Set<String> kinds = Set.copyOf(KINDS);
        try {
            return needs.answerKinds(need(provider, kind), kinds);
        } catch (CredentialKindUnsaid unsaid) {
            for (final String preferred : preference) {
                try {
                    return needs.answerKinds(need(provider, preferred), kinds);
                } catch (NoCredential none) {
                    // The agent's next kind is tried.
                }
            }
            throw unsaid;
        }
    }

    /**
     * Returns the id a provider's record of a kind has.
     *
     * @param provider The provider.
     * @param kind The kind.
     * @return {@code <provider>-<kind>}, so a sign-in replaces the record of its own kind.
     */
    public static String idOf(final ProviderDefinition provider, final String kind) {
        return provider.name() + "-" + kind;
    }

    /**
     * What a sign-in or a key hands over to be kept.
     *
     * @param kind {@code oauth}, {@code access-token} or {@code api-key}.
     * @param token The token or key sent to the provider.
     * @param refreshToken What renews it, or {@code null} when nothing does.
     * @param clientSecret The client secret it is renewed with, or {@code null}.
     * @param renewal The renewal client's parameters, such as {@link #TOKEN_URL} and {@link
     *     #CLIENT_ID}; empty when nothing renews it.
     * @param carried A call's fields sent beside the token, such as an account id sent as a header,
     *     by name.
     * @param account The account the sign-in names, or {@code null}, which leaves the record
     *     unconfirmed.
     * @param expires When the token ends, or {@code null} for a key.
     */
    public record Signed(
            String kind,
            String token,
            @Nullable String refreshToken,
            @Nullable String clientSecret,
            Map<String, String> renewal,
            Map<String, String> carried,
            Credential.@Nullable Account account,
            @Nullable Instant expires) {

        /**
         * A sign-in or key that names no account and carries nothing beside the token.
         *
         * @param kind The kind.
         * @param token The token or key.
         * @param refreshToken What renews it, or {@code null}.
         * @param clientSecret The client secret, or {@code null}.
         * @param renewal The renewal client's parameters.
         * @param expires When it ends, or {@code null}.
         * @return The sign-in.
         */
        public static Signed of(
                final String kind,
                final String token,
                final @Nullable String refreshToken,
                final @Nullable String clientSecret,
                final Map<String, String> renewal,
                final @Nullable Instant expires) {
            return new Signed(
                    kind, token, refreshToken, clientSecret, renewal, Map.of(), null, expires);
        }

        /** Checks the kind and that nothing renewable lacks its client. */
        public Signed {
            if (!KINDS.contains(kind)) {
                throw new CredentialRefusal(
                        "KIND_REFUSED", "a credential is " + String.join(", ", KINDS));
            }
            renewal = Map.copyOf(renewal);
            carried = Map.copyOf(carried);
            if (carried.containsKey(TOKEN)
                    || carried.containsKey(REFRESH)
                    || carried.containsKey(CLIENT_SECRET)) {
                throw new CredentialRefusal(
                        "KIND_REFUSED", "a carried value takes no name a secret part has");
            }
            if (refreshToken != null && !renewal.containsKey(TOKEN_URL)) {
                throw new CredentialRefusal(
                        "KIND_REFUSED", "a token renewed names where: its " + TOKEN_URL);
            }
        }

        /** Tells whether the broker renews this sign-in. */
        public boolean renewed() {
            return refreshToken != null;
        }

        @Override
        public String toString() {
            // A secret is never in a line.
            return "Signed[" + kind + "]";
        }
    }

    /**
     * Builds the record a sign-in or key is kept as: the holder is the person, the renewal client
     * and the names of the carried values are the record's, and the account is the one the sign-in
     * named, if any. The record is not confirmed: the instance says whose it is at its first use,
     * as for every record.
     *
     * @param provider The provider.
     * @param signed What was handed over.
     * @return The record, bound to nothing yet.
     */
    public static Credential record(final ProviderDefinition provider, final Signed signed) {
        final Map<String, String> names = new LinkedHashMap<>();
        signed.carried().keySet().stream().sorted().forEach(name -> names.put(name, ""));
        return new Credential(
                idOf(provider, signed.kind()),
                instance(provider),
                null,
                NeedCredentials.PERSON,
                signed.account(),
                signed.kind(),
                signed.renewal(),
                names,
                Credential.Source.VAULT,
                null,
                signed.expires() == null ? null : signed.expires().toString(),
                false);
    }

    /**
     * Builds the secret a record binds: the token alone, or named parts when something is kept
     * beside it.
     *
     * @param signed What was handed over.
     * @return A string, or a map of parts.
     */
    static Object secretOf(final Signed signed) {
        if (signed.refreshToken() == null
                && signed.clientSecret() == null
                && signed.carried().isEmpty()) {
            return signed.token();
        }
        final Map<String, String> parts = new LinkedHashMap<>();
        parts.put(TOKEN, signed.token());
        if (signed.refreshToken() != null) {
            parts.put(REFRESH, signed.refreshToken());
        }
        if (signed.clientSecret() != null) {
            parts.put(CLIENT_SECRET, signed.clientSecret());
        }
        parts.putAll(signed.carried());
        return parts;
    }

    /**
     * Keeps a sign-in or a key as a record and its secret under the records' lock, the vault
     * written first and the record after it, replacing the record of its kind.
     *
     * @param provider The provider.
     * @param signed What was handed over.
     * @return What was stored; it holds no secret.
     * @throws IOException When the records cannot be written.
     * @throws CredentialRefusal When the vault is shut or missing, so nothing was kept.
     */
    public CredentialDeclarations.Stored store(
            final ProviderDefinition provider, final Signed signed) throws IOException {
        return store(provider, signed, null);
    }

    /**
     * Keeps a sign-in or a key as {@link #store(ProviderDefinition, Signed)} does, with a vault
     * opener already at hand.
     *
     * @param provider The provider.
     * @param signed What was handed over.
     * @param way What opens the vault, or {@code null} for what this machine opens it with.
     * @return What was stored; it holds no secret.
     * @throws IOException When the records cannot be written.
     */
    public CredentialDeclarations.Stored store(
            final ProviderDefinition provider,
            final Signed signed,
            final VaultFile.@Nullable Opener way)
            throws IOException {
        final CredentialDeclarations.Stored stored =
                new CredentialDeclarations(context)
                        .store(record(provider, signed), secretOf(signed), false, way);
        if (!stored.recorded()) {
            throw new CredentialRefusal(stored.outcome(), stored.detail());
        }
        return stored;
    }

    /**
     * Reads a record's secret only as bound to the record's present fields: one stored for other
     * renewal parameters or carried names is withheld.
     *
     * @param record The record.
     * @return The parts, or empty when the vault is shut, holds none, or holds one stored for other
     *     fields.
     */
    public Optional<ProviderViews.Lent> lend(final Credential record) {
        // The secret's parts as bound, not the token alone a forge sign-in's read leaves: the
        // refresh token and client secret are this provider's own and its renewal needs them.
        return context.opener()
                .flatMap(
                        way ->
                                ProviderViews.lend(
                                        record, VaultReading.entries(context.vault(), way)));
    }

    /**
     * What a renewal brought.
     *
     * @param token The new token.
     * @param refreshToken The refresh token now valid, or {@code null} to keep the held one.
     * @param ends When the new token ends.
     */
    public record Renewal(String token, @Nullable String refreshToken, Instant ends) {

        @Override
        public String toString() {
            // A secret is never in a line.
            return "Renewal[ends=" + ends + "]";
        }
    }

    /** Buys a new token with what the record's secret holds. */
    @FunctionalInterface
    public interface Renewer {

        /**
         * Renews.
         *
         * @param held The record's secret now.
         * @return What the service gave.
         * @throws Exception When the service refuses.
         */
        Renewal renew(ProviderViews.Lent held) throws Exception;
    }

    /** A renewal the service refused; the cause is what it said, and nothing was written. */
    public static final class RenewalFailed extends Exception {

        private static final long serialVersionUID = 1L;

        RenewalFailed(final Exception cause) {
            super(cause.getMessage(), cause);
        }
    }

    /**
     * What a renew left: the record's secret and end as they stand.
     *
     * @param lent The secret's parts.
     * @param expires When the token ends, or {@code null}.
     * @param renewedNow Whether this call renewed it, not another process before it.
     */
    public record Renewed(ProviderViews.Lent lent, @Nullable Instant expires, boolean renewedNow) {}

    /**
     * Renews a record's token under the records' lock, so that of several brokers the first renews
     * and the others take what it wrote: the service rotates the refresh token, and two renewals
     * with the same one would spend it for each other. The token and the rotated refresh token are
     * rewritten in one vault update; the renewal client and the carried names stay as they are, so
     * the secret's binding holds and the record is the one given out.
     *
     * <p>The vault is written first and the record's end after it, still under the lock. A vault
     * that cannot be written leaves the record's end as it was, so nothing claims a token the vault
     * does not hold. A record that cannot be written after the vault leaves the old end beside the
     * new secret: the binding leaves the end out, so the next call renews again with the rotated
     * refresh token the vault holds, and nothing the service gave is lost.
     *
     * @param record The record that is renewed.
     * @param usableAt The instant until which a token that ends later is used as it is.
     * @param way What opens the vault.
     * @param renewer Buys the new token.
     * @return The secret and end as they stand, renewed by this call or by another before it.
     * @throws IOException When the records cannot be written; after a renewal, the message names
     *     the registry and says that the vault holds the renewal.
     * @throws CredentialRefusal When the vault is shut, or holds no secret for the record as it
     *     stands.
     * @throws RenewalFailed When the service refuses; nothing is written.
     */
    public Renewed renew(
            final Credential record,
            final Instant usableAt,
            final VaultFile.Opener way,
            final Renewer renewer)
            throws IOException, RenewalFailed {
        final CredentialDeclarations declarations = new CredentialDeclarations(context);
        final java.util.concurrent.atomic.AtomicReference<Renewed> result =
                new java.util.concurrent.atomic.AtomicReference<>();
        final java.util.concurrent.atomic.AtomicReference<Exception> failed =
                new java.util.concurrent.atomic.AtomicReference<>();
        final java.util.concurrent.atomic.AtomicReference<List<Credential>> records =
                new java.util.concurrent.atomic.AtomicReference<>();
        declarations
                .records()
                .underRegistryLockDoing(
                        () -> {
                            final List<Credential> now =
                                    CredentialRegistry.read(
                                                    context.paths().vault().credentialRegistry())
                                            .all();
                            final Credential held =
                                    now.stream()
                                            .filter(each -> each.id().equals(record.id()))
                                            .findFirst()
                                            .orElse(null);
                            if (held == null || !held.checksum().equals(record.checksum())) {
                                failed.set(
                                        new CredentialRefusal(
                                                "FIELDS_CHANGED",
                                                "the record "
                                                        + record.id()
                                                        + " is no longer the one renewed"));
                                return;
                            }
                            context.vault()
                                    .update(
                                            way,
                                            entries -> {
                                                final VaultEntry stored =
                                                        entries.get(held.vaultName());
                                                if (stored == null) {
                                                    failed.set(
                                                            new CredentialRefusal(
                                                                    "MISSING_VALUE",
                                                                    "the vault holds no secret for "
                                                                            + held.id()));
                                                    return entries;
                                                }
                                                final ProviderViews.Lent before;
                                                try {
                                                    before =
                                                            ProviderViews.parts(
                                                                    CredentialSecrets.release(
                                                                            held, stored));
                                                } catch (CredentialRefusal ex) {
                                                    failed.set(ex);
                                                    return entries;
                                                }
                                                final Instant ends =
                                                        held.expires() == null
                                                                ? null
                                                                : Instant.parse(held.expires());
                                                if (ends != null && ends.isAfter(usableAt)) {
                                                    result.set(new Renewed(before, ends, false));
                                                    return entries;
                                                }
                                                final Renewal renewal;
                                                try {
                                                    renewal = renewer.renew(before);
                                                } catch (Exception ex) {
                                                    failed.set(ex);
                                                    return entries;
                                                }
                                                if (renewal.token().isBlank()) {
                                                    failed.set(
                                                            new CredentialRefusal(
                                                                    "MISSING_VALUE",
                                                                    "a renewal brings a token"));
                                                    return entries;
                                                }
                                                final Credential next =
                                                        new Credential(
                                                                held.id(),
                                                                held.instance(),
                                                                held.exception(),
                                                                held.holder(),
                                                                held.account(),
                                                                held.kind(),
                                                                held.parameters(),
                                                                held.carried(),
                                                                held.source(),
                                                                held.location(),
                                                                renewal.ends().toString(),
                                                                held.confirmed());
                                                final String refresh =
                                                        renewal.refreshToken() != null
                                                                ? renewal.refreshToken()
                                                                : before.refreshToken();
                                                final Map<String, String> secret =
                                                        new LinkedHashMap<>();
                                                secret.put(TOKEN, renewal.token());
                                                if (refresh != null) {
                                                    secret.put(REFRESH, refresh);
                                                }
                                                if (before.clientSecret() != null) {
                                                    secret.put(
                                                            CLIENT_SECRET, before.clientSecret());
                                                }
                                                secret.putAll(before.carried());
                                                final List<Credential> all = new ArrayList<>();
                                                for (final Credential each : now) {
                                                    all.add(
                                                            each.id().equals(held.id())
                                                                    ? next
                                                                    : each);
                                                }
                                                records.set(all);
                                                entries.put(
                                                        held.vaultName(),
                                                        CredentialSecrets.bind(next, secret));
                                                result.set(
                                                        new Renewed(
                                                                new ProviderViews.Lent(
                                                                        renewal.token(),
                                                                        refresh,
                                                                        before.clientSecret(),
                                                                        before.carried()),
                                                                renewal.ends(),
                                                                true));
                                                return entries;
                                            });
                            // Only once the vault holds the renewal does the record say its new
                            // end.
                            final List<Credential> renewed = records.get();
                            if (renewed != null) {
                                try {
                                    declarations.records().write(renewed);
                                } catch (IOException ex) {
                                    throw new IOException(
                                            "the vault holds the renewal of "
                                                    + held.id()
                                                    + ", but the registry "
                                                    + context.paths().vault().credentialRegistry()
                                                    + " could not be written; the next call renews again"
                                                    + " with the refresh token the vault holds",
                                            ex);
                                }
                            }
                        });
        final Exception refused = failed.get();
        if (refused != null) {
            if (refused instanceof RuntimeException unchecked) {
                throw unchecked;
            }
            throw new RenewalFailed(refused);
        }
        return Objects.requireNonNull(result.get(), "a renew ends with a result or a refusal");
    }

    /**
     * A record and its secret as an entry reads: the token as the value, the kind as the type, and
     * the end, the renewal client and the carried values as settings.
     *
     * @param record The record that answered.
     * @param view The entry; it holds the token, so it is never described in a line.
     */
    public record Held(Credential record, VaultEntry view) {

        @Override
        public String toString() {
            return "Held[" + record.id() + "]";
        }
    }

    /**
     * Reads a record and its secret anew for a holder of an earlier reading, both from one moment
     * under the records' lock. Nothing is renewed or written.
     *
     * @param record The record as the holder was given it.
     * @param way What opens the vault.
     * @return The record as it stands and its secret.
     * @throws IOException When the records' lock cannot be taken.
     * @throws CredentialRefusal When the record is gone or binds other fields, or the vault holds
     *     no secret for it.
     */
    public Held standing(final Credential record, final VaultFile.Opener way) throws IOException {
        return new CredentialDeclarations(context)
                .records()
                .underRegistryLock(
                        () -> {
                            final Credential now =
                                    CredentialRegistry.read(
                                                    context.paths().vault().credentialRegistry())
                                            .all()
                                            .stream()
                                            .filter(each -> each.id().equals(record.id()))
                                            .findFirst()
                                            .orElseThrow(
                                                    () ->
                                                            new CredentialRefusal(
                                                                    "MISSING_VALUE",
                                                                    "there is no record "
                                                                            + record.id()));
                            if (!now.checksum().equals(record.checksum())) {
                                throw new CredentialRefusal(
                                        "FIELDS_CHANGED",
                                        "the record "
                                                + record.id()
                                                + " is no longer the one given out");
                            }
                            final VaultEntry stored =
                                    context.vault().read(way).get(now.vaultName());
                            if (stored == null) {
                                throw new CredentialRefusal(
                                        "MISSING_VALUE",
                                        "the vault holds no secret for " + now.id());
                            }
                            return new Held(
                                    now,
                                    ProviderViews.view(
                                            now,
                                            ProviderViews.parts(
                                                    CredentialSecrets.release(now, stored))));
                        });
    }

    /**
     * Finds the record a call uses and reads its secret.
     *
     * @param provider The provider.
     * @param kind The kind the start named, or {@code null}.
     * @param preference The kinds the agent prefers; empty when it says none.
     * @return The record and its secret, or empty when no record answers or its secret is not there
     *     as bound to its present fields (the vault is shut, holds none, or holds one stored for
     *     other fields).
     * @throws CredentialKindUnsaid When two kinds answer and nothing settles between them.
     */
    public Optional<Held> held(
            final ProviderDefinition provider,
            final @Nullable String kind,
            final List<String> preference) {
        final Credential record;
        try {
            record = answer(provider, kind, preference);
        } catch (NoCredential none) {
            return Optional.empty();
        }
        return lend(record).map(lent -> new Held(record, ProviderViews.view(record, lent)));
    }

    /**
     * Reads what {@link LoginCredentials#put} left in a scratch map, or what a put gives, as what
     * is kept: the entry as the token, its refresh token and client secret beside it, its end and
     * renewal client as the record's, and every other setting as a carried value.
     *
     * @param entries The entries; not changed.
     * @param name The name the entry is under.
     * @return What to keep.
     * @throws CredentialRefusal When the entry's kind is none a provider takes.
     */
    public static Signed signedFrom(final Map<String, VaultEntry> entries, final String name) {
        final VaultEntry entry = Objects.requireNonNull(entries.get(name), "the entry is there");
        final VaultEntry refresh = entries.get(TaskSecrets.GRANT_PREFIX + name);
        final VaultEntry clientSecret = entries.get(TaskSecrets.CLIENT_SECRET_PREFIX + name);
        final Map<String, String> renewal = new LinkedHashMap<>();
        final Map<String, String> carried = new LinkedHashMap<>();
        Instant expires = null;
        for (final Map.Entry<String, String> setting : entry.settings().entrySet()) {
            switch (setting.getKey()) {
                case ProviderViews.EXPIRES_AT -> expires = Instant.parse(setting.getValue());
                case ProviderViews.SETTING_TOKEN_URL -> renewal.put(TOKEN_URL, setting.getValue());
                case ProviderViews.SETTING_CLIENT_ID -> renewal.put(CLIENT_ID, setting.getValue());
                default -> carried.put(setting.getKey(), setting.getValue());
            }
        }
        return new Signed(
                entry.type() == null ? API_KEY : entry.type(),
                entry.value(),
                refresh == null ? null : refresh.value(),
                clientSecret == null ? null : clientSecret.value(),
                renewal,
                carried,
                null,
                expires);
    }

    /**
     * Keeps what a put, a sign-in or an import left in a scratch map as the provider's record.
     *
     * @param provider The provider.
     * @param entries What {@link LoginCredentials#put} or a put made.
     * @param name The name it was made under.
     * @param way What opens the vault, or {@code null} for what this machine opens it with.
     * @return What was stored.
     * @throws IOException When the records cannot be written.
     */
    public CredentialDeclarations.Stored keep(
            final ProviderDefinition provider,
            final Map<String, VaultEntry> entries,
            final String name,
            final VaultFile.@Nullable Opener way)
            throws IOException {
        return store(provider, signedFrom(entries, name), way);
    }

    /**
     * Forgets every record of a provider and the secrets they bind, under the records' lock: the
     * vault update first, then the registry write. A vault update that fails leaves the records as
     * they were; a registry write that fails leaves the records without their secrets, which reads
     * as a missing secret, and forgetting again removes them.
     *
     * @param provider The provider.
     * @param way What opens the vault.
     * @return How many records were forgotten.
     * @throws IOException When the records cannot be written.
     */
    public int forget(final ProviderDefinition provider, final VaultFile.Opener way)
            throws IOException {
        return forget(provider, way, new CredentialDeclarations(context));
    }

    /** Forgets as {@link #forget(ProviderDefinition, VaultFile.Opener)} does, through these. */
    int forget(
            final ProviderDefinition provider,
            final VaultFile.Opener way,
            final CredentialDeclarations declarations)
            throws IOException {
        final int[] forgotten = {0};
        declarations
                .records()
                .underRegistryLockDoing(
                        () -> {
                            final List<Credential> now =
                                    CredentialRegistry.read(
                                                    context.paths().vault().credentialRegistry())
                                            .all();
                            final List<Credential> gone =
                                    now.stream()
                                            .filter(each -> ProviderViews.of(provider, each))
                                            .toList();
                            if (gone.isEmpty()) {
                                return;
                            }
                            // The secrets first and the records second: a record left without its
                            // secret
                            // is forgotten again, where a secret no record names would be found by
                            // nothing.
                            context.vault()
                                    .update(
                                            way,
                                            entries -> {
                                                declarations
                                                        .records()
                                                        .step(CredentialRecords.Step.VAULT_HELD);
                                                gone.forEach(
                                                        each -> entries.remove(each.vaultName()));
                                                return entries;
                                            });
                            declarations.records().step(CredentialRecords.Step.VAULT_WRITTEN);
                            declarations
                                    .records()
                                    .write(
                                            now.stream()
                                                    .filter(each -> !gone.contains(each))
                                                    .toList());
                            forgotten[0] = gone.size();
                        });
        return forgotten[0];
    }

    /**
     * Tells whether the provider's record of a kind is kept already.
     *
     * @param provider The provider.
     * @param kind The kind.
     * @return Whether a record of that id is in the registry.
     */
    public boolean kept(final ProviderDefinition provider, final String kind) {
        return needs.holds(idOf(provider, kind));
    }

    /**
     * Tells whether a value stored for a provider's name is one of its credentials: a key or a
     * subscription's token, not a grant's client or an ssh key.
     *
     * @param type The kind given, or {@code null} for an API key.
     * @param value The value.
     * @return Whether it is kept as the provider's record.
     */
    public static boolean takes(final @Nullable String type, final String value) {
        return (type == null || KINDS.contains(type))
                && !org.fuin.porelo.vault.OpenSshPrivateKey.looksLikeAnyPrivateKey(value);
    }
}
