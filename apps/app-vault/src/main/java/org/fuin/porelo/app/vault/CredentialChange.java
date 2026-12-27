package org.fuin.porelo.app.vault;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.fuin.porelo.app.account.VaultNames;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.ProviderViews;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.app.model.LoginCredentials;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultException;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.vault.oauth.Grants;
import org.jspecify.annotations.Nullable;

/**
 * Removes a vault entry, or replaces its value, for a caller that cannot be asked anything: the
 * daemon, on behalf of a client of its socket.
 *
 * <p>The same changes {@code porelo vault remove} and {@code porelo vault put} make at the machine,
 * refused by name wherever those commands would need a person: a shut vault, a grant to revoke at
 * its service. The value is never part of a refusal, a message or a {@code toString}.
 */
public final class CredentialChange {

    /** Why a change was refused; nothing was changed. */
    public enum Reason {
        /** There is no vault on this machine. */
        NO_VAULT,
        /** The vault is shut: nothing held opens it, and nobody can be asked. */
        VAULT_LOCKED,
        /** The vault holds no entry of that name. */
        NO_SUCH_CREDENTIAL,
        /** The name is a task's or a grant's own entry, which no listing shows. */
        RESERVED,
        /** Its grant or client registration is ended at the service first, at the machine. */
        GRANTED,
        /** A running task borrows it, and keeps what it read until it stops. */
        BORROWED,
        /** A credential record still binds the secret: its record is forgotten first. */
        RECORDED,
        /** The value given is empty. */
        NO_VALUE,
        /** The value looks like a private key this machine cannot sign with. */
        VALUE_UNREADABLE
    }

    /** A change refused by name, carrying the entry's name and never its value. */
    public static final class Refused extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final Reason reason;

        private final String name;

        private final List<String> tasks;

        Refused(final Reason reason, final String name, final List<String> tasks) {
            super(reason.name() + " " + name);
            this.reason = reason;
            this.name = name;
            this.tasks = List.copyOf(tasks);
        }

        Refused(final Reason reason, final String name) {
            this(reason, name, List.of());
        }

        /**
         * Returns why.
         *
         * @return The reason.
         */
        public Reason reason() {
            return reason;
        }

        /**
         * Returns the entry's name.
         *
         * @return The name.
         */
        public String name() {
            return name;
        }

        /**
         * Returns the running tasks that borrow the entry, for {@link Reason#BORROWED}.
         *
         * @return Their containers, empty otherwise.
         */
        public List<String> tasks() {
            return tasks;
        }
    }

    private final PoreloContext context;

    private final Supplier<List<TaskInventory.Task>> tasks;

    /**
     * Constructor.
     *
     * @param context The machine.
     * @param tasks The tasks on it, asked only once the vault is known to hold the entry.
     */
    public CredentialChange(
            final PoreloContext context, final Supplier<List<TaskInventory.Task>> tasks) {
        this.context = context;
        this.tasks = tasks;
    }

    /**
     * Removes an entry, with the client secret a sign-in left beside it.
     *
     * @param name The entry, as the vault's listing names it.
     * @throws Refused If it cannot be removed here; nothing was changed.
     * @throws VaultException If the vault cannot be read or written, or the file that declares the
     *     provider of that name is refused; then nothing was changed.
     */
    public void remove(final String name) {
        if (name.startsWith(VaultNames.CREDENTIAL_PREFIX)) {
            removeSecret(name);
            return;
        }
        final org.fuin.porelo.agent.api.ProviderDirectory.Found providers =
                context.declaredProviders();
        final String refusal = providers.refusal(name);
        if (refusal != null) {
            // Its records are found, and a grant recognized, by the provider's file.
            throw new VaultException(refusal + "; nothing was removed");
        }
        final VaultFile.Opener opener = opener(name);
        final Map<String, VaultEntry> held = context.vault().read(opener);
        final org.fuin.porelo.agent.api.ProviderDefinition provider =
                providers.providers().get(name);
        if (provider != null) {
            removeProvider(name, provider, opener, held);
            return;
        }
        requireCredential(held, name);
        if (needsTheService(held, name)) {
            throw new Refused(Reason.GRANTED, name);
        }
        requireNotBorrowed(name);
        context.vault()
                .update(
                        opener,
                        entries -> {
                            // Checked again under the vault's lock: another process may have
                            // removed it since.
                            requireCredential(entries, name);
                            // A grant made since the first read must be ended at its service too.
                            if (needsTheService(entries, name)) {
                                throw new Refused(Reason.GRANTED, name);
                            }
                            removeFrom(entries, name);
                            return entries;
                        });
    }

    /**
     * Removes what a provider's name stands for: its records with the secrets they bind, and the
     * plain entries kept under the name, whether or not a plain entry is there.
     */
    private void removeProvider(
            final String name,
            final org.fuin.porelo.agent.api.ProviderDefinition provider,
            final VaultFile.Opener opener,
            final Map<String, VaultEntry> held) {
        if (!granted(context, provider, VaultNames.credentialsOnly(held).get(name), opener)
                        .isEmpty()
                || needsTheService(held, name)) {
            // A grant a person made is ended at its service first, at the machine.
            throw new Refused(Reason.GRANTED, name);
        }
        requireNotBorrowed(name);
        boolean removed;
        try {
            removed = new ProviderCredentials(context).forget(provider, opener) > 0;
        } catch (java.io.IOException ex) {
            throw new VaultException("cannot forget the records: " + ex.getMessage());
        }
        final boolean[] plain = {false};
        context.vault()
                .update(
                        opener,
                        entries -> {
                            // Under the vault's lock; a grant or registration made since the first
                            // read must be ended at its service too.
                            if (needsTheService(entries, name)) {
                                throw new Refused(Reason.GRANTED, name);
                            }
                            plain[0] = removeFrom(entries, name);
                            return entries;
                        });
        removed |= plain[0];
        if (!removed) {
            throw new Refused(Reason.NO_SUCH_CREDENTIAL, name);
        }
    }

    /**
     * A provider's record that a person's grant made: what removing it must first tell the service.
     *
     * @param refreshToken The refresh token that revokes it, or {@code null} for a token that never
     *     ends, which nothing here can revoke.
     */
    record Granted(@Nullable String refreshToken) {

        @Override
        public String toString() {
            // A secret is never in a line.
            return "Granted";
        }
    }

    /**
     * Reads the records of a provider that a grant made: while the entry under the provider's name
     * is a client a person grants authorizations to, its {@code oauth} and {@code access-token}
     * records are that grant; without such a client they are an agent's own sign-in or a pasted
     * token, which the service has nothing to revoke for.
     *
     * @param context The machine.
     * @param provider The provider.
     * @param client The entry under the provider's name, or {@code null}.
     * @param opener Opens the vault.
     * @return One for each such record.
     */
    static List<Granted> granted(
            final PoreloContext context,
            final org.fuin.porelo.agent.api.ProviderDefinition provider,
            final @Nullable VaultEntry client,
            final VaultFile.Opener opener) {
        if (client == null || !Grants.isGrant(client.type())) {
            return List.of();
        }
        final Map<String, VaultEntry> everything = context.vault().read(opener);
        final java.util.ArrayList<Granted> granted = new java.util.ArrayList<>();
        for (final org.fuin.porelo.core.credential.Credential record :
                org.fuin.porelo.core.credential.CredentialRegistry.read(
                                context.paths().vault().credentialRegistry())
                        .all()) {
            if (!ProviderViews.of(provider, record)) {
                continue;
            }
            if (ProviderCredentials.ACCESS_TOKEN.equals(record.kind())) {
                granted.add(new Granted(null));
            } else if (ProviderCredentials.OAUTH.equals(record.kind())) {
                // The parts as bound: the one read for a use leaves the token alone.
                granted.add(
                        new Granted(
                                ProviderViews.lend(record, everything)
                                        .map(ProviderViews.Lent::refreshToken)
                                        .orElse(null)));
            }
        }
        return granted;
    }

    /**
     * Removes the secret a credential record bound, once the record is gone: only the record's id
     * ever named it, so no listing shows it and nothing else could remove it.
     */
    private void removeSecret(final String name) {
        if (!context.vault().exists()) {
            throw new Refused(Reason.NO_VAULT, name);
        }
        final VaultFile.Opener opener =
                context.opener().orElseThrow(() -> new Refused(Reason.VAULT_LOCKED, name));
        final String id = name.substring(VaultNames.CREDENTIAL_PREFIX.length());
        final CredentialDeclarations declarations = new CredentialDeclarations(context);
        context.vault()
                .update(
                        opener,
                        entries -> {
                            // Under the vault's lock, which a store of the record also holds
                            // while it writes the record.
                            if (declarations.recorded(id)) {
                                throw new Refused(Reason.RECORDED, name);
                            }
                            if (entries.remove(name) == null) {
                                throw new Refused(Reason.NO_SUCH_CREDENTIAL, name);
                            }
                            return entries;
                        });
    }

    /**
     * Replaces an entry's value, keeping its kind and settings.
     *
     * @param name The entry, as the vault's listing names it.
     * @param value The new value.
     * @return Whether the vault was written, {@code false} when the entry already held exactly
     *     this.
     * @throws Refused If it cannot be replaced here; nothing was changed.
     * @throws VaultException If the vault cannot be read or written.
     */
    public boolean replace(final String name, final String value) {
        final VaultFile.Opener opener = opener(name);
        // Refused before a task is asked about, and built again under the lock below.
        entry(name, value, requireCredential(context.vault().read(opener), name));
        requireNotBorrowed(name);
        return context.vault()
                .update(
                        opener,
                        entries ->
                                VaultPutting.replace(
                                        entries,
                                        name,
                                        // From the entry as it stands under the lock: its kind and
                                        // settings may have changed since the first read.
                                        entry(name, value, requireCredential(entries, name))));
    }

    /** Reads the value as {@code vault put} reads a file's, and keeps the entry's kind. */
    private static VaultEntry entry(
            final String name, final String given, final VaultEntry before) {
        if (given.isBlank()) {
            // Before the file's form: a grant's kind reads blank as "no secret", which a replace
            // must not quietly write.
            throw new Refused(Reason.NO_VALUE, name);
        }
        String value = VaultPutting.fileValue(given, before.type());
        String type = before.type();
        if (org.fuin.porelo.vault.OpenSshPrivateKey.looksLikeAnyPrivateKey(value)) {
            try {
                value = VaultPutting.checkedKey(value, name).value();
            } catch (VaultException ex) {
                throw new Refused(Reason.VALUE_UNREADABLE, name);
            }
            type = type == null ? "ssh-key" : type;
        }
        if (value.isEmpty()) {
            throw new Refused(Reason.NO_VALUE, name);
        }
        return new VaultEntry(value, type, before.settings());
    }

    private VaultFile.Opener opener(final String name) {
        if (!context.vault().exists()) {
            throw new Refused(Reason.NO_VAULT, name);
        }
        if (VaultNames.reserved(name)) {
            throw new Refused(Reason.RESERVED, name);
        }
        // Never asked for: a daemon has no terminal, and a prompt nobody sees would hang the call.
        return context.opener().orElseThrow(() -> new Refused(Reason.VAULT_LOCKED, name));
    }

    private static VaultEntry requireCredential(
            final Map<String, VaultEntry> entries, final String name) {
        final VaultEntry entry = VaultNames.credentialsOnly(entries).get(name);
        if (entry == null) {
            throw new Refused(Reason.NO_SUCH_CREDENTIAL, name);
        }
        return entry;
    }

    private void requireNotBorrowed(final String name) {
        final List<String> borrowing = borrowing(name, tasks.get());
        if (!borrowing.isEmpty()) {
            throw new Refused(Reason.BORROWED, name, borrowing);
        }
    }

    /**
     * Names the running tasks that borrow an entry: as a credential beyond their agent's, or as
     * their provider's.
     *
     * @param name The entry.
     * @param tasks The tasks on this machine.
     * @return Their containers, in the order given.
     */
    public static List<String> borrowing(final String name, final List<TaskInventory.Task> tasks) {
        return tasks.stream()
                .filter(TaskInventory.Task::running)
                .filter(
                        task ->
                                borrows(task.credentials().get(name))
                                        || name.equals(task.provider()))
                .map(TaskInventory.Task::name)
                .toList();
    }

    /** Whether what a task holds under a name is a vault entry, not a record lent under it. */
    private static boolean borrows(final @Nullable String destination) {
        return destination != null && !org.fuin.porelo.app.account.RecordLoan.asked(destination);
    }

    /**
     * Removes an entry with what was kept for it: its grant, a sign-in's client secret and the
     * client registered for it.
     *
     * @param entries What the vault holds; changed in place.
     * @param name The entry.
     * @return Whether anything was there to remove.
     */
    static boolean removeFrom(final java.util.Map<String, VaultEntry> entries, final String name) {
        boolean removed = entries.remove(name) != null;
        removed |= entries.remove(TaskSecrets.GRANT_PREFIX + name) != null;
        removed |= entries.remove(TaskSecrets.CLIENT_SECRET_PREFIX + name) != null;
        removed |= entries.remove(VaultNames.REGISTRATION_PREFIX + name) != null;
        return removed;
    }

    /**
     * Says whether removing an entry first needs its service told: a grant a person gave, a token
     * nothing here can revoke, or a client registered there.
     *
     * @param entries What the vault holds.
     * @param name The entry.
     * @return Whether a caller that cannot reach a person must leave the removal to the terminal.
     */
    private static boolean needsTheService(
            final java.util.Map<String, VaultEntry> entries, final String name) {
        final VaultEntry grant = entries.get(TaskSecrets.GRANT_PREFIX + name);
        final VaultEntry entry = entries.get(name);
        return (grant != null && !ownSignIn(grant, entry))
                || entries.containsKey(VaultNames.REGISTRATION_PREFIX + name);
    }

    /**
     * Tells what renews an agent's own sign-in from a person's grant: both are kept as a refresh
     * token, and only the entry beside it says which. The former is only forgotten on removal; the
     * latter is revoked at its service.
     *
     * @param grant The refresh token kept for the entry, or {@code null}.
     * @param entry The entry the refresh token is kept for, or {@code null}.
     * @return Whether {@code grant} renews an agent's own sign-in.
     */
    static boolean ownSignIn(final @Nullable VaultEntry grant, final @Nullable VaultEntry entry) {
        return grant != null
                && LoginCredentials.REFRESH.equals(grant.type())
                && !(entry != null && Grants.isGrant(entry.type()));
    }
}
