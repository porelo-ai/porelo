package org.fuin.porelo.app.account;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.vault.VaultEntry;
import org.jspecify.annotations.Nullable;

/** Says whether a credential would work where it is used, without a network call. */
public final class CredentialReadiness {
    private static final Duration WAIT = Duration.ofSeconds(10);

    private final AccountContext context;
    private final Consumer<Credential> adapter;

    /**
     * Constructor.
     *
     * @param context The machine.
     * @param adapter Checks a record against what serves it, and refuses it by name.
     */
    public CredentialReadiness(final AccountContext context, final Consumer<Credential> adapter) {
        this.context = context;
        this.adapter = adapter;
    }

    /**
     * Checks records against the installed forge adapters alone, each described once.
     *
     * @param context The machine.
     * @return The check.
     */
    public static CredentialReadiness overForges(final AccountContext context) {
        final AtomicReference<List<ForgeAdapters.Described>> rows = new AtomicReference<>();
        return new CredentialReadiness(
                context,
                record -> {
                    List<ForgeAdapters.Described> described = rows.get();
                    if (described == null) {
                        described = forges(context);
                        rows.set(described);
                    }
                    CredentialAdapters.require(described, record);
                });
    }

    /** Describes every installed forge adapter once. */
    static List<ForgeAdapters.Described> forges(final AccountContext context) {
        return ForgeAdapters.of(context).described(context.limits().machines(WAIT));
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
            return CredentialWords.argumentsOf(storeCommand);
        }

        /** Names the standard input expected by a store command. */
        public String storeStdin() {
            return credential == null ? "" : CredentialWords.stdinFor(credential, storeArguments());
        }
    }

    /**
     * Says what declaring this would do, and writes nothing: every refusal a real declaration gives
     * - an unknown adapter, a kind that cannot open that destination, a public key, a value that is
     * not there, a shut vault - asked before the record exists.
     */
    public Check wouldDeclare(Credential credential) {
        try {
            adapter.accept(credential);
            CredentialWords.checkPossible(credential);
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

    /**
     * Says whether a declared record would work for an address, without a network call.
     *
     * @param record The record a need picked.
     * @param url The address it is used for.
     * @return The outcome.
     */
    public Check checkRecorded(Credential record, String url) {
        return checkDeclared(record, url, true);
    }

    private Check checkDeclared(Credential record, String url, boolean moving) {
        try {
            adapter.accept(record);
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
                    CredentialWords.storeCommandFor(record),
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
                    CredentialWords.storeCommandFor(record),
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
                    CredentialWords.storeCommandFor(record),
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

    /** Says whether the person's own ssh-agent answers and offers a key. */
    public Check checkAgent(Credential credential) {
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

    /**
     * Checks presence without giving out a value.
     *
     * @param record The record.
     * @param reading What the vault holds, read once for every record of one answer.
     * @return Whether its value is there.
     */
    public boolean holdsValue(Credential record, VaultReading reading) {
        return switch (record.source()) {
            case VAULT -> reading.holds(record.vaultName());
            case FILE -> Files.isReadable(Path.of(Objects.requireNonNull(record.location())));
            case ENVIRONMENT -> context.environment().apply(record.location()) != null;
            case AGENT -> checkAgent(record).outcome() == Outcome.READY;
        };
    }
}
