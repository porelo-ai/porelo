package org.fuin.porelo.daemon;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.fuin.porelo.app.account.CredentialWords;
import org.fuin.porelo.app.account.VaultReading;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.app.model.CredentialLifetime;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.project.Clearing;
import org.fuin.porelo.app.project.VaultClearing;
import org.fuin.porelo.app.vault.AuthorizationsNeeded;
import org.fuin.porelo.app.vault.CredentialChange;
import org.fuin.porelo.app.vault.CredentialDeclaring;
import org.fuin.porelo.app.vault.CredentialImport;
import org.fuin.porelo.app.vault.CredentialNeeds;
import org.fuin.porelo.app.vault.HostVaultSharing;
import org.fuin.porelo.app.vault.Keyslots;
import org.fuin.porelo.app.vault.SshKeys;
import org.fuin.porelo.app.vault.VaultAuthorizing;
import org.fuin.porelo.app.vault.VaultForgetting;
import org.fuin.porelo.contracts.daemon.common.Authorization;
import org.fuin.porelo.contracts.daemon.common.Failed;
import org.fuin.porelo.contracts.daemon.common.NoSuchDestination;
import org.fuin.porelo.contracts.daemon.vault.AuthorizationsAnswer;
import org.fuin.porelo.contracts.daemon.vault.AuthorizationsRequest;
import org.fuin.porelo.contracts.daemon.vault.AuthorizeAnswer;
import org.fuin.porelo.contracts.daemon.vault.AuthorizeRequest;
import org.fuin.porelo.contracts.daemon.vault.Credential;
import org.fuin.porelo.contracts.daemon.vault.CredentialAccount;
import org.fuin.porelo.contracts.daemon.vault.CredentialCheckAnswer;
import org.fuin.porelo.contracts.daemon.vault.CredentialCheckRequest;
import org.fuin.porelo.contracts.daemon.vault.CredentialDeclareAnswer;
import org.fuin.porelo.contracts.daemon.vault.CredentialDeclareRequest;
import org.fuin.porelo.contracts.daemon.vault.CredentialForgetAnswer;
import org.fuin.porelo.contracts.daemon.vault.CredentialForgetRequest;
import org.fuin.porelo.contracts.daemon.vault.CredentialReceiverAnswer;
import org.fuin.porelo.contracts.daemon.vault.CredentialReceiverRequest;
import org.fuin.porelo.contracts.daemon.vault.CredentialRecord;
import org.fuin.porelo.contracts.daemon.vault.CredentialRefused;
import org.fuin.porelo.contracts.daemon.vault.CredentialRemoveAnswer;
import org.fuin.porelo.contracts.daemon.vault.CredentialRemoveRequest;
import org.fuin.porelo.contracts.daemon.vault.CredentialReplaceAnswer;
import org.fuin.porelo.contracts.daemon.vault.CredentialReplaceRequest;
import org.fuin.porelo.contracts.daemon.vault.CredentialsAnswer;
import org.fuin.porelo.contracts.daemon.vault.CredentialsRequest;
import org.fuin.porelo.contracts.daemon.vault.DestinationAnswer;
import org.fuin.porelo.contracts.daemon.vault.DestinationRefused;
import org.fuin.porelo.contracts.daemon.vault.DestinationRequest;
import org.fuin.porelo.contracts.daemon.vault.DestinationsAnswer;
import org.fuin.porelo.contracts.daemon.vault.DestinationsRequest;
import org.fuin.porelo.contracts.daemon.vault.EnrollDeviceAnswer;
import org.fuin.porelo.contracts.daemon.vault.EnrollDeviceRequest;
import org.fuin.porelo.contracts.daemon.vault.ForgetHostVaultShareAnswer;
import org.fuin.porelo.contracts.daemon.vault.ForgetHostVaultShareRequest;
import org.fuin.porelo.contracts.daemon.vault.HostIdentitiesAnswer;
import org.fuin.porelo.contracts.daemon.vault.HostIdentitiesRequest;
import org.fuin.porelo.contracts.daemon.vault.HostIdentityKeepAnswer;
import org.fuin.porelo.contracts.daemon.vault.HostIdentityKeepRequest;
import org.fuin.porelo.contracts.daemon.vault.HostIdentityPublicAnswer;
import org.fuin.porelo.contracts.daemon.vault.HostIdentityPublicRequest;
import org.fuin.porelo.contracts.daemon.vault.HostIdentityReadAnswer;
import org.fuin.porelo.contracts.daemon.vault.HostIdentityReadRequest;
import org.fuin.porelo.contracts.daemon.vault.HostVaultShareAnswer;
import org.fuin.porelo.contracts.daemon.vault.HostVaultShareRequest;
import org.fuin.porelo.contracts.daemon.vault.ImportCredentialAnswer;
import org.fuin.porelo.contracts.daemon.vault.ImportCredentialRequest;
import org.fuin.porelo.contracts.daemon.vault.ImportableCredential;
import org.fuin.porelo.contracts.daemon.vault.ImportableCredentialsAnswer;
import org.fuin.porelo.contracts.daemon.vault.ImportableCredentialsRequest;
import org.fuin.porelo.contracts.daemon.vault.KeepHostVaultShareAnswer;
import org.fuin.porelo.contracts.daemon.vault.KeepHostVaultShareRequest;
import org.fuin.porelo.contracts.daemon.vault.KeyslotsAnswer;
import org.fuin.porelo.contracts.daemon.vault.KeyslotsRequest;
import org.fuin.porelo.contracts.daemon.vault.LockAnswer;
import org.fuin.porelo.contracts.daemon.vault.LockRequest;
import org.fuin.porelo.contracts.daemon.vault.NotAHostVault;
import org.fuin.porelo.contracts.daemon.vault.Operation;
import org.fuin.porelo.contracts.daemon.vault.OtherVaultKey;
import org.fuin.porelo.contracts.daemon.vault.ReadHostVaultShareAnswer;
import org.fuin.porelo.contracts.daemon.vault.ReadHostVaultShareRequest;
import org.fuin.porelo.contracts.daemon.vault.ReceiveCredentialAnswer;
import org.fuin.porelo.contracts.daemon.vault.ReceiveCredentialRequest;
import org.fuin.porelo.contracts.daemon.vault.RemoveDestinationAnswer;
import org.fuin.porelo.contracts.daemon.vault.RemoveDestinationRequest;
import org.fuin.porelo.contracts.daemon.vault.RevokeKeyslotAnswer;
import org.fuin.porelo.contracts.daemon.vault.RevokeKeyslotRequest;
import org.fuin.porelo.contracts.daemon.vault.SealCredentialAnswer;
import org.fuin.porelo.contracts.daemon.vault.SealCredentialRequest;
import org.fuin.porelo.contracts.daemon.vault.SshKeysAnswer;
import org.fuin.porelo.contracts.daemon.vault.SshKeysRequest;
import org.fuin.porelo.contracts.daemon.vault.UnlockWithShareAnswer;
import org.fuin.porelo.contracts.daemon.vault.UnlockWithShareRequest;
import org.fuin.porelo.contracts.daemon.vault.VaultClearAnswer;
import org.fuin.porelo.contracts.daemon.vault.VaultClearRequest;
import org.fuin.porelo.contracts.daemon.vault.VaultRoutes;
import org.fuin.porelo.contracts.daemon.vault.VaultServer;
import org.fuin.porelo.contracts.daemon.vault.WriteDestinationAnswer;
import org.fuin.porelo.contracts.daemon.vault.WriteDestinationRequest;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.Answers;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.runtime.ContainerSummary;
import org.fuin.porelo.vault.KernelKeyring;
import org.fuin.porelo.vault.NotAHostVaultException;
import org.fuin.porelo.vault.OtherVaultKeyException;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultException;
import org.fuin.porelo.vault.oauth.DeviceGrant;
import org.fuin.porelo.vault.oauth.Grants;
import org.fuin.porelo.vault.oauth.TokenPurchase;
import org.jspecify.annotations.Nullable;

/**
 * Serves the contract of the vault, its credentials, grants and destinations.
 *
 * <p>No secret stands in an error, a log line or an answer, but for the calls whose answer it is: a
 * share read back by the daemon's owner and a host's identity read by the person.
 */
final class VaultMethods implements VaultServer {

    private static final String OTHER_VAULT =
            "porelod owns a different vault; run it with the same PORELO_VAULT setting";

    private final PoreloContext context;

    private final TaskInventory inventory;

    /**
     * The receiving keys of this daemon, in memory: a vault entry carried to a host's daemon is
     * sealed to a key that daemon made for one copy, so the window between the two carries
     * ciphertext only.
     */
    private final CredentialCarrying.Receiving receiving =
            new CredentialCarrying.Receiving(Clock::systemUTC);

    private VaultMethods(final PoreloContext context, final TaskInventory inventory) {
        this.context = context;
        this.inventory = inventory;
    }

    /**
     * Adds the contract.
     *
     * @param contracts What the socket serves.
     * @param context The machine.
     * @param inventory The daemon's one task inventory.
     */
    static void add(
            final DaemonContracts contracts,
            final PoreloContext context,
            final TaskInventory inventory) {
        final VaultMethods methods = new VaultMethods(context, inventory);
        // Every one the person's alone: none is a task's, whatever its list says.
        contracts.<Operation>add(
                guard -> VaultRoutes.of(methods, operation -> Allowed.OWNER, guard));
    }

    static boolean forgetHostVault(final PoreloContext context, final String vault) {
        return ownsVault(context, vault) && context.hostVault().forget();
    }

    static boolean ownsVault(final PoreloContext context, final String vault) {
        try {
            return resolvedVault(context, vault);
        } catch (VaultException ex) {
            return false;
        }
    }

    private static boolean resolvedVault(final PoreloContext context, final String vault) {
        try {
            return HostVaultSharing.owns(context.vault().path(), Path.of(vault));
        } catch (InvalidPathException ex) {
            throw new VaultException(
                    "Cannot resolve the vault path; check PORELO_VAULT and retry 'porelo vault lock'",
                    ex);
        }
    }

    static void requireOwnedVault(final PoreloContext context, final String vault) {
        if (!ownsVault(context, vault)) {
            throw new VaultException(OTHER_VAULT);
        }
    }

    /**
     * Refuses a vault a call names that is not this daemon's; a call that names none passes.
     *
     * @param context The machine.
     * @param vault The vault named, {@code null} for none; {@code ""} names another one.
     */
    static void requireRequestedVault(final PoreloContext context, final @Nullable String vault) {
        if (vault != null) {
            requireOwnedVault(context, vault);
        }
    }

    // --- the host vault's share

    @Override
    public HostVaultShareAnswer hostVaultShare(final Call<HostVaultShareRequest> call) {
        return HostVaultShareAnswer.builder()
                .open(ownsVault(context, call.request().vault()) && context.hostVault().isOpen())
                .build();
    }

    @Override
    public KeepHostVaultShareAnswer keepHostVaultShare(final Call<KeepHostVaultShareRequest> call) {
        keepHostVaultShare(context, call.request());
        return KeepHostVaultShareAnswer.builder().build();
    }

    static void keepHostVaultShare(
            final PoreloContext context, final KeepHostVaultShareRequest request) {
        keeping(
                () ->
                        new HostVaultSharing(context)
                                .keep(
                                        new HostVaultSharing.Request(
                                                Path.of(request.vault()), request.share())));
    }

    /** Runs a share keeping and says its refusals as the contract's errors. */
    static void keeping(final Runnable keep) {
        try {
            keep.run();
        } catch (InvalidPathException ex) {
            throw new VaultException(OTHER_VAULT);
        } catch (HostVaultSharing.InvalidShare ex) {
            throw new Failed("A share must be base64");
        } catch (NotAHostVaultException ex) {
            throw new NotAHostVault();
        } catch (OtherVaultKeyException ex) {
            throw new OtherVaultKey();
        }
    }

    @Override
    public ReadHostVaultShareAnswer readHostVaultShare(final Call<ReadHostVaultShareRequest> call) {
        requireOwnedVault(context, call.request().vault());
        final byte[] share = context.hostVault().share();
        try {
            return ReadHostVaultShareAnswer.builder()
                    .share(Base64.getEncoder().encodeToString(share))
                    .build();
        } finally {
            Arrays.fill(share, (byte) 0);
        }
    }

    @Override
    public ForgetHostVaultShareAnswer forgetHostVaultShare(
            final Call<ForgetHostVaultShareRequest> call) {
        return ForgetHostVaultShareAnswer.builder()
                .wasHeld(forgetHostVault(context, call.request().vault()))
                .build();
    }

    // --- a host's identity

    @Override
    public HostIdentityKeepAnswer hostIdentityKeep(final Call<HostIdentityKeepRequest> call) {
        return identities().keep(call);
    }

    @Override
    public HostIdentityReadAnswer hostIdentityRead(final Call<HostIdentityReadRequest> call) {
        return identities().read(call);
    }

    @Override
    public HostIdentityPublicAnswer hostIdentityPublic(final Call<HostIdentityPublicRequest> call) {
        return identities().publicHalves(call);
    }

    @Override
    public HostIdentitiesAnswer hostIdentities(final Call<HostIdentitiesRequest> call) {
        return identities().hosts(call);
    }

    private HostIdentityCalls identities() {
        return new HostIdentityCalls(context, context.vault());
    }

    // --- the vault itself

    @Override
    public LockAnswer lock(final Call<LockRequest> call) {
        requireRequestedVault(context, call.request().vault());
        final boolean keyring = KernelKeyring.available();
        final KernelKeyring.Forgotten forgotten = new VaultForgetting(context).forget();
        if (forgotten == KernelKeyring.Forgotten.UNKNOWN) {
            throw new Failed(
                    "The keyring did not answer; treat the vault as still unlocked and retry");
        }
        return LockAnswer.builder()
                .keyring(keyring)
                // Only a clearing counts as one. A keyring that could not answer must not read
                // as "there was nothing", which is what a boolean made of it.
                .wasCached(forgotten == KernelKeyring.Forgotten.CLEARED)
                // Locking does not reach a running task: its proxy read the credential when it
                // started and holds it in its own memory. Stopping the task is what ends that,
                // and an interface that said "locked" without saying this would be claiming
                // more than happened.
                .holding(
                        context.containers().poreloTasks().stream()
                                .filter(ContainerSummary::running)
                                .count())
                .build();
    }

    @Override
    public VaultClearAnswer vaultClear(final Call<VaultClearRequest> call) throws IOException {
        final VaultClearRequest request = call.request();
        requireRequestedVault(context, request.vault());
        final Clearing.Result result =
                new VaultClearing(context)
                        .clear(
                                Boolean.TRUE.equals(request.dryRun()),
                                Boolean.TRUE.equals(request.force()));
        return VaultClearAnswer.builder()
                .items(result.items().stream().map(VaultRows::cleared).toList())
                .keys(result.keys().stream().map(VaultRows::left).toList())
                .refused(result.refused())
                .kept(result.kept().wire())
                .build();
    }

    // The four keyslot verbs. The daemon can open the vault with a share where it cannot with a
    // passphrase: a share arrives from a device over this socket, and a passphrase would need a
    // terminal the daemon does not have.

    @Override
    public KeyslotsAnswer keyslots(final Call<KeyslotsRequest> call) {
        return KeyslotsAnswer.builder().slots(slots(new Keyslots(context).list())).build();
    }

    private List<org.fuin.porelo.contracts.daemon.vault.Keyslot> slots(
            final List<org.fuin.porelo.vault.Keyslot> slots) {
        return slots.stream().map(slot -> VaultRows.keyslot(slot, context)).toList();
    }

    private org.fuin.porelo.contracts.daemon.vault.@Nullable Keyslot slot(
            final org.fuin.porelo.vault.@Nullable Keyslot slot) {
        return slot == null ? null : VaultRows.keyslot(slot, context);
    }

    @Override
    public EnrollDeviceAnswer enrollDevice(final Call<EnrollDeviceRequest> call) {
        final EnrollDeviceRequest request = call.request();
        final Keyslots.Enrollment result =
                new Keyslots(context).enroll(request.name(), request.share(), request.storage());
        return EnrollDeviceAnswer.builder()
                .outcome(result.outcome().name())
                .slot(slot(result.slot()))
                .detail(result.detail())
                .build();
    }

    @Override
    public RevokeKeyslotAnswer revokeKeyslot(final Call<RevokeKeyslotRequest> call) {
        final Keyslots.Revocation result = new Keyslots(context).revoke(call.request().id());
        return RevokeKeyslotAnswer.builder()
                .outcome(result.outcome().name())
                .remaining(slots(result.remaining()))
                .detail(result.detail())
                .build();
    }

    @Override
    public UnlockWithShareAnswer unlockWithShare(final Call<UnlockWithShareRequest> call) {
        final UnlockWithShareRequest request = call.request();
        final Integer minutes = VaultAsks.minutes(request.minutes());
        requireRequestedVault(context, request.vault());
        final Keyslots.Unlock result;
        try {
            result = new Keyslots(context).unlock(request.share(), minutes);
        } catch (NotAHostVaultException ex) {
            throw new NotAHostVault();
        }
        return UnlockWithShareAnswer.builder()
                .outcome(result.outcome().name())
                .until(result.until())
                .slot(slot(result.slot()))
                .detail(result.detail())
                .build();
    }

    // --- an agent's sign-in, and an entry carried to a host

    @Override
    public ImportCredentialAnswer importCredential(final Call<ImportCredentialRequest> call) {
        final ImportCredentialRequest request = call.request();
        // No console tier: a daemon has no terminal to ask at, so a vault that is not
        // already unlocked is answered as VAULT_LOCKED rather than hanging on a prompt
        // nobody sees. A device's share counts as unlocked, which is the one way a
        // daemon can open a vault.
        final CredentialImport.Result result =
                CredentialImport.run(
                        context,
                        VaultAsks.named(request.agent()),
                        VaultAsks.named(request.configDirectory()),
                        // Not folded as the others are: blank is no provider's name,
                        // and read as none it would import whatever the agent answers.
                        request.provider(),
                        context::opener);
        return ImportCredentialAnswer.builder()
                .outcome(result.outcome().name())
                .name(result.name())
                .type(result.type())
                .length(result.length())
                .source(result.source())
                .detail(result.detail())
                .build();
    }

    @Override
    public ImportableCredentialsAnswer importableCredentials(
            final Call<ImportableCredentialsRequest> call) {
        // What the window offers to carry: agent, provider and kind, never a value.
        // Read from the agents' own files, so a shut vault here does not matter.
        return ImportableCredentialsAnswer.builder()
                .rows(
                        CredentialImport.importable(context).stream()
                                .map(
                                        each ->
                                                ImportableCredential.builder()
                                                        .agent(each.agent())
                                                        .provider(each.provider())
                                                        .kind(each.kind())
                                                        .build())
                                .toList())
                .build();
    }

    @Override
    public CredentialReceiverAnswer credentialReceiver(final Call<CredentialReceiverRequest> call) {
        return receiving.receiver(context);
    }

    @Override
    public SealCredentialAnswer sealCredential(final Call<SealCredentialRequest> call) {
        return CredentialCarrying.seal(context, call.request());
    }

    @Override
    public ReceiveCredentialAnswer receiveCredential(final Call<ReceiveCredentialRequest> call) {
        return receiving.receive(context, call.request());
    }

    // --- credentials

    @Override
    public CredentialsAnswer credentials(final Call<CredentialsRequest> call) {
        return listed(context);
    }

    /** Answers what the vault holds and what this machine connects with, never a value. */
    static CredentialsAnswer listed(final PoreloContext context) {
        // Names, types and lengths - never a value. The vault is read only if the
        // passphrase is already in the kernel keyring: a daemon has no terminal to ask
        // at, and a call that blocked on a prompt nobody can see would hang the
        // interface.
        final VaultReading reading = context.vaultReading();
        final var readable = reading.credentials();
        final Map<String, VaultEntry> grants = reading.grants().orElseGet(Map::of);
        return CredentialsAnswer.builder()
                .vault(context.vault().path().toString())
                .exists(context.vault().exists())
                .credentials(
                        readable.orElseGet(Map::of).entrySet().stream()
                                .map(
                                        entry ->
                                                credential(
                                                        entry.getKey(),
                                                        entry.getValue(),
                                                        grants.get(entry.getKey())))
                                .toList())
                // What this machine is CONFIGURED to connect with, which is a different list:
                // it is readable with the vault shut, because it holds no secret. Without it,
                // "a credential for this host is configured, unlock the vault" and "nothing is
                // here" look the same.
                .records(
                        context.credentialRegistry().all().stream()
                                .map(record -> VaultRows.record(context, record, reading))
                                .toList())
                // Empty because it is locked and empty because it holds nothing are different
                // things an interface has to show apart. Asked of the vault rather than
                // inferred from the list being empty: an unlocked vault holding nothing would
                // read as one somebody has to unlock.
                .readable(readable.isPresent())
                .build();
    }

    private static Credential credential(
            final String name, final VaultEntry entry, final @Nullable VaultEntry grant) {
        final String type = entry.type();
        return Credential.builder()
                .name(name)
                .type(type == null ? "" : type)
                .characters(entry.value().length())
                // Configuration, never a secret: a client id, a token URL, scopes.
                .settings(entry.settings())
                // Nothing Porelo holds ends it: a leak of it does not decay.
                .noExpiry(CredentialLifetime.endless(entry, grant))
                // Who granted it and when, for an entry a person grants; the grant itself never.
                .grant(
                        grant == null || !Grants.isGrant(type)
                                ? null
                                : Authorization.builder()
                                        .grantedBy(grant.settings().getOrDefault("granted_by", ""))
                                        .grantedAt(grant.settings().getOrDefault("granted_at", ""))
                                        .build())
                .build();
    }

    @Override
    public CredentialDeclareAnswer credentialDeclare(final Call<CredentialDeclareRequest> call) {
        final CredentialDeclareRequest request = call.request();
        VaultAsks.requireDeclarable(request);
        // No secret crosses this socket. What is written here is the readable half, and
        // 'storeCommand' says what to type on the machine for the value.
        final CredentialDeclaring.Result result;
        try {
            final String file = request.fromFile();
            result =
                    new CredentialDeclaring(context)
                            .declare(
                                    new CredentialDeclaring.Request(
                                            VaultAsks.credential(request),
                                            file == null ? "" : file,
                                            Boolean.TRUE.equals(request.dryRun())));
        } catch (CredentialRefusal ex) {
            // An id or a kind the record cannot hold is an outcome, as every other
            // refusal of a declaration is.
            return refusedDeclaration(request, ex);
        } catch (CredentialException ex) {
            throw new Failed(String.valueOf(ex.getMessage()));
        } catch (IOException ex) {
            throw new Failed(FileFailure.said("the credential cannot be recorded", ex));
        }
        return declared(context, result);
    }

    /** Answers a declaration whose record could not be built, echoing what was proposed. */
    static CredentialDeclareAnswer refusedDeclaration(
            final CredentialDeclareRequest request, final CredentialRefusal refusal) {
        final String account = VaultAsks.given(request.account());
        final Map<String, String> parameters = request.parameters();
        return CredentialDeclareAnswer.builder()
                .record(
                        CredentialRecord.builder()
                                .id(request.id())
                                .instance(VaultAsks.echoed(request.instance()))
                                .exception(request.exception())
                                .holder(VaultAsks.echoed(request.holder()))
                                .account(
                                        account == null
                                                ? null
                                                : CredentialAccount.builder()
                                                        .login(account)
                                                        .build())
                                .kind(request.kind())
                                .parameters(parameters == null ? Map.of() : parameters)
                                .carried(List.of())
                                .source(VaultAsks.sourceNamed(request))
                                .protected_(false)
                                .present(false)
                                .confirmed(false)
                                .build())
                .storeCommand(List.of())
                .storeStdin("")
                .replaced(false)
                .recorded(false)
                .outcome(refusal.outcome())
                .identity("")
                .detail(String.valueOf(refusal.getMessage()))
                .build();
    }

    /** Says what a declaration found, in the contract's shape; nothing in it is a secret. */
    static CredentialDeclareAnswer declared(
            final PoreloContext context, final CredentialDeclaring.Result result) {
        final List<String> storeCommand = CredentialWords.argumentsOf(result.storeCommand());
        return CredentialDeclareAnswer.builder()
                .record(VaultRows.record(context, result.record()))
                .storeCommand(storeCommand)
                .storeStdin(CredentialWords.stdinFor(result.record(), storeCommand))
                .replaced(result.replaced())
                .recorded(result.recorded())
                .outcome(result.outcome())
                .collidesWith(result.collidesWith())
                .identity(result.identity())
                .detail(result.detail())
                .build();
    }

    @Override
    public CredentialCheckAnswer credentialCheck(final Call<CredentialCheckRequest> call) {
        return checked(context, call.request());
    }

    /** Answers a need, as {@link CredentialNeeds} finds it. */
    static CredentialCheckAnswer checked(
            final PoreloContext context, final CredentialCheckRequest request) {
        final CredentialNeeds.Answer found =
                new CredentialNeeds(context).check(VaultAsks.need(request.need()));
        return CredentialCheckAnswer.builder()
                .outcome(found.outcome())
                .record(found.record() == null ? null : VaultRows.record(context, found.record()))
                .instance(found.instance() == null ? null : VaultRows.instance(found.instance()))
                .collidesWith(found.collidesWith())
                .storeCommand(found.storeCommand())
                .storeStdin(found.storeStdin())
                .detail(found.detail())
                .build();
    }

    @Override
    public CredentialForgetAnswer credentialForget(final Call<CredentialForgetRequest> call) {
        final String left;
        try {
            left = new CredentialDeclarations(context).forget(call.request().id());
        } catch (IOException ex) {
            throw new Failed(FileFailure.said("the credential cannot be forgotten", ex));
        }
        // The secret is not removed: a key in somebody's own directory is theirs, and a
        // vault entry is removed by a person at the machine.
        return CredentialForgetAnswer.builder()
                .forgotten(left != null)
                .leftBehind(left == null ? "" : left)
                .build();
    }

    // The same change 'vault remove' and 'vault put' make; the value is in no answer or error.

    @Override
    public CredentialRemoveAnswer credentialRemove(final Call<CredentialRemoveRequest> call) {
        final String name = call.request().name();
        return changing(
                change -> {
                    change.remove(name);
                    return CredentialRemoveAnswer.builder().build();
                });
    }

    @Override
    public CredentialReplaceAnswer credentialReplace(final Call<CredentialReplaceRequest> call) {
        final CredentialReplaceRequest request = call.request();
        return changing(
                change ->
                        CredentialReplaceAnswer.builder()
                                .changed(change.replace(request.name(), request.value()))
                                .build());
    }

    /** Makes one change to a vault entry, a refusal said as {@code CredentialRefused}. */
    private <A> A changing(final Function<CredentialChange, A> change) {
        try {
            return change.apply(new CredentialChange(context, inventory::tasks));
        } catch (CredentialChange.Refused ex) {
            throw new CredentialRefused(ex.reason().name(), ex.name(), ex.tasks());
        } catch (CredentialException ex) {
            // The records file cannot be read: its message names the file, never a value.
            throw new Failed(String.valueOf(ex.getMessage()));
        } catch (VaultException ex) {
            // A damaged file or a wrong passphrase held: its message names the vault, never a
            // value.
            throw new Failed(String.valueOf(ex.getMessage()));
        }
    }

    @Override
    public SshKeysAnswer sshKeys(final Call<SshKeysRequest> call) {
        // Never a value: a private key is opened far enough to say what it is and
        // whether a passphrase protects it, and is not copied, printed or returned.
        // Deciding what is a key means reading files, which is why it is answered here
        // rather than left to a client listing a home directory over ssh and guessing.
        return SshKeysAnswer.builder()
                .keys(
                        new SshKeys(context.paths().xdg().home())
                                .all(context).stream().map(VaultRows::sshKey).toList())
                .build();
    }

    // --- grants

    /**
     * Says what a person has to authorize before work can use it: a start refused for want of a
     * grant, a grant the broker found ended. Every interface sees it, so a second person can answer
     * what the first was refused. What is open now first, then what changes; "granted" when a grant
     * lands.
     */
    @Override
    public void authorizations(
            final Call<AuthorizationsRequest> call,
            final Answers<? super AuthorizationsAnswer> answers)
            throws IOException {
        Map<String, Map<String, String>> previous = new LinkedHashMap<>();
        try {
            while (answers.open()) {
                final Map<String, Map<String, String>> now = new LinkedHashMap<>();
                AuthorizationsNeeded.open(context)
                        .forEach(question -> now.put(question.get("credential"), question));
                for (final Map.Entry<String, Map<String, String>> open : now.entrySet()) {
                    if (!open.getValue().equals(previous.get(open.getKey()))) {
                        answers.more(question(open.getValue()).build());
                    }
                }
                for (final Map.Entry<String, Map<String, String>> gone : previous.entrySet()) {
                    if (!now.containsKey(gone.getKey())) {
                        answers.more(
                                question(gone.getValue())
                                        .state("granted")
                                        .at(Instant.now().toString())
                                        .build());
                    }
                }
                previous = now;
                Thread.sleep(PoreloDaemon.promptInterval(context.limits()));
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    /** A question as its file keeps it; a member the file lacks reads as {@code ""}. */
    private static AuthorizationsAnswer.Builder question(final Map<String, String> kept) {
        return AuthorizationsAnswer.builder()
                .credential(kept.getOrDefault("credential", ""))
                .task(kept.getOrDefault("task", ""))
                .project(kept.getOrDefault("project", ""))
                .state(kept.getOrDefault("state", ""))
                .at(kept.getOrDefault("at", ""));
    }

    @Override
    public void authorize(
            final Call<AuthorizeRequest> call, final Answers<? super AuthorizeAnswer> answers)
            throws IOException {
        final String name = call.request().name();
        final VaultAuthorizing.Flow grant;
        final VaultAuthorizing.Shown started;
        try {
            grant = VaultAuthorizing.flowFor(context, name);
            started = grant.start();
        } catch (IllegalArgumentException | VaultException | TokenPurchase.Refused ex) {
            throw new Failed(String.valueOf(ex.getMessage()));
        }
        final AuthorizeAnswer needed =
                AuthorizeAnswer.builder()
                        .state("needed")
                        .link(started.link())
                        .code(started.code())
                        .port(started.port())
                        .expiresIn(started.expiresIn().toSeconds())
                        .detail("")
                        .build();
        try {
            final DeviceGrant.Outcome outcome = grant.await(() -> answers.more(needed));
            final boolean granted = "granted".equals(outcome.state());
            // The same decision the terminal makes: a token that never expires is kept
            // as it is.
            final VaultAuthorizing.Kept kept =
                    granted
                            ? VaultAuthorizing.of(context).keepGranted(name, outcome)
                            : new VaultAuthorizing.Kept(false, outcome.said());
            answers.last(
                    ended(granted && !kept.kept() ? "refused" : outcome.state(), kept.detail()));
        } catch (TokenPurchase.Refused | VaultException ex) {
            answers.last(ended("failed", String.valueOf(ex.getMessage())));
        } catch (InterruptedException ex) {
            // The daemon is stopping; the person's decision is not lost at the service,
            // only this wait.
            Thread.currentThread().interrupt();
            answers.last(ended("failed", "the daemon stopped while waiting; authorize again"));
        }
    }

    /** How a grant ended, with nothing left to open or type. */
    private static AuthorizeAnswer ended(final String state, final String detail) {
        return AuthorizeAnswer.builder()
                .state(state)
                .link("")
                .code("")
                .port(0)
                .expiresIn(0)
                .detail(detail)
                .build();
    }

    // --- destinations: files, the same a person edits by hand

    @Override
    public DestinationsAnswer destinations(final Call<DestinationsRequest> call) {
        return DestinationsAnswer.builder().destinations(VaultRows.destinations(context)).build();
    }

    @Override
    public DestinationAnswer destination(final Call<DestinationRequest> call) {
        final String name = call.request().name();
        return DestinationAnswer.builder()
                .destination(
                        VaultRows.destinations(context).stream()
                                .filter(row -> name.equals(row.name()) && row.inForce())
                                .findFirst()
                                .orElseThrow(() -> new NoSuchDestination(name)))
                .build();
    }

    @Override
    public WriteDestinationAnswer writeDestination(final Call<WriteDestinationRequest> call)
            throws IOException {
        final WriteDestinationRequest request = call.request();
        final String upstream = VaultAsks.address(request.upstream(), "upstream");
        final String label = VaultAsks.given(request.label());
        final String authHeader = VaultAsks.given(request.authHeader());
        final String authPrefix = request.authPrefix();
        final String authQuery = VaultAsks.given(request.authQuery());
        final Path dataHome = context.paths().xdg().data();
        // The request does not say the kind, so an MCP server stays one, with or without a key.
        final org.fuin.porelo.app.base.Destination before =
                org.fuin.porelo.app.base.Destination.found(dataHome).inForce().get(request.name());
        final boolean mcp = before != null && before.mcp();
        final boolean keyless = mcp && authHeader == null && authQuery == null;
        final org.fuin.porelo.app.base.Destination destination;
        try {
            destination =
                    new org.fuin.porelo.app.base.Destination(
                            request.name(),
                            label == null ? request.name() : label,
                            upstream,
                            authHeader != null ? authHeader : keyless ? "" : "Authorization",
                            authPrefix == null ? "" : authPrefix,
                            authQuery,
                            mcp);
            // An endpoint on this host is taken only as a socket in the person's own
            // runtime directory; the gateway holds a route to the same rule.
            destination.reachableUnder(context.paths().xdg().runtime());
        } catch (IllegalArgumentException ex) {
            throw new DestinationRefused(String.valueOf(ex.getMessage()));
        }
        final boolean dryRun = Boolean.TRUE.equals(request.dryRun());
        final Path file =
                dryRun
                        ? dataHome.resolve("destinations").resolve(destination.name() + ".yaml")
                        : org.fuin.porelo.app.base.Destination.write(dataHome, destination);
        return WriteDestinationAnswer.builder()
                .destination(VaultRows.destination(destination, file, false, true))
                .written(!dryRun)
                .build();
    }

    @Override
    public RemoveDestinationAnswer removeDestination(final Call<RemoveDestinationRequest> call)
            throws IOException {
        final Path removed =
                org.fuin.porelo.app.base.Destination.remove(
                        context.paths().xdg().data(), call.request().name());
        return RemoveDestinationAnswer.builder()
                .removed(removed != null)
                .file(removed == null ? "" : removed.toString())
                .build();
    }
}
