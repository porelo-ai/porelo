package org.fuin.porelo.app.account;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialAccountDiffers;
import org.fuin.porelo.core.credential.CredentialRegistry;
import org.fuin.porelo.core.process.CalledOff;
import org.fuin.porelo.vault.VaultEntry;
import org.jspecify.annotations.Nullable;

/** Asks whose account a credential opens and records the answer at its first use. */
public final class CredentialConfirmation {
    private final AccountContext context;
    private final CredentialRecords records;
    private final AccountProbe accounts;

    /**
     * Constructor: asks through the installed forge adapters and ssh.
     *
     * @param context The machine.
     */
    public CredentialConfirmation(final AccountContext context) {
        this(
                context,
                new CredentialRecords(context),
                new CredentialAccounts(context, () -> CredentialReadiness.forges(context)));
    }

    /**
     * Constructor.
     *
     * @param context The machine.
     * @param records Where an answer is recorded.
     * @param accounts Asks an instance.
     */
    public CredentialConfirmation(
            final AccountContext context,
            final CredentialRecords records,
            final AccountProbe accounts) {
        this.context = context;
        this.records = records;
        this.accounts = accounts;
    }

    /** Asks an instance whose secret this is; null means that it cannot answer. */
    @FunctionalInterface
    public interface AccountProbe {
        /** Returns the instance's account answer, never the secret. */
        Credential.@Nullable Account ask(Credential credential, @Nullable VaultEntry value);

        /**
         * Returns the answer when a use asks as the user its own address names.
         *
         * @param credential The record.
         * @param value Its secret.
         * @param user The ssh user the use connects as.
         * @return The answer.
         */
        default Credential.@Nullable Account ask(
                Credential credential, @Nullable VaultEntry value, String user) {
            return ask(credential, value);
        }
    }

    /**
     * Asks an instance whose account a secret opens, as storing asks it.
     *
     * @return The answer, or {@code null} when the instance cannot be asked or refuses to say.
     */
    public Credential.@Nullable Account asked(Credential credential, @Nullable VaultEntry value) {
        return asked(credential, value, "git");
    }

    /** Asks as the ssh user a use connects as, which a record of a plain git host does not hold. */
    Credential.@Nullable Account asked(
            Credential credential, @Nullable VaultEntry value, String user) {
        try {
            return accounts.ask(credential, value, user);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** Which credentials this process already asked and got no answer for. */
    private static final java.util.Set<String> UNANSWERED = ConcurrentHashMap.newKeySet();

    /**
     * Checks a credential whose account was not confirmed, at its first use.
     *
     * <p>The instance is asked as storing asks it. An answer confirms the credential and is
     * recorded; no answer leaves it as it is, and is not asked again by this process. An answer
     * that is not the account the record names refuses the credential by its id.
     *
     * @param record The credential about to be used.
     * @param value Its secret.
     * @return The credential as it stands after the check.
     * @throws CredentialAccountDiffers When the instance names another account than the record.
     * @throws IOException When the confirmed record cannot be written.
     */
    public Credential confirm(Credential record, VaultEntry value) throws IOException {
        return confirmAs(record, value, "git");
    }

    /**
     * Checks a credential at its first use, asking an ssh host as the user the use's address names.
     *
     * @param record The credential about to be used.
     * @param value Its secret.
     * @param url The address the use connects to.
     * @return The credential as it stands after the check.
     * @throws CredentialAccountDiffers When the instance names another account than the record.
     * @throws IOException When the confirmed record cannot be written.
     */
    public Credential confirm(Credential record, VaultEntry value, String url) throws IOException {
        final String user = ForgeIdentity.userIn(url);
        return confirmAs(record, value, user == null ? "git" : user);
    }

    private Credential confirmAs(Credential record, VaultEntry value, String user)
            throws IOException {
        if (record.confirmed() || UNANSWERED.contains(record.id() + "@" + records.registryFile())) {
            return record;
        }
        final Credential.Account answer = asked(record, value, user);
        if (answer == null) {
            // Called off is not unanswered: the next use asks.
            CalledOff.check();
            UNANSWERED.add(record.id() + "@" + records.registryFile());
            return record;
        }
        if (record.account() != null && !record.account().login().equals(answer.login())) {
            throw new CredentialAccountDiffers(
                    record.id(), record.account().login(), answer.login());
        }
        final Credential confirmed = record.withAccount(answer, true);
        // Opened before the registry lock, never inside it.
        final var opener = context.opener();
        if (opener.isEmpty() || record.source() != Credential.Source.VAULT) {
            return record;
        }
        final Credential[] result = {record};
        records.toTheEndUnderRegistryLock(
                () -> {
                    final List<Credential> now =
                            CredentialRegistry.read(records.registryFile()).all();
                    // Nothing is done when the record or its secret is no longer what was asked.
                    if (!now.contains(record)) return;
                    final List<Credential> next = new ArrayList<>();
                    for (final Credential each : now) {
                        next.add(each.id().equals(record.id()) ? confirmed : each);
                    }
                    if (records.bindThenRecord(
                            opener.get(),
                            record.vaultName(),
                            value::equals,
                            CredentialSecrets.bind(confirmed, CredentialRecords.secretOf(value)),
                            next)) result[0] = confirmed;
                });
        return result[0];
    }
}
