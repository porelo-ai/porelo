package org.fuin.porelo.app.model;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.fuin.porelo.app.base.CredentialAdapters;
import org.fuin.porelo.app.base.CredentialSecrets;
import org.fuin.porelo.app.base.ForgeAdapters;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialAccountDiffers;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.credential.CredentialRegistry;
import org.fuin.porelo.core.credential.CredentialsCollide;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.wire.Directories;
import org.fuin.porelo.wire.Json;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.jspecify.annotations.Nullable;

/** Checks and records a credential, with its secret bound before any reader receives it. */
public final class CredentialDeclarations {
    private final PoreloContext context;
    private final AccountProbe accounts;
    private @Nullable List<ForgeAdapters.Described> described;
    private static final ConcurrentHashMap<Path, ReentrantLock> LOCKS = new ConcurrentHashMap<>();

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

    /** Uses the installed adapter or SSH identity question. */
    public CredentialDeclarations(PoreloContext context) {
        this.context = context;
        this.accounts =
                new AccountProbe() {
                    @Override
                    public Credential.@Nullable Account ask(
                            Credential credential, @Nullable VaultEntry value) {
                        return account(credential, value, null);
                    }

                    @Override
                    public Credential.@Nullable Account ask(
                            Credential credential, @Nullable VaultEntry value, String user) {
                        return account(credential, value, user);
                    }
                };
    }

    /** Uses an injected account question for a local test. */
    public CredentialDeclarations(PoreloContext context, AccountProbe accounts) {
        this.context = context;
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

    /** A point in a write of a credential's secret and its record, where a test makes one fail. */
    enum Step {
        /** Inside the vault update, the vault read and not yet written. */
        VAULT_HELD,
        /** The vault update returned and the registry is not yet written. */
        VAULT_WRITTEN
    }

    /** Runs at each {@link Step}; nothing outside a test. */
    private Consumer<Step> steps = step -> {};

    /**
     * Runs something at each step of a write of a secret and its record, for a test that fails the
     * vault or the registry at a step.
     *
     * @param hook What runs at a step.
     * @return This.
     */
    CredentialDeclarations steppingThrough(final Consumer<Step> hook) {
        this.steps = hook;
        return this;
    }

    /** Runs what a test put at a step. */
    void step(final Step step) {
        steps.accept(step);
    }

    /** Why a credential is ready or refused. */
    public enum Outcome {
        READY,
        NO_CREDENTIAL,
        VAULT_LOCKED,
        MISSING_VALUE,
        EXPIRED,
        NO_VAULT,
        KEY_REFUSED,
        NOT_NEEDED,
        FIELDS_CHANGED
    }

    /** A local availability check and its remedy. */
    public record Check(
            Outcome outcome, @Nullable Credential credential, String storeCommand, String detail) {
        /** Returns arguments without shell splitting at the caller. */
        public List<String> storeArguments() {
            return argumentsOf(storeCommand);
        }

        /** Names the standard input expected by a store command. */
        public String storeStdin() {
            return credential == null ? "" : stdinFor(credential, storeArguments());
        }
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
            List<String> storeCommand) {
        /** Returns the agreed daemon response. */
        public Map<String, Object> asMap(CredentialDeclarations declarations) {
            final Map<String, Object> result = new LinkedHashMap<>();
            result.put("record", declarations.asMap(record));
            result.put("storeCommand", storeCommand);
            result.put("storeStdin", stdinFor(record, storeCommand));
            result.put("replaced", replaced);
            result.put("recorded", recorded);
            result.put("outcome", outcome);
            if (collidesWith != null) result.put("collidesWith", collidesWith);
            result.put("identity", identity);
            result.put("detail", detail);
            return result;
        }
    }

    /**
     * Names what a store command expects on standard input, in words; empty when it expects none.
     */
    public static String stdinFor(Credential record, List<String> storeCommand) {
        return storeCommand.isEmpty() || storeCommand.contains("--from-file")
                ? ""
                : "ssh-key".equals(record.kind()) ? "the private key file" : "the secret alone";
    }

    /** Why an https address holding an '@' finds no vault entry by name, and what reaches it. */
    static final String NO_IMPLIED_TOKEN =
            "an https address holding an '@' takes no implied token: drop the user part from the"
                    + " address, or declare a credential for it";

    /**
     * Says what declaring this would do, and writes nothing: every refusal a real declaration gives
     * - an unknown adapter, a kind that cannot open that destination, a public key, a value that is
     * not there, a shut vault - asked before the record exists.
     */
    public Check wouldDeclare(Credential credential) {
        try {
            checkAdapter(credential);
            checkPossible(credential);
        } catch (CredentialException ex) {
            return new Check(Outcome.NO_CREDENTIAL, null, "", String.valueOf(ex.getMessage()));
        }
        if (credential.source() == Credential.Source.VAULT && !context.vault().exists()) {
            return new Check(
                    Outcome.NO_VAULT,
                    credential,
                    "porelo vault init",
                    "this account has no vault yet, so there is nowhere to put '"
                            + credential.id()
                            + "'");
        }
        // A dry run opens the vault without what a first opening does.
        return checkDeclared(credential, credential.prefix(), false);
    }

    private Check checkDeclared(Credential record) {
        return checkDeclared(record, record.prefix(), true);
    }

    /**
     * Says whether a declared record would work for an address, without a network call.
     *
     * @param record The record a need picked.
     * @param url The address it is used for.
     * @return The outcome.
     */
    public Check checkRecorded(Credential record, String url) {
        return checkDeclared(record, url);
    }

    /**
     * Checks a record against what serves it: an installed adapter's describe, or, for a model
     * call, the provider's own file, which plays the adapter and takes its three kinds.
     */
    private void checkAdapter(Credential record) {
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

    private Check checkDeclared(Credential record, String url) {
        return checkDeclared(record, url, true);
    }

    private Check checkDeclared(Credential record, String url, boolean moving) {
        try {
            checkAdapter(record);
        } catch (CredentialRefusal ex) {
            // Refused at this record's use: the others are read as they were.
            return new Check(
                    Outcome.NO_CREDENTIAL,
                    record,
                    "",
                    "'" + record.id() + "' is refused: " + ex.getMessage());
        }
        if (record.expiredAt(Instant.now())) {
            return new Check(
                    Outcome.EXPIRED,
                    record,
                    storeCommandFor(record),
                    "'"
                            + record.id()
                            + "' expired at "
                            + record.expires()
                            + " and nothing here can renew it without you; replace the value at its"
                            + " declared source"
                            + (record.location() == null ? "" : " " + record.location())
                            + " and update the declaration's expiration");
        }
        return switch (record.source()) {
            case AGENT -> checkAgent(record);
            case FILE ->
                    Files.isReadable(Path.of(Objects.requireNonNull(record.location())))
                            ? ready(
                                    record,
                                    record.location()
                                            + " is what reaches "
                                            + url
                                            + " - this machine does not protect it")
                            : new Check(
                                    Outcome.MISSING_VALUE,
                                    record,
                                    "",
                                    record.location()
                                            + " is declared for "
                                            + url
                                            + " and cannot be read; restore the file and make it"
                                            + " readable by this account, then retry");
            case ENVIRONMENT ->
                    context.environment().apply(Objects.requireNonNull(record.location())) != null
                            ? ready(
                                    record,
                                    "$"
                                            + record.location()
                                            + " is what reaches "
                                            + url
                                            + " - this machine does not protect it")
                            : new Check(
                                    Outcome.MISSING_VALUE,
                                    record,
                                    "",
                                    "$"
                                            + record.location()
                                            + " is declared for "
                                            + url
                                            + " and is not set; set it in the environment of the"
                                            + " process running Porelo, then retry");
            case VAULT -> checkVault(record, url, moving);
        };
    }

    private Check ready(Credential record, String detail) {
        return new Check(Outcome.READY, record, "", detail);
    }

    private Check checkVault(Credential record, String url, boolean moving) {
        if (!context.vault().exists()) {
            // No vault at all, which sends a person to 'vault init' rather than to store a secret.
            return new Check(
                    Outcome.NO_VAULT,
                    record,
                    "porelo vault init",
                    "this account has no vault yet, so there is nowhere to put '"
                            + record.id()
                            + "'");
        }
        final var opener = moving ? context.opener() : context.openerWithoutMoving();
        if (opener.isEmpty()) {
            return locked(
                    record,
                    "'"
                            + record.id()
                            + "' is declared for "
                            + url
                            + " and this account's vault is shut or unreadable");
        }
        final VaultEntry entry = context.vault().read(opener.get()).get(record.vaultName());
        if (entry == null) {
            return new Check(
                    Outcome.MISSING_VALUE,
                    record,
                    storeCommandFor(record),
                    "'"
                            + record.id()
                            + "' is declared for "
                            + url
                            + " and the vault has no such entry");
        }
        try {
            CredentialSecrets.release(record, entry);
        } catch (CredentialRefusal ex) {
            return new Check(
                    Outcome.FIELDS_CHANGED,
                    record,
                    storeCommandFor(record),
                    String.valueOf(ex.getMessage()));
        }
        return ready(
                record,
                "'"
                        + record.id()
                        + "' in the vault reaches "
                        + url
                        + (record.confirmed()
                                ? " (account confirmed)"
                                : " (account not confirmed)"));
    }

    private Check locked(@Nullable Credential credential, String detail) {
        if (context.vault().isHostVault()) {
            return new Check(
                    Outcome.VAULT_LOCKED,
                    credential,
                    "",
                    detail
                            + "; on your client computer, run 'porelo host unlock <host>"
                            + " --host-key <verified-fingerprint> --login <account>', then retry");
        }
        if (!context.vault().hasPassphrase()) {
            return new Check(
                    Outcome.VAULT_LOCKED,
                    credential,
                    "",
                    detail + "; unlock it with an enrolled device, then retry");
        }
        return new Check(
                Outcome.VAULT_LOCKED,
                credential,
                "porelo vault unlock",
                detail + "; unlock it and check again before replacing any credential");
    }

    private Check checkAgent(Credential credential) {
        final String socket = context.environment().apply("SSH_AUTH_SOCK");
        if (socket == null || socket.isBlank()) {
            return new Check(
                    Outcome.MISSING_VALUE,
                    credential,
                    "",
                    "no SSH agent is available to this process; start or reconnect your agent,"
                            + " set SSH_AUTH_SOCK for Porelo, then retry");
        }
        final org.fuin.porelo.core.process.CommandResult identities;
        try {
            identities =
                    context.runner()
                            .run(
                                    org.fuin.porelo.core.process.Command.of("ssh-add", "-l")
                                            .withEnvironment(Map.of("SSH_AUTH_SOCK", socket)));
        } catch (org.fuin.porelo.core.process.CommandException ex) {
            return new Check(
                    Outcome.KEY_REFUSED,
                    credential,
                    "ssh-add -l",
                    "the SSH agent's identities could not be checked; check that ssh-add is"
                            + " installed and SSH_AUTH_SOCK reaches your agent, then retry");
        }
        return switch (identities.exitCode()) {
            case 0 ->
                    ready(credential, "your own ssh-agent offers keys for " + credential.prefix());
            case 1 ->
                    new Check(
                            Outcome.MISSING_VALUE,
                            credential,
                            "",
                            "the SSH agent offers no keys; it may be empty or locked. Unlock it or add"
                                    + " the required private key with 'ssh-add <private-key-file>', then retry");
            default ->
                    new Check(
                            Outcome.KEY_REFUSED,
                            credential,
                            "ssh-add -l",
                            "the SSH agent could not answer the identity check; check SSH_AUTH_SOCK and"
                                    + " reconnect your agent, then retry");
        };
    }

    /** Validates source and transport combinations independent of installed adapters. */
    public static void checkPossible(Credential record) {
        if (record.source() == Credential.Source.AGENT && !"ssh-key".equals(record.kind()))
            throw new CredentialRefusal("KIND_REFUSED", "an SSH agent supplies an ssh-key");
        if (record.source() == Credential.Source.FILE
                && Objects.requireNonNull(record.location()).endsWith(".pub"))
            throw new CredentialRefusal(
                    "KEY_REFUSED", "a public key cannot sign; name its private half");
        if (record.instance().adapter().equals("git")) {
            final boolean ssh = record.instance().address().startsWith("ssh://");
            if (ssh != "ssh-key".equals(record.kind()))
                throw new CredentialRefusal(
                        "KIND_REFUSED",
                        "git over SSH needs ssh-key; HTTPS needs a token or basic credential");
        }
    }

    /** Ids always come from the person; a missing id is refused by the record constructor. */
    public static Credential named(Credential record) {
        return record;
    }

    /**
     * Writes a record as it is, with no value, account or collision check, for a test that needs a
     * credentials file to read.
     */
    void recordOnly(Credential record) throws IOException {
        underRegistryLockDoing(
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
                    write(next);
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
        checkPossible(given);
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
        return underRegistryLock(() -> storeLocked(given, secret, dryRun, opener));
    }

    /** Something that runs under the registry's locks and may fail on a file. */
    @FunctionalInterface
    public interface Locked<T> {
        /** Runs it. */
        T run() throws IOException;
    }

    /** Something that runs under the registry's locks, answering nothing. */
    @FunctionalInterface
    interface Doing {
        /** Runs it. */
        void run() throws IOException;
    }

    /** Runs a change that answers nothing, as {@link #underRegistryLock}. */
    void underRegistryLockDoing(Doing body) throws IOException {
        underRegistryLock(
                () -> {
                    body.run();
                    return Boolean.TRUE;
                });
    }

    /**
     * Runs a change of the records and of the vault under the registry's lock, for this process's
     * threads and, through a file beside the registry, for every other process.
     */
    public <T> T underRegistryLock(Locked<T> body) throws IOException {
        final Path file = context.paths().vault().credentialRegistry().toAbsolutePath();
        final ReentrantLock lock = LOCKS.computeIfAbsent(file, any -> new ReentrantLock());
        if (lock.isHeldByCurrentThread()) {
            // A file lock does not nest.
            return body.run();
        }
        lock.lock();
        try {
            Directories.create(file.getParent());
            try (FileChannel channel =
                            FileChannel.open(
                                    file.resolveSibling(file.getFileName() + ".lock"),
                                    StandardOpenOption.CREATE,
                                    StandardOpenOption.WRITE);
                    var ignored = channel.lock()) {
                return body.run();
            }
        } finally {
            lock.unlock();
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
        if (record.confirmed() || UNANSWERED.contains(record.id() + "@" + registryFile())) {
            return record;
        }
        final Credential.Account answer = asked(record, value, user);
        if (answer == null) {
            UNANSWERED.add(record.id() + "@" + registryFile());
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
        underRegistryLockDoing(
                () -> {
                    final List<Credential> now = CredentialRegistry.read(registryFile()).all();
                    // Nothing is done when the record or its secret is no longer what was asked.
                    if (!now.contains(record)) return;
                    final List<Credential> next = new ArrayList<>();
                    for (final Credential each : now) {
                        next.add(each.id().equals(record.id()) ? confirmed : each);
                    }
                    if (bindThenRecord(
                            opener.get(),
                            record.vaultName(),
                            value::equals,
                            CredentialSecrets.bind(confirmed, secretOf(value)),
                            next)) result[0] = confirmed;
                });
        return result[0];
    }

    /**
     * Binds a secret in the vault, then writes the records that describe it, so that a record never
     * describes a secret the vault did not get.
     *
     * <p>The caller holds the registry lock; the vault update runs under the vault's own lock and
     * the registry write after it returns, so the two are two writes with a gap between them. A
     * vault update that fails leaves the records as they were. A registry write that fails puts
     * back, in a second vault update, the entry the first one replaced, or removes the one it
     * added, but only while the entry there is still the one this call wrote: one another writer
     * changed meanwhile is left, and the failure says so. A crash in the gap leaves the new secret
     * beside the old record, which withholds it until it is stored again.
     *
     * @param opener What opens the vault.
     * @param name The vault entry's name.
     * @param still Whether the entry held is still the one this write replaces; when it is not,
     *     nothing is written.
     * @param entry The entry to bind.
     * @param next The records to write once the vault holds the entry.
     * @return Whether the entry was bound and the records written.
     * @throws IOException When the registry cannot be written, with a failed restore added to it.
     */
    boolean bindThenRecord(
            final VaultFile.Opener opener,
            final String name,
            final Predicate<@Nullable VaultEntry> still,
            final VaultEntry entry,
            final List<Credential> next)
            throws IOException {
        // Taken inside the update, so it is what this write replaced, not what an earlier read saw.
        final AtomicReference<VaultEntry> kept = new AtomicReference<>();
        final AtomicBoolean bound = new AtomicBoolean();
        context.vault()
                .update(
                        opener,
                        entries -> {
                            step(Step.VAULT_HELD);
                            final VaultEntry held = entries.get(name);
                            if (!still.test(held)) return entries;
                            kept.set(held);
                            entries.put(name, entry);
                            bound.set(true);
                            return entries;
                        });
        if (!bound.get()) return false;
        step(Step.VAULT_WRITTEN);
        try {
            write(next);
        } catch (IOException | RuntimeException ex) {
            restore(opener, name, entry, kept.get(), ex);
            throw ex;
        }
        return true;
    }

    /**
     * Puts back the entry a write replaced, or removes the one it added, while the entry there is
     * still the one it wrote, and leaves one already as it was before the write; adds to the
     * failure a restore that fails or an entry left as another writer changed it.
     */
    private void restore(
            final VaultFile.Opener opener,
            final String name,
            final VaultEntry written,
            final @Nullable VaultEntry kept,
            final Exception failure) {
        final AtomicBoolean left = new AtomicBoolean();
        try {
            context.vault()
                    .update(
                            opener,
                            entries -> {
                                final VaultEntry there = entries.get(name);
                                // Already as it was before this write: nothing to put back.
                                if (kept == null
                                        ? there == null
                                        : there != null && there.sameAs(kept)) return entries;
                                if (there == null || !there.sameAs(written)) {
                                    left.set(true);
                                } else if (kept == null) {
                                    entries.remove(name);
                                } else {
                                    entries.put(name, kept);
                                }
                                return entries;
                            });
        } catch (RuntimeException failed) {
            failure.addSuppressed(failed);
            return;
        }
        if (left.get())
            failure.addSuppressed(
                    new CredentialException(
                            "the vault entry '"
                                    + name
                                    + "' changed after this write and is left as it is"));
    }

    /** The secret a bound entry holds, in the form it was bound in. */
    static Object secretOf(VaultEntry held) {
        return "parts".equals(held.settings().get("secret_form"))
                ? Objects.requireNonNull(Json.parseExact(held.value()))
                : held.value();
    }

    private Path registryFile() {
        return context.paths().vault().credentialRegistry().toAbsolutePath();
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
                            storeArgumentsFor(given));
                }
            }
            if (value == null)
                return missing(
                        given,
                        "MISSING_VALUE",
                        "supply the secret on standard input",
                        storeArgumentsFor(given));
        } else {
            opener = null;
            if (given.source() == Credential.Source.AGENT && !holdsValue(given)) {
                final Check agent = checkAgent(given);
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
                bindThenRecord(opener, record.vaultName(), held -> true, bound, next);
            } else write(next);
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

    private Credential.@Nullable Account account(
            Credential record, @Nullable VaultEntry value, @Nullable String user) {
        if ("ssh-key".equals(record.kind())) {
            // A proposed vault key is lent from memory before either file is changed.
            // A key at a forge adapter's web address is asked at that instance's ssh host. Porelo's
            // own git names no user once the record is made: declaring would ask a plain host as
            // 'git', a user it may not have, and its refusal would say nothing of the key. A use
            // knows its user, and asks as it.
            if (user == null && "git".equals(record.instance().adapter())) return null;
            final ForgeIdentity.Answer answer =
                    ForgeIdentity.ask(
                            context,
                            asUser(sshAddress(record), user),
                            "credential-account",
                            record,
                            value);
            if (answer == null) return null;
            if (answer.refused())
                throw new CredentialRefusal("KEY_REFUSED", "the host refused the credential");
            final java.util.regex.Matcher login =
                    java.util.regex.Pattern.compile("Hi ([^!]+)!").matcher(answer.said());
            return login.find() ? new Credential.Account(null, login.group(1)) : null;
        }
        if (!"token".equals(record.kind()) || value == null) return null;
        final var description = require(record);
        if (!description.serves("review", "account")) return null;
        try {
            return accountFrom(
                    () ->
                            ReviewAdapter.asking(
                                    context,
                                    record.instance().adapter(),
                                    reader ->
                                            reader.account(
                                                    new ForgeAccess(
                                                            record.instance().address(),
                                                            CredentialSecrets.token(value)))));
        } catch (org.fuin.porelo.build.api.BuildReaderException
                | org.fuin.porelo.build.api.LendingRefused ex) {
            // The reader could not be started: nothing was asked of the instance.
            return null;
        }
    }

    /**
     * Reads the instance's answer to the account question.
     *
     * @param asking The call to the instance.
     * @return The account, or {@code null} when the instance cannot be asked now: it is not
     *     reachable, limits the asking, or its reader cannot be run.
     * @throws CredentialRefusal {@code KEY_REFUSED} when the instance refused the token; it is
     *     never stored as one whose account is merely not confirmed.
     */
    static Credential.@Nullable Account accountFrom(
            Supplier<org.fuin.porelo.build.api.ReviewAccount> asking) {
        try {
            final var found = asking.get();
            return new Credential.Account(found.id(), found.login());
        } catch (org.fuin.porelo.build.api.ForgeReviewRefused ex) {
            if (ex.reason()
                    == org.fuin.porelo.build.api.ForgeReviewRefused.Reason.CREDENTIAL_REFUSED)
                throw new CredentialRefusal("KEY_REFUSED", "the instance refused the token");
            return null;
        } catch (org.fuin.porelo.build.api.BuildReaderException
                | org.fuin.porelo.build.api.LendingRefused ex) {
            return null;
        }
    }

    /** Puts the user a use connects as into an ssh address that names none. */
    private static String asUser(String address, @Nullable String user) {
        return user == null || !address.startsWith("ssh://")
                ? address
                : "ssh://" + user + "@" + address.substring("ssh://".length());
    }

    /** Returns where an ssh key of this record is offered: the instance's ssh host. */
    static String sshAddress(Credential record) {
        final String address = record.instance().address();
        if (address.startsWith("ssh://")) return record.prefix();
        final String authority = java.net.URI.create(address).getHost();
        return "ssh://" + authority + "/";
    }

    /** Returns the shell command whose standard input is the secret alone. */
    public static String storeCommandFor(Credential record) {
        return storeCommandFor(record, null);
    }

    /**
     * Returns the store command, reading the secret from a file on this machine when one is given.
     */
    public static String storeCommandFor(Credential record, @Nullable String fromFile) {
        return storeArgumentsFor(record, fromFile).stream()
                .map(CredentialDeclarations::shell)
                .collect(java.util.stream.Collectors.joining(" "));
    }

    /** Returns a store command as arguments; it never includes a secret. */
    public static List<String> storeArgumentsFor(Credential record) {
        return storeArgumentsFor(record, null);
    }

    /** Returns a store command as arguments, reading a file on that machine when one is given. */
    public static List<String> storeArgumentsFor(Credential record, @Nullable String fromFile) {
        final List<String> args =
                new ArrayList<>(
                        List.of(
                                "porelo",
                                "credentials",
                                "declare",
                                "--id",
                                record.id(),
                                "--instance",
                                record.instance().adapter() + "@" + record.prefix(),
                                "--holder",
                                record.holder().kind()
                                        + (record.holder().identity() == null
                                                ? ""
                                                : ":" + record.holder().identity()),
                                "--kind",
                                record.kind()));
        if (record.exception() != null)
            args.addAll(
                    List.of(
                            "--service",
                            record.exception().service()
                                    + (record.exception().functions().isEmpty()
                                            ? ""
                                            : ":"
                                                    + String.join(
                                                            ",", record.exception().functions()))));
        if (record.account() != null) args.addAll(List.of("--account", record.account().login()));
        record.parameters().entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(
                        entry ->
                                args.addAll(
                                        List.of(
                                                "--parameter",
                                                entry.getKey() + "=" + entry.getValue())));
        if (record.expires() != null) args.addAll(List.of("--expires", record.expires()));
        if (record.source() != Credential.Source.VAULT)
            args.addAll(
                    List.of("--source", record.source().name().toLowerCase(java.util.Locale.ROOT)));
        if (record.location() != null) args.addAll(List.of("--location", record.location()));
        if (fromFile != null && !fromFile.isBlank()) args.addAll(List.of("--from-file", fromFile));
        args.add("--json");
        return List.copyOf(args);
    }

    private static String shell(String value) {
        return value.matches("[a-zA-Z0-9_@:/.,=-]+")
                ? value
                : "'" + value.replace("'", "'\"'\"'") + "'";
    }

    /** Parses the shell quoting used only by the generated command. */
    public static List<String> argumentsOf(String command) {
        final List<String> result = new ArrayList<>();
        final StringBuilder word = new StringBuilder();
        char quote = 0;
        for (int i = 0; i < command.length(); i++) {
            final char c = command.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
                else word.append(c);
            } else if (c == '\'' || c == '"') quote = c;
            else if (c == '<') break;
            else if (Character.isWhitespace(c)) {
                if (!word.isEmpty()) {
                    result.add(word.toString());
                    word.setLength(0);
                }
            } else word.append(c);
        }
        if (!word.isEmpty()) result.add(word.toString());
        return List.copyOf(result);
    }

    private @Nullable String leftInVault;

    /** Returns the reserved entry left by the last forget. */
    public @Nullable String leftInVault() {
        return leftInVault;
    }

    /** Forgets by record id and leaves its value at its source. */
    public @Nullable String forget(String id) throws IOException {
        final @Nullable String[] left = new @Nullable String[1];
        underRegistryLock(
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
        final var records =
                CredentialRegistry.read(context.paths().vault().credentialRegistry()).all();
        final var gone =
                records.stream().filter(record -> record.id().equals(id)).findFirst().orElse(null);
        if (gone == null) return null;
        write(records.stream().filter(record -> !record.id().equals(id)).toList());
        leftInVault = gone.source() == Credential.Source.VAULT ? gone.vaultName() : null;
        return switch (gone.source()) {
            case VAULT -> "'" + gone.id() + "' is still in the vault";
            case FILE -> gone.location() + " is untouched";
            case ENVIRONMENT -> "$" + gone.location() + " is untouched";
            case AGENT -> "the ssh-agent is untouched";
        };
    }

    void write(List<Credential> records) throws IOException {
        final Path file = context.paths().vault().credentialRegistry();
        Directories.create(file.getParent());
        final Path pending = Files.createTempFile(file.getParent(), "credentials-", ".pending");
        try {
            // JSON is a YAML subset and gives every scalar one escaping and canonical
            // representation.
            Files.writeString(
                    pending,
                    Json.write(
                                    Map.of(
                                            "credentials",
                                            records.stream().map(Credential::asMap).toList()))
                            + "\n");
            Files.move(
                    pending,
                    file,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(pending);
        }
    }

    /** Quotes one scalar as accepted by YAML. */
    static String quoted(String value) {
        return Json.write(value);
    }

    /** Returns every record with its local availability, for the agreed wire shape. */
    public List<Map<String, Object>> asMaps() {
        return context.credentialRegistry().all().stream().map(this::asMap).toList();
    }

    /** Returns one record without carried values or its secret. */
    public Map<String, Object> asMap(Credential record) {
        final Map<String, Object> map = new LinkedHashMap<>(record.asMap());
        map.put("carried", record.carried().keySet().stream().sorted().toList());
        map.put("protected", record.protectedHere());
        map.put("present", holdsValue(record));
        return map;
    }

    /** Checks presence without giving out a value. */
    public boolean holdsValue(Credential record) {
        return switch (record.source()) {
            case VAULT ->
                    context.opener()
                            .map(open -> context.vault().read(open).containsKey(record.vaultName()))
                            .orElse(false);
            case FILE -> Files.isReadable(Path.of(Objects.requireNonNull(record.location())));
            case ENVIRONMENT -> context.environment().apply(record.location()) != null;
            case AGENT -> checkAgent(record).outcome() == Outcome.READY;
        };
    }
}
