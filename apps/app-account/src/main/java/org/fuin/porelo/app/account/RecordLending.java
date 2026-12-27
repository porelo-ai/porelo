package org.fuin.porelo.app.account;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.core.credential.CredentialNeed;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.credential.CredentialRegistry;
import org.fuin.porelo.core.credential.NoCredential;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.ForgeFacts;
import org.jspecify.annotations.Nullable;

/**
 * Lends a person's credential record to a task by what the task needs, and checks before every use
 * of the loan that it still stands.
 *
 * <p>Every refusal is a {@link CredentialRefusal} in words that name what to run and hold no
 * secret.
 */
public final class RecordLending {

    /** The outcome of a refusal for a shut vault. */
    public static final String VAULT_LOCKED = "VAULT_LOCKED";

    private static final Duration WAIT = Duration.ofSeconds(10);

    private final Parts parts;

    /**
     * What it takes of the machine.
     *
     * @param records Reads the account's credential records anew.
     * @param adapters Describes the installed adapters.
     * @param opener What opens the vault without asking anybody, or nothing when it is shut.
     * @param secrets Releases a record's secret.
     * @param unlock Names the command that opens the vault.
     */
    public record Parts(
            Supplier<CredentialRegistry> records,
            Supplier<List<ForgeAdapters.Described>> adapters,
            Supplier<Optional<VaultFile.Opener>> opener,
            Secrets secrets,
            Supplier<String> unlock) {

        /** Refuses a missing part. */
        public Parts {
            Objects.requireNonNull(records, "records");
            Objects.requireNonNull(adapters, "adapters");
            Objects.requireNonNull(opener, "opener");
            Objects.requireNonNull(secrets, "secrets");
            Objects.requireNonNull(unlock, "unlock");
        }

        /**
         * Returns a machine's parts.
         *
         * @param context The machine.
         * @return The parts.
         */
        public static Parts of(final AccountContext context) {
            return new Parts(
                    context::credentialRegistry,
                    () -> ForgeAdapters.of(context).described(context.limits().machines(WAIT)),
                    context::opener,
                    (record, opener) -> new NeedCredentials(context).secretOf(record, opener),
                    () -> new NeedCredentials(context).unlockCommand());
        }
    }

    /** Releases a record's secret, renewed first when it is due. */
    @FunctionalInterface
    public interface Secrets {

        /**
         * Releases the secret bound to a record.
         *
         * @param record The record as it stands.
         * @param opener Opens the vault.
         * @return The secret, or {@code null} when the vault holds none bound to it.
         */
        @Nullable VaultEntry of(Credential record, VaultFile.Opener opener);
    }

    /**
     * Constructor.
     *
     * @param parts What it takes of the machine.
     */
    public RecordLending(final Parts parts) {
        this.parts = Objects.requireNonNull(parts, "parts");
    }

    /**
     * Returns the lending of this machine's records.
     *
     * @param context The machine.
     * @return It.
     */
    public static RecordLending of(final AccountContext context) {
        return new RecordLending(Parts.of(context));
    }

    /**
     * Finds the record that answers the need at an instance, and where its token goes.
     *
     * @param asked The instance as a run names it, {@code ADAPTER@ADDRESS}.
     * @return The loan. Whether its token can be had is asked with {@link #token(RecordLoan)}.
     * @throws CredentialRefusal When the instance is none a record is lent for, or no record or two
     *     equally narrow ones answer.
     */
    public RecordLoan find(final String asked) {
        final Credential.Instance instance;
        try {
            instance = Credential.Instance.parse(asked);
        } catch (final CredentialException ex) {
            throw new CredentialRefusal(
                    "INSTANCE_UNKNOWN",
                    "the instance a credential is lent for is named ADAPTER@ADDRESS, such as"
                            + " forge@https://forge.example/: "
                            + ex.getMessage());
        }
        if (instance.path() != null) {
            throw new CredentialRefusal(
                    "INSTANCE_UNKNOWN",
                    "the instance a credential is lent for has no path; name it "
                            + instance.adapter()
                            + "@"
                            + instance.address());
        }
        final AdapterDescription description = description(instance);
        final AdapterDescription.Service service =
                description
                        .service(RecordLoan.SERVICE)
                        .filter(each -> each.functions().contains(RecordLoan.FUNCTION))
                        .orElseThrow(
                                () ->
                                        new CredentialRefusal(
                                                "SERVICE_UNKNOWN",
                                                "the adapter "
                                                        + instance.adapter()
                                                        + " does not offer "
                                                        + RecordLoan.SERVICE
                                                        + ": "
                                                        + RecordLoan.FUNCTION
                                                        + ", so no credential is lent for it"));
        final String destination = destination(description.facts(), instance);
        final CredentialNeed need = RecordLoan.need(instance);
        final Credential record;
        try {
            record = parts.records().get().answer(need, Set.copyOf(service.credentialKinds()));
        } catch (final NoCredential none) {
            throw new CredentialRefusal(
                    none.outcome(), none.getMessage() + "; " + signIn(instance, null));
        }
        final RecordLoan loan =
                new RecordLoan(
                        record.id(),
                        record.checksum(),
                        instance.adapter(),
                        instance.address(),
                        RecordLoan.SERVICE,
                        RecordLoan.FUNCTION,
                        destination);
        checked(record, loan);
        return loan;
    }

    private AdapterDescription description(final Credential.Instance instance) {
        final ForgeAdapters.Described row =
                parts.adapters().get().stream()
                        .filter(each -> each.name().equals(instance.adapter()))
                        .findFirst()
                        .orElseThrow(
                                () ->
                                        new CredentialRefusal(
                                                "ADAPTER_UNKNOWN",
                                                "no adapter "
                                                        + instance.adapter()
                                                        + " is installed, so no credential is lent"
                                                        + " for it"));
        final AdapterDescription description = row.description();
        if (description == null || row.refused() != null) {
            throw new CredentialRefusal(
                    "ADAPTER_UNKNOWN",
                    "the adapter "
                            + instance.adapter()
                            + " is refused or did not describe itself, so no credential is lent for"
                            + " it");
        }
        return description;
    }

    /**
     * The API host the adapter pairs with the instance's web host. It pairs hosts, not ports, so an
     * instance at another port than https's own has none.
     */
    private static String destination(final ForgeFacts facts, final Credential.Instance instance) {
        final URI web = URI.create(instance.address());
        final boolean own =
                "https".equals(web.getScheme()) && (web.getPort() < 0 || web.getPort() == 443);
        return facts.apiAliases().stream()
                .filter(alias -> own && alias.web().equals(web.getHost().toLowerCase(Locale.ROOT)))
                .map(alias -> "https://" + alias.api())
                .findFirst()
                .orElseThrow(
                        () ->
                                new CredentialRefusal(
                                        "INSTANCE_UNSERVED",
                                        "the adapter "
                                                + instance.adapter()
                                                + " names no API address for "
                                                + instance.address()
                                                + ", so a credential for it cannot be lent to a"
                                                + " task"));
    }

    /**
     * Returns the token of a loan, once the record it was lent from is found to stand as it did.
     *
     * <p>Asked before every use: the record is read anew, by the id the loan names and no other, it
     * has to answer the loan's need at the loan's exact origin and to be the record that was lent,
     * by its checksum, and its secret has to be bound to it. A token that is due is renewed first.
     *
     * @param loan The loan.
     * @return The token.
     * @throws CredentialRefusal When any of it does not hold; no other record takes its place.
     */
    public String token(final RecordLoan loan) {
        final Credential record =
                parts.records().get().all().stream()
                        .filter(each -> each.id().equals(loan.id()))
                        .findFirst()
                        .orElseThrow(
                                () ->
                                        new CredentialRefusal(
                                                "NO_CREDENTIAL",
                                                "the credential '"
                                                        + loan.id()
                                                        + "' this task was lent is gone; "
                                                        + signIn(instance(loan), loan.id())));
        checked(record, loan);
        final VaultFile.Opener opener =
                parts.opener()
                        .get()
                        .orElseThrow(
                                () ->
                                        new CredentialRefusal(
                                                VAULT_LOCKED,
                                                "the credential '"
                                                        + loan.id()
                                                        + "' cannot be read: the vault is locked;"
                                                        + " run '"
                                                        + parts.unlock().get()
                                                        + "'"));
        final VaultEntry held = parts.secrets().of(record, opener);
        if (held == null || held.value().isBlank()) {
            throw new CredentialRefusal(
                    "MISSING_VALUE",
                    "the credential '"
                            + loan.id()
                            + "' holds no secret as its record stands; "
                            + signIn(record.instance(), loan.id()));
        }
        return held.value();
    }

    /** Refuses a record that does not answer the loan, exactly there, as it stands now. */
    private static void checked(final Credential record, final RecordLoan loan) {
        try {
            new CredentialRegistry(List.of(record)).answer(loan.need(), Set.of(record.kind()));
        } catch (final CredentialRefusal ex) {
            throw changed(loan);
        }
        if (!loan.at(record.instance().address())) {
            throw changed(loan);
        }
        if (!record.checksum().equals(loan.binding())) {
            // Another account's sign-in under the same id answers the need as well: its secret is
            // bound to the record as it stands now, which is not the one that was lent.
            throw new CredentialRefusal(
                    "NO_CREDENTIAL",
                    "the credential '"
                            + loan.id()
                            + "' is no longer the one this task was lent, so it is not lent;"
                            + " start a new task");
        }
        if (record.source() != Credential.Source.VAULT) {
            throw new CredentialRefusal(
                    "SOURCE_REFUSED",
                    "the credential '"
                            + record.id()
                            + "' is not kept in the vault, so nothing binds its secret to it and it"
                            + " is not lent to a task; "
                            + signIn(record.instance(), null));
        }
        if (record.expiredAt(Instant.now())) {
            throw new CredentialRefusal(
                    "EXPIRED",
                    "the credential '"
                            + record.id()
                            + "' expired at "
                            + record.expires()
                            + "; "
                            + signIn(record.instance(), record.id()));
        }
    }

    private static CredentialRefusal changed(final RecordLoan loan) {
        return new CredentialRefusal(
                "NO_CREDENTIAL",
                "the credential '"
                        + loan.id()
                        + "' no longer answers "
                        + loan.need().words()
                        + "; "
                        + signIn(instance(loan), null));
    }

    private static Credential.Instance instance(final RecordLoan loan) {
        return new Credential.Instance(loan.adapter(), loan.origin(), null);
    }

    private static String signIn(final Credential.Instance instance, final @Nullable String id) {
        return "sign in with 'porelo credentials sign-in --instance "
                + instance.adapter()
                + "@"
                + instance.address()
                + (id == null ? "" : " --id " + id)
                + "'";
    }
}
