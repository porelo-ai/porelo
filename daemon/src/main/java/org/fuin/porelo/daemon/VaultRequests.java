package org.fuin.porelo.daemon;

import java.util.List;
import org.fuin.porelo.app.vault.AuthorizeRequest;
import org.fuin.porelo.app.vault.CredentialCheckRequest;
import org.fuin.porelo.app.vault.CredentialDeclareRequest;
import org.fuin.porelo.app.vault.CredentialForgetRequest;
import org.fuin.porelo.app.vault.CredentialRemoveRequest;
import org.fuin.porelo.app.vault.CredentialReplaceRequest;
import org.fuin.porelo.app.vault.DestinationRequest;
import org.fuin.porelo.app.vault.EnrollDeviceRequest;
import org.fuin.porelo.app.vault.HostIdentityKeepRequest;
import org.fuin.porelo.app.vault.HostIdentityRequest;
import org.fuin.porelo.app.vault.HostVaultRequest;
import org.fuin.porelo.app.vault.ImportCredentialRequest;
import org.fuin.porelo.app.vault.KeepHostVaultShareRequest;
import org.fuin.porelo.app.vault.ReceiveCredentialRequest;
import org.fuin.porelo.app.vault.RevokeKeyslotRequest;
import org.fuin.porelo.app.vault.SealCredentialRequest;
import org.fuin.porelo.app.vault.UnlockWithShareRequest;
import org.fuin.porelo.app.vault.VaultClearRequest;
import org.fuin.porelo.app.vault.WriteDestinationRequest;
import org.fuin.porelo.daemon.TypedMethods.RequestType;

/** The requests of the contract part 30-vault, each with its record and reading. */
final class VaultRequests {

    static final RequestType<NoRequest> CREDENTIALS = NoRequest.type("Credentials");
    static final RequestType<CredentialDeclareRequest> CREDENTIAL_DECLARE =
            new RequestType<>(
                    "CredentialDeclare",
                    CredentialDeclareRequest.class,
                    VaultRefusals.declaring(CredentialDeclareRequest::from));
    static final RequestType<CredentialForgetRequest> CREDENTIAL_FORGET =
            new RequestType<>(
                    "CredentialForget",
                    CredentialForgetRequest.class,
                    CredentialForgetRequest::from);
    static final RequestType<CredentialRemoveRequest> CREDENTIAL_REMOVE =
            new RequestType<>(
                    "CredentialRemove",
                    CredentialRemoveRequest.class,
                    CredentialRemoveRequest::from);
    static final RequestType<CredentialReplaceRequest> CREDENTIAL_REPLACE =
            new RequestType<>(
                    "CredentialReplace",
                    CredentialReplaceRequest.class,
                    CredentialReplaceRequest::from);
    static final RequestType<NoRequest> SSH_KEYS = NoRequest.type("SshKeys");
    static final RequestType<CredentialCheckRequest> CREDENTIAL_CHECK =
            new RequestType<>(
                    "CredentialCheck",
                    CredentialCheckRequest.class,
                    VaultRefusals.checking(CredentialCheckRequest::from));
    static final RequestType<ImportCredentialRequest> IMPORT_CREDENTIAL =
            new RequestType<>(
                    "ImportCredential",
                    ImportCredentialRequest.class,
                    ImportCredentialRequest::from);
    static final RequestType<NoRequest> CREDENTIAL_RECEIVER = NoRequest.type("CredentialReceiver");
    static final RequestType<SealCredentialRequest> SEAL_CREDENTIAL =
            new RequestType<>(
                    "SealCredential", SealCredentialRequest.class, SealCredentialRequest::from);
    static final RequestType<NoRequest> IMPORTABLE_CREDENTIALS =
            NoRequest.type("ImportableCredentials");
    static final RequestType<ReceiveCredentialRequest> RECEIVE_CREDENTIAL =
            new RequestType<>(
                    "ReceiveCredential",
                    ReceiveCredentialRequest.class,
                    ReceiveCredentialRequest::from);
    static final RequestType<NoRequest> KEYSLOTS = NoRequest.type("Keyslots");
    static final RequestType<EnrollDeviceRequest> ENROLL_DEVICE =
            new RequestType<>("EnrollDevice", EnrollDeviceRequest.class, EnrollDeviceRequest::from);
    static final RequestType<RevokeKeyslotRequest> REVOKE_KEYSLOT =
            new RequestType<>(
                    "RevokeKeyslot", RevokeKeyslotRequest.class, RevokeKeyslotRequest::from);
    static final RequestType<UnlockWithShareRequest> UNLOCK_WITH_SHARE =
            new RequestType<>(
                    "UnlockWithShare", UnlockWithShareRequest.class, UnlockWithShareRequest::from);
    static final RequestType<NoRequest> AUTHORIZATIONS = NoRequest.type("Authorizations");
    static final RequestType<AuthorizeRequest> AUTHORIZE =
            new RequestType<>("Authorize", AuthorizeRequest.class, AuthorizeRequest::from);
    static final RequestType<NoRequest> DESTINATIONS = NoRequest.type("Destinations");
    static final RequestType<DestinationRequest> DESTINATION =
            new RequestType<>("Destination", DestinationRequest.class, DestinationRequest::from);
    static final RequestType<WriteDestinationRequest> WRITE_DESTINATION =
            new RequestType<>(
                    "WriteDestination",
                    WriteDestinationRequest.class,
                    WriteDestinationRequest::from);
    static final RequestType<DestinationRequest> REMOVE_DESTINATION =
            new RequestType<>(
                    "RemoveDestination", DestinationRequest.class, DestinationRequest::from);
    static final RequestType<VaultClearRequest> VAULT_CLEAR =
            new RequestType<>("VaultClear", VaultClearRequest.class, VaultClearRequest::from);
    static final RequestType<KeepHostVaultShareRequest> KEEP_HOST_VAULT_SHARE =
            new RequestType<>(
                    "KeepHostVaultShare",
                    KeepHostVaultShareRequest.class,
                    KeepHostVaultShareRequest::from);
    static final RequestType<HostVaultRequest> HOST_VAULT_SHARE =
            new RequestType<>("HostVaultShare", HostVaultRequest.class, HostVaultRequest::from);
    static final RequestType<HostVaultRequest> READ_HOST_VAULT_SHARE =
            new RequestType<>("ReadHostVaultShare", HostVaultRequest.class, HostVaultRequest::from);
    static final RequestType<HostVaultRequest> FORGET_HOST_VAULT_SHARE =
            new RequestType<>(
                    "ForgetHostVaultShare", HostVaultRequest.class, HostVaultRequest::from);
    static final RequestType<HostIdentityKeepRequest> HOST_IDENTITY_KEEP =
            new RequestType<>(
                    "HostIdentityKeep",
                    HostIdentityKeepRequest.class,
                    HostIdentityKeepRequest::from);
    static final RequestType<HostIdentityRequest> HOST_IDENTITY_READ =
            new RequestType<>(
                    "HostIdentityRead", HostIdentityRequest.class, HostIdentityRequest::from);
    static final RequestType<HostIdentityRequest> HOST_IDENTITY_PUBLIC =
            new RequestType<>(
                    "HostIdentityPublic", HostIdentityRequest.class, HostIdentityRequest::from);
    static final RequestType<NoRequest> HOST_IDENTITIES = NoRequest.type("HostIdentities");

    /** Every method of the part, in the contract's order. */
    static final List<RequestType<?>> ALL =
            List.of(
                    CREDENTIALS,
                    CREDENTIAL_DECLARE,
                    CREDENTIAL_FORGET,
                    CREDENTIAL_REMOVE,
                    CREDENTIAL_REPLACE,
                    SSH_KEYS,
                    CREDENTIAL_CHECK,
                    IMPORT_CREDENTIAL,
                    CREDENTIAL_RECEIVER,
                    SEAL_CREDENTIAL,
                    IMPORTABLE_CREDENTIALS,
                    RECEIVE_CREDENTIAL,
                    KEYSLOTS,
                    ENROLL_DEVICE,
                    REVOKE_KEYSLOT,
                    UNLOCK_WITH_SHARE,
                    AUTHORIZATIONS,
                    AUTHORIZE,
                    DESTINATIONS,
                    DESTINATION,
                    WRITE_DESTINATION,
                    REMOVE_DESTINATION,
                    VAULT_CLEAR,
                    KEEP_HOST_VAULT_SHARE,
                    HOST_VAULT_SHARE,
                    READ_HOST_VAULT_SHARE,
                    FORGET_HOST_VAULT_SHARE,
                    HOST_IDENTITY_KEEP,
                    HOST_IDENTITY_READ,
                    HOST_IDENTITY_PUBLIC,
                    HOST_IDENTITIES);

    private VaultRequests() {}
}
