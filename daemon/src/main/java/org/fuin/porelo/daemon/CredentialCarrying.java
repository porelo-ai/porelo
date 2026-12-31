package org.fuin.porelo.daemon;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.fuin.porelo.app.account.VaultNames;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.vault.CredentialImport;
import org.fuin.porelo.contracts.daemon.vault.CredentialReceiverAnswer;
import org.fuin.porelo.contracts.daemon.vault.ReceiveCredentialAnswer;
import org.fuin.porelo.contracts.daemon.vault.ReceiveCredentialRequest;
import org.fuin.porelo.contracts.daemon.vault.SealCredentialAnswer;
import org.fuin.porelo.contracts.daemon.vault.SealCredentialRequest;
import org.fuin.porelo.vault.CredentialSeal;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultException;
import org.fuin.porelo.vault.VaultFile;
import org.jspecify.annotations.Nullable;

/**
 * A vault entry carried from this machine's daemon to a host's: the host makes a key for one copy,
 * this machine seals the entry to it, the host opens and stores it. What carries the blob between
 * the two daemons - the window - holds ciphertext only. The entry is one of this machine's vault,
 * or an agent's API key here, read as an import reads it. A sign-in that ends is never carried.
 */
final class CredentialCarrying {

    /** How long a receiving key lives unused. */
    static final Duration LIFE = Duration.ofMinutes(5);

    /** How many receiving keys live at once; a newer one ends the oldest. */
    static final int MOST = 4;

    /** What a sign-in that could not be read answers, never the words it failed with. */
    private static final String FAILED_READING =
            "the agent's sign-in could not be read; 'porelo vault import' at this machine says why";

    /** Why a name Porelo keeps for itself is neither sealed nor stored. */
    private static final String RESERVED =
            "the name is one Porelo keeps for itself - a task's, a grant's, a transport's, a"
                    + " credential record's secret or a host's identity - which no credential is"
                    + " carried under";

    private CredentialCarrying() {}

    /**
     * Seals one vault entry, or an agent's API key on this machine, to a receiving key.
     *
     * <p>By {@code name} the entry is read from this machine's vault. By {@code agent} or {@code
     * provider} the key is read from the agent's own file as {@code ImportCredential} reads it, and
     * sealed under the name and kind that import would store it under: this machine's vault is
     * neither opened nor written, so a shut one does not matter.
     *
     * @param context This machine.
     * @param request {@code key}, and {@code name} or {@code agent}, {@code provider} and {@code
     *     configDirectory}.
     * @return {@code outcome}, {@code sealed}, {@code name}, {@code kind}, {@code detail}; never
     *     the value.
     */
    static SealCredentialAnswer seal(
            final PoreloContext context, final SealCredentialRequest request) {
        final String key = request.key();
        final String name = request.name() == null ? "" : request.name();
        // Present, blank included, as ImportCredential takes it: a blank provider is a sign-in
        // asked for, and refused there, never a vault entry's seal.
        if (request.agent() != null || request.provider() != null) {
            if (!name.isEmpty()) {
                return sealed(
                        "FAILED",
                        "",
                        name,
                        "",
                        "give either the name of a vault entry or an agent's sign-in, not both");
            }
            // The provider as given, blank included, as ImportCredential takes it: a blank one is
            // refused there, where read as none it would seal whatever the agent answers.
            return signIn(
                    key,
                    context,
                    VaultAsks.named(request.agent()),
                    request.provider(),
                    VaultAsks.named(request.configDirectory()));
        }
        if (VaultNames.reserved(name)) {
            return sealed("RESERVED", "", name, "", RESERVED);
        }
        final Optional<VaultFile.Opener> opener = context.opener();
        if (opener.isEmpty() || !context.vault().exists()) {
            return sealed("VAULT_LOCKED", "", name, "", "the vault is not unlocked here");
        }
        final VaultEntry entry;
        try {
            final org.fuin.porelo.agent.api.ProviderDirectory.Found declared =
                    context.declaredProviders();
            final String refusal = declared.refusal(name);
            if (refusal != null) {
                return sealed("FAILED", "", name, "", refusal);
            }
            final org.fuin.porelo.agent.api.ProviderDefinition provider =
                    declared.providers().get(name);
            entry =
                    provider == null
                            ? context.vault().read(opener.get()).get(name)
                            : kept(context, provider);
            if (entry != null && signIn(entry.type(), provider != null)) {
                return signInInstead(name, "what the vault keeps for '" + name + "'");
            }
        } catch (org.fuin.porelo.core.credential.CredentialRefusal ex) {
            return sealed("FAILED", "", name, "", String.valueOf(ex.getMessage()));
        } catch (VaultException ex) {
            return sealed("VAULT_LOCKED", "", name, "", "the vault does not open here");
        }
        if (entry == null) {
            return sealed("NO_SUCH_ENTRY", "", name, "", "the vault holds no entry of that name");
        }
        return sealing(key, name, entry);
    }

    /** Whether a kind is a sign-in: of a provider, all but its key; of any other entry, by name. */
    private static boolean signIn(final @Nullable String kind, final boolean ofProvider) {
        return ofProvider
                ? !org.fuin.porelo.app.model.ProviderCredentials.API_KEY.equals(kind)
                : org.fuin.porelo.app.model.ProviderCredentials.OAUTH.equals(kind)
                        || org.fuin.porelo.app.model.ProviderCredentials.ACCESS_TOKEN.equals(kind);
    }

    /**
     * Reads what a provider's record holds, its API key before any sign-in, or {@code null} when it
     * has none. A record restricted to a service or a function is not looked at: the copy would
     * carry no restriction, so the host could use it more widely than this machine.
     */
    private static @Nullable VaultEntry kept(
            final PoreloContext context,
            final org.fuin.porelo.agent.api.ProviderDefinition provider) {
        final org.fuin.porelo.core.credential.CredentialRegistry whole =
                new org.fuin.porelo.core.credential.CredentialRegistry(
                        context.credentialRegistry().all().stream()
                                .filter(record -> record.exception() == null)
                                .toList());
        final List<String> kinds =
                new ArrayList<>(List.of(org.fuin.porelo.app.model.ProviderCredentials.API_KEY));
        kinds.addAll(org.fuin.porelo.app.model.ProviderCredentials.KINDS);
        for (final String kind : kinds) {
            final org.fuin.porelo.core.credential.Credential record;
            try {
                record =
                        whole.answer(
                                org.fuin.porelo.app.model.ProviderCredentials.need(provider, kind),
                                java.util.Set.of(kind));
            } catch (org.fuin.porelo.core.credential.NoCredential none) {
                continue;
            }
            final Optional<VaultEntry> entry =
                    new org.fuin.porelo.app.model.ProviderCredentials(context)
                            .lend(record)
                            .map(lent -> org.fuin.porelo.app.base.ProviderViews.view(record, lent));
            if (entry.isPresent()) {
                return entry.get();
            }
        }
        return null;
    }

    /** Refuses a sign-in before anything is sealed: its copy could not be renewed there. */
    private static SealCredentialAnswer signInInstead(final String name, final String what) {
        return sealed(
                CredentialImport.Outcome.SIGN_IN_INSTEAD.name(),
                "",
                name,
                "",
                what
                        + " is a sign-in that ends, not an API key, and a copy of it cannot be"
                        + " renewed, so nothing was sealed - sign in for Porelo on the machine it"
                        + " was meant for");
    }

    /**
     * Seals an agent's API key, read from its own file and written nowhere here.
     *
     * @param key The receiving key.
     * @param context This machine.
     * @param agent The agent, or {@code null} for the only one installed.
     * @param provider The provider, or {@code null} for the one the agent answers.
     * @param configDirectory Where it keeps its sign-in, or {@code null} for what it declares.
     * @return The answer, as {@link #seal} gives it.
     */
    private static SealCredentialAnswer signIn(
            final String key,
            final PoreloContext context,
            final @Nullable String agent,
            final @Nullable String provider,
            final @Nullable String configDirectory) {
        final CredentialImport.Reading reading =
                CredentialImport.read(context, agent, configDirectory, provider);
        final CredentialImport.Result refusal = reading.refusal();
        if (refusal != null && refusal.outcome() == CredentialImport.Outcome.SIGN_IN_INSTEAD) {
            return signInInstead("", "what the agent holds");
        }
        if (refusal != null) {
            // A failure's words can be what the agent threw, which may quote its file: said
            // without them. The other refusals are this program's own words.
            return sealed(
                    refusal.outcome().name(),
                    "",
                    "",
                    "",
                    refusal.outcome() == CredentialImport.Outcome.FAILED
                            ? FAILED_READING
                            : refusal.detail());
        }
        final VaultEntry entry;
        try {
            entry = java.util.Objects.requireNonNull(reading.entry(), "a reading holds its entry");
        } catch (RuntimeException ex) {
            return sealed("FAILED", "", "", "", FAILED_READING);
        }
        if (!CredentialImport.plainKind(CredentialSeal.kindOf(entry))) {
            return sealed(
                    "FAILED", "", "", "", "the agent's sign-in names a kind that is not a name");
        }
        return sealing(key, reading.name(), entry);
    }

    private static SealCredentialAnswer sealing(
            final String key, final String name, final VaultEntry entry) {
        try {
            return sealed(
                    "SEALED",
                    CredentialSeal.seal(key, name, entry),
                    name,
                    CredentialSeal.kindOf(entry),
                    "");
        } catch (CredentialSeal.TooLarge ex) {
            return sealed("TOO_LARGE", "", name, "", String.valueOf(ex.getMessage()));
        } catch (CredentialSeal.Refused ex) {
            return sealed("BAD_KEY", "", name, "", String.valueOf(ex.getMessage()));
        }
    }

    private static SealCredentialAnswer sealed(
            final String outcome,
            final String blob,
            final String name,
            final String kind,
            final String detail) {
        return SealCredentialAnswer.builder()
                .outcome(outcome)
                .sealed(blob)
                .name(name)
                .kind(kind)
                .detail(detail)
                .build();
    }

    /** The host's side: the receiving keys alive in this daemon, in memory only. */
    static final class Receiving {

        private record Live(CredentialSeal.Receiver receiver, Instant until) {}

        private final Supplier<Clock> clock;

        private final List<Live> live = new ArrayList<>();

        /**
         * Makes the host's side.
         *
         * @param clock The time, read on every call.
         */
        Receiving(final Supplier<Clock> clock) {
            this.clock = clock;
        }

        /**
         * Makes a receiving key for one copy.
         *
         * @param context The host.
         * @return {@code outcome} (READY or VAULT_LOCKED), {@code key}, {@code until}.
         */
        synchronized CredentialReceiverAnswer receiver(final PoreloContext context) {
            if (context.opener().isEmpty() || !context.vault().exists()) {
                return CredentialReceiverAnswer.builder()
                        .outcome("VAULT_LOCKED")
                        .key("")
                        .until("")
                        .build();
            }
            final Instant now = clock.get().instant();
            prune(now);
            while (live.size() >= MOST) {
                live.remove(0);
            }
            final CredentialSeal.Receiver made = CredentialSeal.receiver();
            final Instant until = now.plus(LIFE).truncatedTo(ChronoUnit.SECONDS);
            live.add(new Live(made, until));
            return CredentialReceiverAnswer.builder()
                    .outcome("READY")
                    .key(made.publicKey())
                    .until(until.toString())
                    .build();
        }

        /**
         * Opens a sealed entry with the receiving key it was sealed to, which ends that key, and
         * stores it.
         *
         * @param context The host.
         * @param request {@code sealed}, {@code name}, {@code kind}, {@code replace}.
         * @return {@code outcome}, {@code detail}; never the value.
         */
        ReceiveCredentialAnswer receive(
                final PoreloContext context, final ReceiveCredentialRequest request) {
            final String blob = request.sealed();
            final String name = request.name();
            final String kind = request.kind();
            final boolean replace = request.replace();
            if (VaultNames.reserved(name)) {
                return received("RESERVED", RESERVED);
            }
            final Optional<VaultFile.Opener> opener = context.opener();
            if (opener.isEmpty() || !context.vault().exists()) {
                return received("VAULT_LOCKED", "the vault is not unlocked here");
            }
            // Before the receiving key is spent, so the copy can be repeated once the file is
            // corrected.
            final org.fuin.porelo.agent.api.ProviderDirectory.Found declared =
                    context.declaredProviders();
            final String refusal = declared.refusal(name);
            if (refusal != null) {
                return received("REFUSED", refusal);
            }
            final VaultEntry entry;
            synchronized (this) {
                prune(clock.get().instant());
                if (live.isEmpty()) {
                    return received(
                            "NO_RECEIVER", "no receiving key is alive: it was used or ended");
                }
                VaultEntry opened = null;
                for (final Iterator<Live> each = live.iterator(); each.hasNext(); ) {
                    try {
                        opened = each.next().receiver().open(blob, name, kind);
                        each.remove();
                        break;
                    } catch (CredentialSeal.Refused ex) {
                        // Not sealed to this one; the next may open it.
                    }
                }
                if (opened == null) {
                    return received(
                            "REFUSED",
                            "the sealed credential does not open here: sealed to another key, for"
                                    + " another name or kind, or used already");
                }
                entry = opened;
            }
            final boolean[] existed = {false};
            final org.fuin.porelo.agent.api.ProviderDefinition provider =
                    declared.providers().get(name);
            if (provider != null) {
                return receivedRecord(context, provider, name, entry, replace, opener.get());
            }
            try {
                context.vault()
                        .update(
                                opener.get(),
                                entries -> {
                                    if (entries.containsKey(name) && !replace) {
                                        existed[0] = true;
                                        return entries;
                                    }
                                    final Map<String, VaultEntry> changed =
                                            new LinkedHashMap<>(entries);
                                    changed.put(name, entry);
                                    return changed;
                                });
            } catch (VaultException ex) {
                return received("VAULT_LOCKED", "the vault could not be written here");
            }
            return existed[0]
                    ? received("EXISTS", "the vault already holds an entry of that name")
                    : received("STORED", "");
        }

        /** Keeps a provider's credential, as the host's record of its kind. */
        private static ReceiveCredentialAnswer receivedRecord(
                final PoreloContext context,
                final org.fuin.porelo.agent.api.ProviderDefinition provider,
                final String name,
                final VaultEntry entry,
                final boolean replace,
                final VaultFile.Opener opener) {
            final org.fuin.porelo.app.model.ProviderCredentials credentials =
                    new org.fuin.porelo.app.model.ProviderCredentials(context);
            try {
                final String kind =
                        entry.type() == null
                                ? org.fuin.porelo.app.model.ProviderCredentials.API_KEY
                                : entry.type();
                if (!replace && credentials.kept(provider, kind)) {
                    return received("EXISTS", "the vault already holds an entry of that name");
                }
                credentials.keep(provider, Map.of(name, entry), name, opener);
            } catch (org.fuin.porelo.core.credential.CredentialRefusal ex) {
                return received("REFUSED", String.valueOf(ex.getMessage()));
            } catch (java.io.IOException | VaultException ex) {
                return received("VAULT_LOCKED", "the vault could not be written here");
            }
            return received("STORED", "");
        }

        private void prune(final Instant now) {
            live.removeIf(each -> !now.isBefore(each.until()));
        }

        private static ReceiveCredentialAnswer received(final String outcome, final String detail) {
            return ReceiveCredentialAnswer.builder().outcome(outcome).detail(detail).build();
        }
    }
}
