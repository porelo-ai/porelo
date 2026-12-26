package org.fuin.porelo.app.model;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import org.fuin.porelo.app.account.CredentialAccounts;
import org.fuin.porelo.app.account.CredentialAdapters;
import org.fuin.porelo.app.account.CredentialConfirmation;
import org.fuin.porelo.app.account.CredentialReadiness;
import org.fuin.porelo.app.account.CredentialRecords;
import org.fuin.porelo.app.account.CredentialSecrets;
import org.fuin.porelo.app.account.CredentialWords;
import org.fuin.porelo.app.account.ForgeAdapters;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialAccountDiffers;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.credential.CredentialRegistry;
import org.fuin.porelo.core.credential.CredentialsCollide;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.jspecify.annotations.Nullable;

/** Checks and records a credential, with its secret bound before any reader receives it. */
public final class CredentialDeclarations {
    private final PoreloContext context;
    private final CredentialRecords records;
    private final CredentialReadiness readiness;
    private final CredentialConfirmation.AccountProbe accounts;
    private @Nullable List<ForgeAdapters.Described> described;

    /** Uses the installed adapter or SSH identity question. */
    public CredentialDeclarations(PoreloContext context) {
        this.context = context;
        this.records = new CredentialRecords(context, this::step);
        this.readiness = new CredentialReadiness(context, this::checkAdapter);
        this.accounts = new CredentialAccounts(context, this::described);
    }

    /** Uses an injected account question for a local test. */
    public CredentialDeclarations(
            PoreloContext context, CredentialConfirmation.AccountProbe accounts) {
        this.context = context;
        this.records = new CredentialRecords(context, this::step);
        this.readiness = new CredentialReadiness(context, this::checkAdapter);
        this.accounts = accounts;
    }

    /**
     * Takes the adapters' descriptions as given, instead of asking each installed adapter, for a
     * test that has none installed.
     *
     * @param rows What the adapters describe.
     * @return This.
     */
    CredentialDeclarations describedBy(final List<ForgeAdapters.Described> rows) {
        this.described = rows;
        return this;
    }

    /** Runs at each {@link CredentialRecords.Step}; nothing outside a test. */
    private Consumer<CredentialRecords.Step> steps = step -> {};

    /**
     * Runs something at each step of a write of a secret and its record, for a test that fails the
     * vault or the registry at a step.
     *
     * @param hook What runs at a step.
     * @return This.
     */
    CredentialDeclarations steppingThrough(final Consumer<CredentialRecords.Step> hook) {
        this.steps = hook;
        return this;
    }

    private void step(final CredentialRecords.Step step) {
        steps.accept(step);
    }

    /** Returns what writes the records and their vault entries. */
    public CredentialRecords records() {
        return records;
    }

    /** Returns what asks an unconfirmed credential's account at its first use. */
    public CredentialConfirmation confirmation() {
        return new CredentialConfirmation(context, records, accounts);
    }

    /**
     * Says what declaring this would do, and writes nothing: every refusal a real declaration gives
     * - an unknown adapter, a kind that cannot open that destination, a public key, a value that is
     * not there, a shut vault - asked before the record exists.
     */
    public CredentialReadiness.Check wouldDeclare(Credential credential) {
        return readiness.wouldDeclare(credential);
    }

    /**
     * Says whether a declared record would work for an address, without a network call.
     *
     * @param record The record a need picked.
     * @param url The address it is used for.
     * @return The outcome.
     */
    public CredentialReadiness.Check checkRecorded(Credential record, String url) {
        return readiness.checkRecorded(record, url);
    }

    /** Checks presence without giving out a value. */
    public boolean holdsValue(Credential record) {
        return readiness.holdsValue(record);
    }

    /** What storing or previewing answered; nothing holds a secret. */
    public record Stored(
            Credential record,
            boolean replaced,
            boolean recorded,
            String outcome,
            @Nullable String collidesWith,
            String identity,
            String detail,
            List<String> storeCommand) {}

    /**
     * Checks a record against what serves it: an installed adapter's describe, or, for a model
     * call, the provider's own file, which plays the adapter and takes its three kinds.
     */
    private void checkAdapter(Credential record) {
        final String refusal = context.declaredProviders().refusal(record.instance().adapter());
        if (refusal != null) {
            throw new CredentialRefusal("ADAPTER_UNKNOWN", refusal);
        }
        if (ProviderCredentials.isModel(context, record)) {
            ProviderCredentials.requireKind(record);
        } else {
            require(record);
        }
    }

    /** Describes each installed adapter once for this object, however many records it checks. */
    private org.fuin.porelo.wire.adapter.AdapterDescription require(Credential record) {
        return CredentialAdapters.require(described(), record);
    }

    /**
     * Returns the adapters' descriptions this object checks records against, read from the
     * installed adapters the first time they are needed.
     *
     * @return Each adapter and what it describes.
     */
    public List<ForgeAdapters.Described> described() {
        if (described == null) described = describedAdapters(context);
        return described;
    }

    /**
     * Describes every installed adapter once, for a caller that checks several records. An
     * installed transport is an adapter too, of the {@link CredentialAdapters#CHAT} service: it
     * asks no describe here, since what a record at its server may state is {@link
     * CredentialAdapters#REGISTER}, {@link CredentialAdapters#READ} or {@link
     * CredentialAdapters#SEND} with a token, and what it is lent for is its own describe's word.
     */
    public static List<ForgeAdapters.Described> describedAdapters(final PoreloContext context) {
        final List<ForgeAdapters.Described> all =
                new ArrayList<>(
                        ForgeAdapters.of(context)
                                .described(context.limits().machines(Duration.ofSeconds(10))));
        final Set<String> taken = new HashSet<>();
        all.forEach(row -> taken.add(row.name()));
        for (final String transport :
                TransportDirectory.of(context.paths().messaging()).byName().keySet()) {
            if (taken.add(transport)) {
                all.add(
                        new ForgeAdapters.Described(
                                transport,
                                false,
                                AdapterDescription.of(transport, List.of(), chat()),
                                null));
            } else {
                // An installed adapter of the transport's name serves its chat beside its own.
                for (int i = 0; i < all.size(); i++) {
                    final ForgeAdapters.Described row = all.get(i);
                    final AdapterDescription own = row.description();
                    if (row.name().equals(transport)
                            && own != null
                            && own.service(CredentialAdapters.CHAT).isEmpty()) {
                        final List<AdapterDescription.Service> services =
                                new ArrayList<>(own.services());
                        services.add(chat());
                        all.set(
                                i,
                                new ForgeAdapters.Described(
                                        row.name(),
                                        row.builtIn(),
                                        new AdapterDescription(
                                                own.adapter(), services, own.gitAddresses()),
                                        row.refused()));
                    }
                }
            }
        }
        return all;
    }

    /** The chat service a transport's records are held under. */
    private static AdapterDescription.Service chat() {
        return new AdapterDescription.Service(
                CredentialAdapters.CHAT,
                "Transport",
                1,
                List.of(
                        CredentialAdapters.READ,
                        CredentialAdapters.REGISTER,
                        CredentialAdapters.SEND),
                List.of("token"));
    }

    /**
     * Writes a record as it is, with no value, account or collision check, for a test that needs a
     * credentials file to read.
     */
    void recordOnly(Credential record) throws IOException {
        records.underRegistryLockDoing(
                () -> {
                    final List<Credential> next =
                            new ArrayList<>(
                                    CredentialRegistry.read(
                                                    context.paths().vault().credentialRegistry())
                                            .all()
                                            .stream()
                                            .filter(old -> !old.id().equals(record.id()))
                                            .toList());
                    next.add(record);
                    records.write(next);
                });
    }

    /** Asks the account first, then serializes both the record change and the vault update. */
    public Stored store(Credential given, @Nullable Object secret, boolean dryRun)
            throws IOException {
        return store(given, secret, dryRun, null);
    }

    /**
     * Stores as {@link #store(Credential, Object, boolean)} does, with a vault opener already at
     * hand, which a sign-in or an import opened before it asked.
     */
    public Stored store(
            Credential given,
            @Nullable Object secret,
            boolean dryRun,
            VaultFile.@Nullable Opener way)
            throws IOException {
        checkAdapter(given);
        CredentialWords.checkPossible(given);
        checkPackages(given, secret);
        if (given.expiredAt(Instant.now()))
            throw new CredentialRefusal("EXPIRED", given.id() + " has expired");
        // Opening comes before the registry lock, never inside it: the first opening moves old
        // entries into the records under that lock. A dry run opens without moving anything.
        final Optional<VaultFile.Opener> opener =
                given.source() != Credential.Source.VAULT
                        ? Optional.empty()
                        : way != null
                                ? Optional.of(way)
                                : dryRun ? context.openerWithoutMoving() : context.opener();
        return records.underRegistryLock(() -> storeLocked(given, secret, dryRun, opener));
    }

    private Stored storeLocked(
            Credential given,
            @Nullable Object secret,
            boolean dryRun,
            Optional<VaultFile.Opener> opened)
            throws IOException {
        final List<Credential> existing =
                CredentialRegistry.read(context.paths().vault().credentialRegistry()).all();
        checkCollision(given, existing);
        final boolean replaced =
                existing.stream().anyMatch(record -> record.id().equals(given.id()));
        final VaultFile.Opener opener;
        final VaultEntry value;
        if (given.source() == Credential.Source.VAULT) {
            if (!context.vault().exists())
                return missing(
                        given,
                        "NO_VAULT",
                        "initialize the vault first",
                        List.of("porelo", "vault", "init"));
            opener = opened.orElse(null);
            if (opener == null)
                return missing(
                        given,
                        "VAULT_LOCKED",
                        "unlock the vault first",
                        List.of("porelo", "vault", "unlock"));
            final VaultEntry held = context.vault().read(opener).get(given.vaultName());
            if (secret != null) value = CredentialSecrets.bind(given, secret);
            else if (held == null) value = null;
            else {
                // The secret held was stored for the fields the record had then; it is offered to
                // nothing under other fields, and the person is told to store it again.
                final Credential before =
                        existing.stream()
                                .filter(record -> record.id().equals(given.id()))
                                .findFirst()
                                .orElse(null);
                final Credential bound =
                        given.account() == null && before != null
                                ? given.withAccount(before.account(), before.confirmed())
                                : given;
                try {
                    value = CredentialSecrets.release(bound, held);
                } catch (CredentialRefusal ex) {
                    return missing(
                            given,
                            "MISSING_VALUE",
                            "the stored secret belongs to other fields of "
                                    + given.id()
                                    + "; supply it again on standard input",
                            CredentialWords.storeArgumentsFor(given));
                }
            }
            if (value == null)
                return missing(
                        given,
                        "MISSING_VALUE",
                        "supply the secret on standard input",
                        CredentialWords.storeArgumentsFor(given));
        } else {
            opener = null;
            if (given.source() == Credential.Source.AGENT && !holdsValue(given)) {
                final CredentialReadiness.Check agent = readiness.checkAgent(given);
                return missing(given, agent.outcome().name(), agent.detail(), List.of());
            }
            if (!holdsValue(given))
                return missing(
                        given, "MISSING_VALUE", "the named source holds no value", List.of());
            value = externalValue(given);
        }
        final Credential.Account answer = accounts.ask(given, value);
        if (answer != null
                && given.account() != null
                && !given.account().login().equalsIgnoreCase(answer.login()))
            throw new CredentialAccountDiffers(given.id(), given.account().login(), answer.login());
        final Credential record =
                given.withAccount(answer == null ? given.account() : answer, answer != null);
        checkCollision(record, existing);
        if (!dryRun) {
            final List<Credential> next =
                    new ArrayList<>(
                            existing.stream()
                                    .filter(old -> !old.id().equals(record.id()))
                                    .toList());
            next.add(record);
            if (opener != null) {
                final VaultEntry bound =
                        CredentialSecrets.bind(
                                record,
                                "parts"
                                                .equals(
                                                        Objects.requireNonNull(value)
                                                                .settings()
                                                                .get("secret_form"))
                                        ? Objects.requireNonNull(Json.parseExact(value.value()))
                                        : value.value());
                // The record is published only once the vault holds its value.
                records.bindThenRecord(opener, record.vaultName(), held -> true, bound, next);
            } else records.write(next);
        }
        return new Stored(
                record,
                replaced,
                !dryRun,
                "READY",
                null,
                answer == null ? "" : answer.login(),
                record.confirmed() ? "account confirmed" : "stored account is not confirmed",
                List.of());
    }

    private static Stored missing(
            Credential record, String outcome, String detail, List<String> command) {
        return new Stored(record, false, false, outcome, null, "", detail, command);
    }

    /**
     * Refuses a package credential no repository can be read with, before it is stored: a login
     * with a ':', a header the request's framing uses or that no request can carry, and a basic
     * password too short to be kept out of what a repository answers. Never quotes the secret.
     */
    private static void checkPackages(Credential record, @Nullable Object secret) {
        if (!org.fuin.porelo.build.api.ForgeContracts.BUILT_IN_PACKAGES.equals(
                record.instance().adapter())) return;
        final String unfit = PackagesNeed.unfit(record);
        if (unfit != null)
            throw new CredentialRefusal("INVALID", "the credential " + record.id() + " " + unfit);
        if (secret instanceof String value) {
            final String tooShort = PackagesNeed.unfitSecret(record, value);
            if (tooShort != null)
                throw new CredentialRefusal(
                        "INVALID", "the credential " + record.id() + " " + tooShort);
        }
    }

    private static void checkCollision(Credential record, List<Credential> records) {
        for (final Credential existing : records)
            if (!existing.id().equals(record.id())
                    && (record.collides(existing) || samePackagesNeed(record, existing)))
                throw new CredentialsCollide(record.id(), existing.id());
    }

    /**
     * Tells whether two package credentials answer one need whatever their login or kind: a
     * repository is read with one credential, so a second at the same address and path, of the same
     * holder and exception, can only make a need ambiguous.
     */
    private static boolean samePackagesNeed(Credential record, Credential other) {
        return org.fuin.porelo.build.api.ForgeContracts.BUILT_IN_PACKAGES.equals(
                        record.instance().adapter())
                && record.instance().adapter().equals(other.instance().adapter())
                && PackagesNeed.sameOrigin(record.instance().address(), other.instance().address())
                && packagesPath(record).equals(packagesPath(other))
                && Objects.equals(record.exception(), other.exception())
                && record.holder().equals(other.holder());
    }

    private static String packagesPath(Credential record) {
        return record.instance().path() == null
                ? ""
                : record.instance().path().replaceAll("/+$", "");
    }

    private @Nullable VaultEntry externalValue(Credential record) throws IOException {
        return switch (record.source()) {
            case FILE ->
                    new VaultEntry(
                            Files.readString(Path.of(Objects.requireNonNull(record.location()))),
                            record.kind());
            case ENVIRONMENT ->
                    new VaultEntry(
                            Objects.requireNonNull(context.environment().apply(record.location())),
                            record.kind());
            case AGENT, VAULT -> null;
        };
    }

    private @Nullable String leftInVault;

    /** Returns the reserved entry left by the last forget. */
    public @Nullable String leftInVault() {
        return leftInVault;
    }

    /** Forgets by record id and leaves its value at its source. */
    public @Nullable String forget(String id) throws IOException {
        final @Nullable String[] left = new @Nullable String[1];
        records.underRegistryLock(
                () -> {
                    left[0] = forgetLocked(id);
                    return Boolean.TRUE;
                });
        return left[0];
    }

    /** Tells whether a record has this id, as the file stands now. */
    public boolean recorded(String id) {
        return CredentialRegistry.read(context.paths().vault().credentialRegistry()).all().stream()
                .anyMatch(record -> record.id().equals(id));
    }

    private @Nullable String forgetLocked(String id) throws IOException {
        final var held =
                CredentialRegistry.read(context.paths().vault().credentialRegistry()).all();
        final var gone =
                held.stream().filter(record -> record.id().equals(id)).findFirst().orElse(null);
        if (gone == null) return null;
        records.write(held.stream().filter(record -> !record.id().equals(id)).toList());
        leftInVault = gone.source() == Credential.Source.VAULT ? gone.vaultName() : null;
        return switch (gone.source()) {
            case VAULT -> "'" + gone.id() + "' is still in the vault";
            case FILE -> gone.location() + " is untouched";
            case ENVIRONMENT -> "$" + gone.location() + " is untouched";
            case AGENT -> "the ssh-agent is untouched";
        };
    }

    /** Quotes one scalar as accepted by YAML. */
    static String quoted(String value) {
        return Json.write(value);
    }
}
