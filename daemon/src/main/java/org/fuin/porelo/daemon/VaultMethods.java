package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;
import static org.fuin.porelo.daemon.TaskRequestMapper.key;
import static org.fuin.porelo.daemon.VarlinkParameters.absent;
import static org.fuin.porelo.daemon.VarlinkParameters.address;
import static org.fuin.porelo.daemon.VarlinkParameters.empty;
import static org.fuin.porelo.daemon.VarlinkParameters.flag;
import static org.fuin.porelo.daemon.VarlinkParameters.text;
import static org.fuin.porelo.daemon.VarlinkParameters.values;
import static org.fuin.porelo.daemon.WireRows.destinationRow;
import static org.fuin.porelo.daemon.WireRows.destinations;
import static org.fuin.porelo.daemon.WireRows.slotAsMap;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;

/**
 * The daemon's methods for the vault, credentials, grants and destinations.
 *
 * <p>One class per area, so a change to one area's methods is a change to its own file; {@link
 * PoreloDaemon} only says which areas there are.
 */
final class VaultMethods {

    private VaultMethods() {}

    static boolean forgetHostVault(PoreloContext context, Map<String, Object> parameters) {
        return ownsVault(context, parameters) && context.hostVault().forget();
    }

    static boolean ownsVault(PoreloContext context, Map<String, Object> parameters) {
        try {
            return resolvedVault(context, parameters);
        } catch (org.fuin.porelo.vault.VaultException ex) {
            return false;
        }
    }

    private static boolean resolvedVault(PoreloContext context, Map<String, Object> parameters) {
        try {
            return org.fuin.porelo.app.vault.HostVaultSharing.owns(
                    context.vault().path(), java.nio.file.Path.of(text(parameters, "vault")));
        } catch (java.nio.file.InvalidPathException ex) {
            throw new org.fuin.porelo.vault.VaultException(
                    "Cannot resolve the vault path; check PORELO_VAULT and retry 'porelo vault lock'",
                    ex);
        }
    }

    static void requireOwnedVault(PoreloContext context, Map<String, Object> parameters) {
        if (!ownsVault(context, parameters)) {
            throw new org.fuin.porelo.vault.VaultException(
                    "porelod owns a different vault; run it with the same PORELO_VAULT setting");
        }
    }

    static void requireRequestedVault(PoreloContext context, Map<String, Object> parameters) {
        if (parameters.get("vault") != null) {
            requireOwnedVault(context, parameters);
        }
    }

    static void keepHostVaultShare(PoreloContext context, Map<String, Object> parameters) {
        keeping(
                () ->
                        new org.fuin.porelo.app.vault.HostVaultSharing(context)
                                .keep(
                                        new org.fuin.porelo.app.vault.HostVaultSharing.Request(
                                                java.nio.file.Path.of(text(parameters, "vault")),
                                                text(parameters, "share"))));
    }

    /** Runs a share keeping and says its refusals as the interface's errors. */
    static void keeping(Runnable keep) {
        try {
            keep.run();
        } catch (java.nio.file.InvalidPathException ex) {
            throw new org.fuin.porelo.vault.VaultException(
                    "porelod owns a different vault; run it with the same PORELO_VAULT setting");
        } catch (org.fuin.porelo.app.vault.HostVaultSharing.InvalidShare ex) {
            throw new VarlinkException(
                    INTERFACE + ".Failed", Map.of("message", "A share must be base64"));
        } catch (org.fuin.porelo.vault.NotAHostVaultException ex) {
            throw new VarlinkException(INTERFACE + ".NotAHostVault", Map.of());
        } catch (org.fuin.porelo.vault.OtherVaultKeyException ex) {
            throw new VarlinkException(INTERFACE + ".OtherVaultKey", Map.of());
        }
    }

    /** Reads the credential a declaration proposes, refusing a malformed one by name. */
    static org.fuin.porelo.core.credential.Credential declaredCredential(
            Map<String, Object> parameters) {
        final org.fuin.porelo.core.credential.Credential.Source source;
        final String said = text(parameters, "source");
        try {
            source =
                    said.isEmpty()
                            ? org.fuin.porelo.core.credential.Credential.Source.VAULT
                            : org.fuin.porelo.core.credential.Credential.Source.valueOf(
                                    said.toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new VarlinkException(
                    INTERFACE + ".Failed",
                    Map.of("message", "source is VAULT, FILE, ENVIRONMENT or AGENT"));
        }
        final org.fuin.porelo.core.credential.Credential.Instance instance =
                instanceOf(parameters.get("instance"));
        final org.fuin.porelo.core.credential.Credential.Scope scope =
                parameters.get("exception") instanceof Map<?, ?> exception
                        ? new org.fuin.porelo.core.credential.Credential.Scope(
                                given(exception, "exception.service", "service"),
                                exception.get("functions") instanceof java.util.List<?> functions
                                        ? functions.stream()
                                                .map(
                                                        function ->
                                                                given(
                                                                        function,
                                                                        "exception.functions"))
                                                .toList()
                                        : java.util.List.of())
                        : null;
        final String account = text(parameters, "account");
        final Map<String, String> values = new java.util.LinkedHashMap<>();
        if (parameters.get("parameters") instanceof Map<?, ?> named) {
            named.forEach(
                    (name, value) ->
                            values.put(
                                    given(name, "parameters"), given(value, "parameters." + name)));
        }
        return new org.fuin.porelo.core.credential.Credential(
                text(parameters, "id"),
                instance,
                scope,
                holderOf(parameters.get("holder")),
                account.isEmpty()
                        ? null
                        : new org.fuin.porelo.core.credential.Credential.Account(null, account),
                text(parameters, "kind"),
                values,
                Map.of(),
                source,
                absent(parameters, "location"),
                null,
                false);
    }

    /** Reads a string the caller must give, refusing a missing or non-string one by its name. */
    private static String given(Map<?, ?> from, String parameter, String field) {
        return given(from.get(field), parameter);
    }

    private static String given(@org.jspecify.annotations.Nullable Object value, String parameter) {
        if (value instanceof String text) return text;
        throw new VarlinkException(
                "org.varlink.service.InvalidParameter", Map.of("parameter", parameter));
    }

    /** Reads a need as the contract carries it. */
    static org.fuin.porelo.app.model.CredentialNeeds.Need needOf(Map<String, Object> parameters) {
        if (!(parameters.get("need") instanceof Map<?, ?> raw)) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "need"));
        }
        final Map<String, Object> need = new java.util.LinkedHashMap<>();
        raw.forEach((name, value) -> need.put(String.valueOf(name), value));
        try {
            return new org.fuin.porelo.app.model.CredentialNeeds.Need(
                    need.get("instance") == null ? null : instanceOf(need.get("instance")),
                    need.get("address") == null ? null : address(need, "address"),
                    text(need, "service"),
                    absent(need, "function"),
                    holderOf(need.get("holder")),
                    absent(need, "account"),
                    absent(need, "kind"));
        } catch (IllegalArgumentException ex) {
            throw new VarlinkException(
                    INTERFACE + ".Failed", Map.of("message", String.valueOf(ex.getMessage())));
        }
    }

    private static org.fuin.porelo.core.credential.Credential.Instance instanceOf(
            @org.jspecify.annotations.Nullable Object raw) {
        if (!(raw instanceof Map<?, ?> instance)) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "instance"));
        }
        try {
            return new org.fuin.porelo.core.credential.Credential.Instance(
                    given(instance, "instance.adapter", "adapter"),
                    given(instance, "instance.address", "address"),
                    instance.get("path") instanceof String path && !path.isEmpty() ? path : null);
        } catch (org.fuin.porelo.core.credential.CredentialException ex) {
            throw new VarlinkException(
                    INTERFACE + ".Failed", Map.of("message", String.valueOf(ex.getMessage())));
        }
    }

    private static org.fuin.porelo.core.credential.Credential.Holder holderOf(
            @org.jspecify.annotations.Nullable Object raw) {
        if (!(raw instanceof Map<?, ?> holder)) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "holder"));
        }
        try {
            return new org.fuin.porelo.core.credential.Credential.Holder(
                    given(holder, "holder.kind", "kind"),
                    holder.get("identity") instanceof String identity && !identity.isEmpty()
                            ? identity
                            : null);
        } catch (org.fuin.porelo.core.credential.CredentialException ex) {
            throw new VarlinkException(
                    INTERFACE + ".Failed", Map.of("message", String.valueOf(ex.getMessage())));
        }
    }

    /** Answers a declaration whose record could not be built, echoing what was proposed. */
    static Map<String, Object> refusedDeclaration(
            Map<String, Object> parameters,
            org.fuin.porelo.core.credential.CredentialRefusal refusal) {
        final Map<String, Object> record = new LinkedHashMap<>();
        record.put("id", text(parameters, "id"));
        for (final String name : List.of("instance", "exception", "holder")) {
            if (parameters.get(name) instanceof Map<?, ?> given) record.put(name, given);
        }
        if (!text(parameters, "account").isEmpty()) {
            record.put("account", Map.of("login", text(parameters, "account")));
        }
        record.put("kind", text(parameters, "kind"));
        record.put(
                "parameters",
                parameters.get("parameters") instanceof Map<?, ?> named ? named : Map.of());
        record.put("carried", List.of());
        record.put(
                "source",
                text(parameters, "source").isEmpty() ? "VAULT" : text(parameters, "source"));
        record.put("protected", false);
        record.put("present", false);
        record.put("confirmed", false);
        final Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("record", record);
        answer.put("storeCommand", List.of());
        answer.put("storeStdin", "");
        answer.put("replaced", false);
        answer.put("recorded", false);
        answer.put("outcome", refusal.outcome());
        answer.put("identity", "");
        answer.put("detail", String.valueOf(refusal.getMessage()));
        return answer;
    }

    /** Says what a declaration found, in the contract's shape; nothing in it is a secret. */
    static Map<String, Object> declared(
            PoreloContext context, org.fuin.porelo.app.vault.CredentialDeclaring.Result result) {
        final Map<String, Object> answer = new LinkedHashMap<>();
        answer.put(
                "record",
                new org.fuin.porelo.app.model.CredentialDeclarations(context)
                        .asMap(result.record()));
        answer.put(
                "storeCommand",
                org.fuin.porelo.app.model.CredentialDeclarations.argumentsOf(
                        result.storeCommand()));
        answer.put(
                "storeStdin",
                org.fuin.porelo.app.model.CredentialDeclarations.stdinFor(
                        result.record(),
                        org.fuin.porelo.app.model.CredentialDeclarations.argumentsOf(
                                result.storeCommand())));
        answer.put("replaced", result.replaced());
        answer.put("recorded", result.recorded());
        answer.put("outcome", result.outcome());
        if (result.collidesWith() != null) {
            answer.put("collidesWith", result.collidesWith());
        }
        answer.put("identity", result.identity());
        answer.put("detail", result.detail());
        return answer;
    }

    /**
     * Makes one change to a vault entry and answers it, a refusal as {@code CredentialRefused}.
     *
     * @param context The machine.
     * @param inventory Which tasks run, asked only for an entry the vault holds.
     * @param change The change, answering the reply.
     * @param replies Where the answer goes.
     * @throws java.io.IOException If the answer cannot be sent.
     */
    static void changing(
            PoreloContext context,
            TaskInventory inventory,
            java.util.function.Function<
                            org.fuin.porelo.app.vault.CredentialChange, Map<String, Object>>
                    change,
            VarlinkServer.Replies replies)
            throws java.io.IOException {
        final Map<String, Object> answer;
        try {
            answer =
                    change.apply(
                            new org.fuin.porelo.app.vault.CredentialChange(
                                    context, inventory::tasks));
        } catch (org.fuin.porelo.app.vault.CredentialChange.Refused ex) {
            throw new VarlinkException(
                    INTERFACE + ".CredentialRefused",
                    Map.of("reason", ex.reason().name(), "name", ex.name(), "tasks", ex.tasks()));
        } catch (org.fuin.porelo.core.credential.CredentialException ex) {
            // The records file cannot be read: its message names the file, never a value.
            throw new VarlinkException(
                    INTERFACE + ".Failed", Map.of("message", String.valueOf(ex.getMessage())));
        } catch (org.fuin.porelo.vault.VaultException ex) {
            // A damaged file or a wrong passphrase held: its message names the vault, never a
            // value.
            throw new VarlinkException(
                    INTERFACE + ".Failed", Map.of("message", String.valueOf(ex.getMessage())));
        }
        replies.last(answer);
    }

    /**
     * Refuses a call that came in on a task's socket, which never reaches a host's identity
     * whatever its list says: the person's own socket alone does.
     *
     * @param method The method, for the refusal.
     * @param caller Who asks.
     */
    private static void personOnly(
            final String method, final org.fuin.porelo.wire.varlink.Caller caller) {
        if (!(caller instanceof org.fuin.porelo.wire.varlink.Caller.Owner)) {
            throw new VarlinkException(
                    "org.varlink.service.MethodNotFound",
                    Map.of("method", INTERFACE + "." + method));
        }
    }

    /** The host a call names, as its card names it. */
    private static String identityHost(final Map<String, Object> parameters) {
        final String host = text(parameters, "host");
        if (!org.fuin.porelo.app.vault.HostIdentity.validHost(host)) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "host"));
        }
        return host;
    }

    /** What opens the vault without asking anybody, or the vault's locked error. */
    private static org.fuin.porelo.vault.VaultFile.Opener identityOpener(
            final PoreloContext context) {
        if (!context.vault().exists()) {
            throw new VarlinkException(INTERFACE + ".VaultLocked", Map.of());
        }
        return context.opener()
                .orElseThrow(() -> new VarlinkException(INTERFACE + ".VaultLocked", Map.of()));
    }

    /** Everything the vault holds, or the vault's locked error when it does not open. */
    private static Map<String, org.fuin.porelo.vault.VaultEntry> identityEntries(
            final PoreloContext context) {
        final org.fuin.porelo.vault.VaultFile.Opener opener = identityOpener(context);
        try {
            return context.vault().read(opener);
        } catch (org.fuin.porelo.vault.VaultException ex) {
            throw new VarlinkException(INTERFACE + ".VaultLocked", Map.of());
        }
    }

    /**
     * Keeps a host's identity in the vault: {@code HostIdentityKeep}.
     *
     * <p>Without {@code replace}, a kept identity is replaced only by one that adds repositories to
     * it; anything else is {@code HostIdentityExists}, and the person decides.
     *
     * @param context The machine.
     * @param parameters {@code host}, {@code identity}, {@code replace}.
     * @param caller Who asks: the person alone.
     * @return Nothing.
     */
    static Map<String, Object> hostIdentityKeep(
            final PoreloContext context,
            final Map<String, Object> parameters,
            final org.fuin.porelo.wire.varlink.Caller caller) {
        personOnly("HostIdentityKeep", caller);
        final String host = identityHost(parameters);
        final boolean replace = flag(parameters, "replace");
        if (context.vault().isHostVault()) {
            // A host's vault is not the person's: a host's private keys are kept in neither.
            throw new VarlinkException(INTERFACE + ".HostIdentityNotReadOnAHost", Map.of());
        }
        final org.fuin.porelo.vault.VaultFile.Opener opener = identityOpener(context);
        final Map<String, Object> offered;
        try {
            offered =
                    org.fuin.porelo.app.vault.HostIdentity.checked(
                            parameters.get("identity"),
                            host,
                            org.fuin.porelo.app.vault.HostIdentity.centralOrigin(context),
                            org.fuin.porelo.app.vault.HostIdentity.derivation(
                                    context.runner(),
                                    org.fuin.porelo.app.vault.HostIdentity.derivations(
                                            context.paths())));
        } catch (org.fuin.porelo.app.vault.HostIdentity.Refused ex) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", ex.field()));
        }
        final String name = org.fuin.porelo.app.vault.HostIdentity.entryName(host);
        final boolean[] exists = {false};
        try {
            context.vault()
                    .update(
                            opener,
                            entries -> {
                                final org.fuin.porelo.vault.VaultEntry kept = entries.get(name);
                                if (kept != null && !replace && !onlyAdds(kept, offered)) {
                                    exists[0] = true;
                                    return entries;
                                }
                                final Map<String, org.fuin.porelo.vault.VaultEntry> changed =
                                        new LinkedHashMap<>(entries);
                                changed.put(
                                        name,
                                        new org.fuin.porelo.vault.VaultEntry(
                                                org.fuin.porelo.wire.Json.write(offered),
                                                org.fuin.porelo.app.vault.HostIdentity.KIND,
                                                Map.of()));
                                return changed;
                            });
        } catch (org.fuin.porelo.vault.VaultException ex) {
            throw new VarlinkException(INTERFACE + ".VaultLocked", Map.of());
        }
        if (exists[0]) {
            throw new VarlinkException(INTERFACE + ".HostIdentityExists", Map.of("host", host));
        }
        return Map.of();
    }

    private static boolean onlyAdds(
            final org.fuin.porelo.vault.VaultEntry kept, final Map<String, Object> offered) {
        final Object stored;
        try {
            stored = org.fuin.porelo.wire.Json.parseExact(kept.value());
        } catch (RuntimeException ex) {
            return false;
        }
        if (!(stored instanceof Map<?, ?> map)) {
            return false;
        }
        final Map<String, Object> value = new LinkedHashMap<>();
        map.forEach((field, each) -> value.put(String.valueOf(field), each));
        return org.fuin.porelo.app.vault.HostIdentity.onlyAdds(value, offered);
    }

    /**
     * Reads a host's identity: {@code HostIdentityRead} whole, {@code HostIdentityPublic} without
     * any private half. The whole set is never read from a host's vault.
     *
     * @param context The machine.
     * @param parameters {@code host}.
     * @param whole Whether the private halves are answered.
     * @param caller Who asks: the person alone.
     * @return {@code identity}.
     */
    static Map<String, Object> hostIdentity(
            final PoreloContext context,
            final Map<String, Object> parameters,
            final boolean whole,
            final org.fuin.porelo.wire.varlink.Caller caller) {
        personOnly(whole ? "HostIdentityRead" : "HostIdentityPublic", caller);
        final String host = identityHost(parameters);
        if (whole && context.vault().isHostVault()) {
            throw new VarlinkException(INTERFACE + ".HostIdentityNotReadOnAHost", Map.of());
        }
        final org.fuin.porelo.vault.VaultEntry entry =
                identityEntries(context)
                        .get(org.fuin.porelo.app.vault.HostIdentity.entryName(host));
        if (entry == null) {
            throw new VarlinkException(INTERFACE + ".HostIdentityUnknown", Map.of("host", host));
        }
        final Map<String, Object> identity;
        try {
            identity =
                    // Checked whole when it was kept: its fields again, and no key derived.
                    org.fuin.porelo.app.vault.HostIdentity.checkedAsKept(
                            org.fuin.porelo.wire.Json.parseExact(entry.value()),
                            host,
                            org.fuin.porelo.app.vault.HostIdentity.centralOrigin(context));
        } catch (org.fuin.porelo.app.vault.HostIdentity.Refused ex) {
            throw new VarlinkException(
                    INTERFACE + ".Failed",
                    Map.of(
                            "message",
                            "the kept identity of "
                                    + host
                                    + " does not hold at "
                                    + ex.field()
                                    + "; keep it again with replace"));
        } catch (RuntimeException ex) {
            throw new VarlinkException(
                    INTERFACE + ".Failed",
                    Map.of(
                            "message",
                            "the kept identity of "
                                    + host
                                    + " does not read; keep it again with replace"));
        }
        return Map.of(
                "identity",
                whole ? identity : org.fuin.porelo.app.vault.HostIdentity.publicOnly(identity));
    }

    /**
     * Names the hosts whose identity the vault keeps: {@code HostIdentities}.
     *
     * @param context The machine.
     * @param caller Who asks: the person alone.
     * @return {@code hosts}, sorted.
     */
    static Map<String, Object> hostIdentities(
            final PoreloContext context, final org.fuin.porelo.wire.varlink.Caller caller) {
        personOnly("HostIdentities", caller);
        return Map.of(
                "hosts",
                identityEntries(context).keySet().stream()
                        .filter(
                                name ->
                                        name.startsWith(
                                                org.fuin.porelo.app.base.VaultNames
                                                        .HOST_IDENTITY_PREFIX))
                        .map(
                                name ->
                                        name.substring(
                                                org.fuin.porelo.app.base.VaultNames
                                                        .HOST_IDENTITY_PREFIX
                                                        .length()))
                        .sorted()
                        .toList());
    }

    /**
     * Registers this area's methods.
     *
     * @param server Where.
     * @param context The machine.
     * @param inventory The daemon's one task inventory.
     * @param control The daemon's one task control.
     * @param caller Who every call of the server comes from.
     */
    @SuppressWarnings("unused")
    static void register(
            VarlinkServer server,
            PoreloContext context,
            TaskInventory inventory,
            TaskControl control,
            org.fuin.porelo.wire.varlink.Caller caller) {
        registerVaultShares(server, context, caller);
        registerCredentialsAndSshKeys(server, context, inventory);
        registerAuthorizationsAndDestinations(server, context);
    }

    private static void registerVaultShares(
            VarlinkServer server,
            PoreloContext context,
            org.fuin.porelo.wire.varlink.Caller caller) {

        server.method(
                "HostVaultShare",
                Allowed.OWNER,
                (parameters, replies) ->
                        replies.last(
                                Map.of(
                                        "open",
                                        ownsVault(context, parameters)
                                                && context.hostVault().isOpen())));

        server.method(
                "KeepHostVaultShare",
                Allowed.OWNER,
                (parameters, replies) -> {
                    keepHostVaultShare(context, parameters);
                    replies.last(Map.of());
                });

        server.method(
                "ReadHostVaultShare",
                Allowed.OWNER,
                (parameters, replies) -> handleReadHostVaultShare(context, parameters, replies));

        server.method(
                "ForgetHostVaultShare",
                Allowed.OWNER,
                (parameters, replies) ->
                        replies.last(Map.of("wasHeld", forgetHostVault(context, parameters))));

        // A host's identity: the person's own socket alone, never a task's.
        server.method(
                "HostIdentityKeep",
                Allowed.OWNER,
                CallerMethod.bound(
                        caller,
                        (parameters, replies, called) ->
                                replies.last(hostIdentityKeep(context, parameters, called))));

        server.method(
                "HostIdentityRead",
                Allowed.OWNER,
                CallerMethod.bound(
                        caller,
                        (parameters, replies, called) ->
                                replies.last(hostIdentity(context, parameters, true, called))));

        server.method(
                "HostIdentityPublic",
                Allowed.OWNER,
                CallerMethod.bound(
                        caller,
                        (parameters, replies, called) ->
                                replies.last(hostIdentity(context, parameters, false, called))));

        server.method(
                "HostIdentities",
                Allowed.OWNER,
                CallerMethod.bound(
                        caller,
                        (parameters, replies, called) ->
                                replies.last(hostIdentities(context, called))));

        server.method(
                "VaultClear",
                Allowed.OWNER,
                (parameters, replies) -> handleVaultClear(context, parameters, replies));

        server.method(
                "ImportCredential",
                Allowed.OWNER,
                (parameters, replies) -> handleImportCredential(context, parameters, replies));

        // A vault entry carried to a host's daemon sealed to a key that daemon made for one copy:
        // the window between the two carries ciphertext only. One set of receiving keys per
        // daemon, in memory.
        final CredentialCarrying.Receiving receiving =
                new CredentialCarrying.Receiving(java.time.Clock::systemUTC);

        server.method(
                "CredentialReceiver",
                Allowed.OWNER,
                (parameters, replies) -> replies.last(receiving.receiver(context)));

        server.method(
                "SealCredential",
                Allowed.OWNER,
                (parameters, replies) ->
                        replies.last(CredentialCarrying.seal(context, parameters)));

        server.method(
                "ReceiveCredential",
                Allowed.OWNER,
                (parameters, replies) -> replies.last(receiving.receive(context, parameters)));

        server.method(
                "ImportableCredentials",
                Allowed.OWNER,
                (parameters, replies) -> handleImportableCredentials(context, parameters, replies));
    }

    private static void registerCredentialsAndSshKeys(
            VarlinkServer server, PoreloContext context, TaskInventory inventory) {

        server.method(
                "Credentials",
                Allowed.OWNER,
                (parameters, replies) -> handleCredentials(context, parameters, replies));

        // The four keyslot verbs. The daemon can open the vault with a share where it cannot with a
        // passphrase: a share arrives from a device over this socket, and a passphrase would need a
        // terminal the daemon does not have.
        server.method(
                "Keyslots",
                Allowed.OWNER,
                (parameters, replies) -> handleKeyslots(context, parameters, replies));

        server.method(
                "EnrollDevice",
                Allowed.OWNER,
                (parameters, replies) -> handleEnrollDevice(context, parameters, replies));

        server.method(
                "RevokeKeyslot",
                Allowed.OWNER,
                (parameters, replies) -> handleRevokeKeyslot(context, parameters, replies));

        server.method(
                "UnlockWithShare",
                Allowed.OWNER,
                (parameters, replies) -> handleUnlockWithShare(context, parameters, replies));

        server.method(
                "CredentialDeclare",
                Allowed.OWNER,
                (parameters, replies) -> handleCredentialDeclare(context, parameters, replies));

        server.method(
                "CredentialForget",
                Allowed.OWNER,
                (parameters, replies) -> handleCredentialForget(context, parameters, replies));

        // The same change 'vault remove' and 'vault put' make; the value is in no reply or error.
        server.method(
                "CredentialRemove",
                Allowed.OWNER,
                (parameters, replies) ->
                        handleCredentialRemove(context, inventory, parameters, replies));

        server.method(
                "CredentialReplace",
                Allowed.OWNER,
                (parameters, replies) ->
                        handleCredentialReplace(context, inventory, parameters, replies));

        server.method(
                "SshKeys",
                Allowed.OWNER,
                (parameters, replies) -> handleSshKeys(context, parameters, replies));

        server.method(
                "CredentialCheck",
                Allowed.OWNER,
                (parameters, replies) -> {
                    replies.last(
                            new org.fuin.porelo.app.model.CredentialNeeds(context)
                                    .check(needOf(parameters)));
                });
    }

    private static void registerAuthorizationsAndDestinations(
            VarlinkServer server, PoreloContext context) {

        // What a person has to authorize before work can use it: a start refused for want of a
        // grant, a grant the broker found ended. Every interface sees it, so a second person can
        // answer what the first was refused. What is open now first, then what changes; "granted"
        // when a grant lands. Streaming only.
        server.method(
                "Authorizations",
                Allowed.OWNER,
                (parameters, replies) -> handleAuthorizations(context, parameters, replies));

        server.method(
                "Authorize",
                Allowed.OWNER,
                (parameters, replies) -> handleAuthorize(context, parameters, replies));

        // Destinations are files; these read and write the same files a person edits by hand.
        server.method(
                "Destinations",
                Allowed.OWNER,
                (parameters, replies) ->
                        replies.last(Map.of("destinations", destinations(context))));

        server.method(
                "Destination",
                Allowed.OWNER,
                (parameters, replies) -> handleDestination(context, parameters, replies));

        server.method(
                "WriteDestination",
                Allowed.OWNER,
                (parameters, replies) -> handleWriteDestination(context, parameters, replies));

        server.method(
                "RemoveDestination",
                Allowed.OWNER,
                (parameters, replies) -> handleRemoveDestination(context, parameters, replies));
    }

    /** Answers {@code ReadHostVaultShare}. */
    private static void handleReadHostVaultShare(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        requireOwnedVault(context, parameters);
        final byte[] share = context.hostVault().share();
        try {
            replies.last(Map.of("share", java.util.Base64.getEncoder().encodeToString(share)));
        } finally {
            java.util.Arrays.fill(share, (byte) 0);
        }
    }

    /** Answers {@code VaultClear}. */
    private static void handleVaultClear(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        requireRequestedVault(context, parameters);
        final org.fuin.porelo.app.project.Clearing.Result result =
                new org.fuin.porelo.app.project.VaultClearing(context)
                        .clear(flag(parameters, "dryRun"), flag(parameters, "force"));
        replies.last(
                Map.of(
                        "items",
                        result.items().stream()
                                .map(org.fuin.porelo.app.project.Clearing.Item::asMap)
                                .toList(),
                        "keys",
                        result.keys().stream()
                                .map(org.fuin.porelo.app.model.LeftDeployKeys.Key::asMap)
                                .toList(),
                        "refused",
                        result.refused(),
                        "kept",
                        result.kept().wire()));
    }

    /** Answers {@code ImportCredential}. */
    private static void handleImportCredential(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // No console tier: a daemon has no terminal to ask at, so a vault that is not
        // already unlocked is answered as VAULT_LOCKED rather than hanging on a prompt
        // nobody sees. A device's share counts as unlocked, which is the one way a
        // daemon can open a vault.
        final org.fuin.porelo.app.vault.CredentialImport.Result result =
                org.fuin.porelo.app.vault.CredentialImport.run(
                        context,
                        absent(parameters, "agent"),
                        absent(parameters, "configDirectory"),
                        // Not folded as the others are: blank is no provider's name,
                        // and read as none it would import whatever the agent answers.
                        parameters.get("provider") instanceof String given ? given : null,
                        context::opener);
        replies.last(
                Map.of(
                        "outcome",
                        result.outcome().name(),
                        "name",
                        result.name(),
                        "type",
                        result.type(),
                        "length",
                        result.length(),
                        "source",
                        result.source(),
                        "detail",
                        result.detail()));
    }

    /** Answers {@code ImportableCredentials}. */
    private static void handleImportableCredentials(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // What the window offers to carry: agent, provider and kind, never a value.
        // Read from the agents' own files, so a shut vault here does not matter.
        final List<Map<String, Object>> rows =
                org.fuin.porelo.app.vault.CredentialImport.importable(context).stream()
                        .map(
                                each -> {
                                    final Map<String, Object> row = new LinkedHashMap<>();
                                    row.put("agent", each.agent());
                                    row.put("provider", each.provider());
                                    row.put("kind", each.kind());
                                    return row;
                                })
                        .toList();
        replies.last(Map.of("rows", rows));
    }

    /** Answers {@code Credentials}. */
    private static void handleCredentials(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // Names, types and lengths - never a value. The vault is read only if the
        // passphrase is already in the kernel keyring: a daemon has no terminal to ask
        // at, and a call that blocked on a prompt nobody can see would hang the
        // interface.
        final Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("vault", context.vault().path().toString());
        answer.put("exists", context.vault().exists());
        final var readable = context.readableCredentials();
        final Map<String, org.fuin.porelo.vault.VaultEntry> grants =
                context.readableGrants().orElseGet(Map::of);
        final List<Map<String, Object>> entries =
                readable.orElseGet(Map::of).entrySet().stream()
                        .map(
                                entry -> {
                                    final Map<String, Object> row = new LinkedHashMap<>();
                                    row.put("name", entry.getKey());
                                    row.put(
                                            "type",
                                            entry.getValue().type() == null
                                                    ? ""
                                                    : entry.getValue().type());
                                    row.put("characters", entry.getValue().value().length());
                                    // Configuration, never a secret: a client id, a
                                    // token URL, scopes.
                                    row.put("settings", entry.getValue().settings());
                                    // Nothing Porelo holds ends it: a leak of it does
                                    // not decay.
                                    row.put(
                                            "noExpiry",
                                            org.fuin.porelo.app.model.CredentialLifetime.endless(
                                                    entry.getValue(), grants.get(entry.getKey())));
                                    // Who granted it and when, for an entry a person
                                    // grants; the grant itself never.
                                    final org.fuin.porelo.vault.VaultEntry grant =
                                            grants.get(entry.getKey());
                                    if (grant != null
                                            && org.fuin.porelo.supervisor.Grants.isGrant(
                                                    entry.getValue().type())) {
                                        row.put(
                                                "grant",
                                                Map.of(
                                                        "grantedBy",
                                                        grant.settings()
                                                                .getOrDefault("granted_by", ""),
                                                        "grantedAt",
                                                        grant.settings()
                                                                .getOrDefault("granted_at", "")));
                                    }
                                    return row;
                                })
                        .toList();
        answer.put("credentials", entries);
        // What this machine is CONFIGURED to connect with, which is a different list:
        // it is readable with the vault shut, because it holds no secret. Without it,
        // "a credential for this host is configured, unlock the vault" and "nothing is
        // here" look the same.
        answer.put(
                "records", new org.fuin.porelo.app.model.CredentialDeclarations(context).asMaps());
        // Empty because it is locked and empty because it holds nothing are different
        // things an interface has to show apart. Asked of the vault rather than
        // inferred from the list being empty, which is what this did before: an
        // unlocked vault holding nothing answered "unreadable", and a client acting on
        // that told somebody to unlock a vault that was already open.
        answer.put("readable", readable.isPresent());
        replies.last(answer);
    }

    /** Answers {@code Keyslots}. */
    private static void handleKeyslots(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final org.fuin.porelo.app.vault.Keyslots keyslots =
                new org.fuin.porelo.app.vault.Keyslots(context);
        replies.last(
                Map.of(
                        "slots",
                        keyslots.list().stream().map(slot -> slotAsMap(slot, context)).toList()));
    }

    /** Answers {@code EnrollDevice}. */
    private static void handleEnrollDevice(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final org.fuin.porelo.app.vault.Keyslots.Enrollment result =
                new org.fuin.porelo.app.vault.Keyslots(context)
                        .enroll(
                                text(parameters, "name"),
                                text(parameters, "share"),
                                text(parameters, "storage"));
        final Map<String, Object> answer = new java.util.LinkedHashMap<>();
        answer.put("outcome", result.outcome().name());
        answer.put("detail", result.detail());
        if (result.slot() != null) {
            answer.put("slot", slotAsMap(result.slot(), context));
        }
        replies.last(answer);
    }

    /** Answers {@code RevokeKeyslot}. */
    private static void handleRevokeKeyslot(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final org.fuin.porelo.app.vault.Keyslots.Revocation result =
                new org.fuin.porelo.app.vault.Keyslots(context).revoke(text(parameters, "id"));
        replies.last(
                Map.of(
                        "outcome",
                        result.outcome().name(),
                        "remaining",
                        result.remaining().stream().map(slot -> slotAsMap(slot, context)).toList(),
                        "detail",
                        result.detail()));
    }

    /** Answers {@code UnlockWithShare}. */
    private static void handleUnlockWithShare(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        requireRequestedVault(context, parameters);
        final org.fuin.porelo.app.vault.Keyslots.Unlock result;
        try {
            result =
                    new org.fuin.porelo.app.vault.Keyslots(context)
                            .unlock(
                                    text(parameters, "share"),
                                    org.fuin.porelo.wire.varlink.VarlinkNumbers.intParameter(
                                            parameters, "minutes"));
        } catch (org.fuin.porelo.vault.NotAHostVaultException ex) {
            throw new VarlinkException(INTERFACE + ".NotAHostVault", Map.of());
        }
        final Map<String, Object> answer = new java.util.LinkedHashMap<>();
        answer.put("outcome", result.outcome().name());
        answer.put("until", result.until());
        answer.put("detail", result.detail());
        if (result.slot() != null) {
            answer.put("slot", slotAsMap(result.slot(), context));
        }
        replies.last(answer);
    }

    /** Answers {@code CredentialDeclare}. */
    private static void handleCredentialDeclare(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // No secret crosses this socket. What is written here is the readable half, and
        // 'storeCommand' says what to type on the machine for the value.
        final org.fuin.porelo.app.vault.CredentialDeclaring.Result result;
        try {
            final org.fuin.porelo.core.credential.Credential declared =
                    declaredCredential(parameters);
            result =
                    new org.fuin.porelo.app.vault.CredentialDeclaring(context)
                            .declare(
                                    new org.fuin.porelo.app.vault.CredentialDeclaring.Request(
                                            declared,
                                            text(parameters, "fromFile"),
                                            flag(parameters, "dryRun")));
        } catch (org.fuin.porelo.core.credential.CredentialRefusal ex) {
            // An id or a kind the record cannot hold is an outcome, as every other
            // refusal of a declaration is.
            replies.last(refusedDeclaration(parameters, ex));
            return;
        } catch (org.fuin.porelo.core.credential.CredentialException ex) {
            throw new VarlinkException(
                    INTERFACE + ".Failed", Map.of("message", String.valueOf(ex.getMessage())));
        } catch (java.io.IOException ex) {
            throw new VarlinkException(
                    INTERFACE + ".Failed",
                    Map.of("message", FileFailure.said("the credential cannot be recorded", ex)));
        }
        replies.last(declared(context, result));
    }

    /** Answers {@code CredentialForget}. */
    private static void handleCredentialForget(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final org.fuin.porelo.app.model.CredentialDeclarations declarations =
                new org.fuin.porelo.app.model.CredentialDeclarations(context);
        final String left;
        try {
            left = declarations.forget(text(parameters, "id"));
        } catch (java.io.IOException ex) {
            throw new VarlinkException(
                    INTERFACE + ".Failed",
                    Map.of("message", FileFailure.said("the credential cannot be forgotten", ex)));
        }
        // The secret is not removed: a key in somebody's own directory is theirs, and a
        // vault entry is removed by a person at the machine.
        replies.last(Map.of("forgotten", left != null, "leftBehind", left == null ? "" : left));
    }

    /** Answers {@code CredentialRemove}. */
    private static void handleCredentialRemove(
            PoreloContext context,
            TaskInventory inventory,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        changing(
                context,
                inventory,
                change -> {
                    change.remove(text(parameters, "name"));
                    return Map.of();
                },
                replies);
    }

    /** Answers {@code CredentialReplace}. */
    private static void handleCredentialReplace(
            PoreloContext context,
            TaskInventory inventory,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        changing(
                context,
                inventory,
                change ->
                        Map.of(
                                "changed",
                                change.replace(
                                        text(parameters, "name"), text(parameters, "value"))),
                replies);
    }

    /** Answers {@code SshKeys}. */
    private static void handleSshKeys(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // Never a value: a private key is opened far enough to say what it is and
        // whether a passphrase protects it, and is not copied, printed or returned.
        // Deciding what is a key means reading files, which is why it is answered here
        // rather than left to a client listing a home directory over ssh and guessing.
        replies.last(
                Map.of(
                        "keys",
                        new org.fuin.porelo.app.base.SshKeys(context.paths().xdg().home())
                                .all(context).stream()
                                        .map(
                                                key -> {
                                                    final Map<String, Object> row =
                                                            new java.util.LinkedHashMap<>(
                                                                    key.asMap());
                                                    row.put(
                                                            "obstacle",
                                                            key.obstacle() == null
                                                                    ? ""
                                                                    : key.obstacle());
                                                    return row;
                                                })
                                        .toList()));
    }

    /** Answers {@code Authorizations}. */
    private static void handleAuthorizations(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        if (!replies.streaming()) {
            throw new VarlinkException(
                    INTERFACE + ".StreamRequired", Map.of("method", "Authorizations"));
        }
        Map<String, Map<String, String>> previous = new LinkedHashMap<>();
        try {
            while (replies.open()) {
                final Map<String, Map<String, String>> now = new LinkedHashMap<>();
                org.fuin.porelo.app.vault.AuthorizationsNeeded.open(context)
                        .forEach(question -> now.put(question.get("credential"), question));
                for (final Map.Entry<String, Map<String, String>> open : now.entrySet()) {
                    if (!open.getValue().equals(previous.get(open.getKey()))) {
                        replies.more(new LinkedHashMap<>(open.getValue()));
                    }
                }
                for (final Map.Entry<String, Map<String, String>> gone : previous.entrySet()) {
                    if (!now.containsKey(gone.getKey())) {
                        final Map<String, Object> granted = new LinkedHashMap<>(gone.getValue());
                        granted.put("state", "granted");
                        granted.put("at", java.time.Instant.now().toString());
                        replies.more(granted);
                    }
                }
                previous = now;
                Thread.sleep(PoreloDaemon.promptInterval(context.limits()));
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    /** Answers {@code Authorize}. */
    private static void handleAuthorize(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        if (!replies.streaming()) {
            throw new VarlinkException(
                    INTERFACE + ".StreamRequired", Map.of("method", "Authorize"));
        }
        final String name = text(parameters, "name");
        final org.fuin.porelo.app.vault.VaultAuthorizing.Flow grant;
        final org.fuin.porelo.app.vault.VaultAuthorizing.Shown started;
        try {
            grant = org.fuin.porelo.app.vault.VaultAuthorizing.flowFor(context, name);
            started = grant.start();
        } catch (IllegalArgumentException
                | org.fuin.porelo.vault.VaultException
                | org.fuin.porelo.supervisor.TokenPurchase.Refused ex) {
            throw new VarlinkException(
                    INTERFACE + ".Failed", Map.of("message", String.valueOf(ex.getMessage())));
        }
        replies.more(
                Map.of(
                        "state",
                        "needed",
                        "link",
                        started.link(),
                        "code",
                        started.code(),
                        "port",
                        started.port(),
                        "expiresIn",
                        started.expiresIn().toSeconds(),
                        "detail",
                        ""));
        try {
            final org.fuin.porelo.supervisor.DeviceGrant.Outcome outcome = grant.await();
            // The same decision the terminal makes: a token that never expires is kept
            // as it is.
            final org.fuin.porelo.app.vault.VaultAuthorizing.Kept kept =
                    "granted".equals(outcome.state())
                            ? org.fuin.porelo.app.vault.VaultAuthorizing.of(context)
                                    .keepGranted(name, outcome)
                            : new org.fuin.porelo.app.vault.VaultAuthorizing.Kept(false, "");
            if ("granted".equals(outcome.state()) && !kept.kept()) {
                replies.last(
                        Map.of(
                                "state",
                                "refused",
                                "link",
                                "",
                                "code",
                                "",
                                "port",
                                0,
                                "expiresIn",
                                0,
                                "detail",
                                kept.detail()));
                return;
            }
            replies.last(
                    Map.of(
                            "state",
                            outcome.state(),
                            "link",
                            "",
                            "code",
                            "",
                            "port",
                            0,
                            "expiresIn",
                            0,
                            "detail",
                            kept.detail()));
        } catch (org.fuin.porelo.supervisor.TokenPurchase.Refused
                | org.fuin.porelo.vault.VaultException ex) {
            replies.last(
                    Map.of(
                            "state",
                            "failed",
                            "link",
                            "",
                            "code",
                            "",
                            "port",
                            0,
                            "expiresIn",
                            0,
                            "detail",
                            String.valueOf(ex.getMessage())));
        } catch (InterruptedException ex) {
            // The daemon is stopping; the person's decision is not lost at the service,
            // only this wait.
            Thread.currentThread().interrupt();
            replies.last(
                    Map.of(
                            "state",
                            "failed",
                            "link",
                            "",
                            "code",
                            "",
                            "port",
                            0,
                            "expiresIn",
                            0,
                            "detail",
                            "the daemon stopped while waiting; authorize again"));
        }
    }

    /** Answers {@code Destination}. */
    private static void handleDestination(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final String name = text(parameters, "name");
        replies.last(
                Map.of(
                        "destination",
                        destinations(context).stream()
                                .filter(
                                        row ->
                                                name.equals(row.get("name"))
                                                        && Boolean.TRUE.equals(row.get("inForce")))
                                .findFirst()
                                .orElseThrow(
                                        () ->
                                                new VarlinkException(
                                                        INTERFACE + ".NoSuchDestination",
                                                        Map.of("name", name)))));
    }

    /** Answers {@code WriteDestination}. */
    private static void handleWriteDestination(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final org.fuin.porelo.app.base.Destination destination;
        try {
            final String name = text(parameters, "name");
            destination =
                    new org.fuin.porelo.app.base.Destination(
                            name,
                            text(parameters, "label").isEmpty() ? name : text(parameters, "label"),
                            address(parameters, "upstream"),
                            text(parameters, "authHeader").isEmpty()
                                    ? "Authorization"
                                    : text(parameters, "authHeader"),
                            text(parameters, "authPrefix"),
                            empty(parameters, "authQuery"));
            // An endpoint on this host is taken only as a socket in the person's own
            // runtime directory; the gateway holds a route to the same rule.
            destination.reachableUnder(context.paths().xdg().runtime());
        } catch (IllegalArgumentException ex) {
            throw new VarlinkException(
                    INTERFACE + ".DestinationRefused",
                    Map.of("message", String.valueOf(ex.getMessage())));
        }
        final java.nio.file.Path dataHome = context.paths().xdg().data();
        final boolean dryRun = flag(parameters, "dryRun");
        final java.nio.file.Path file =
                dryRun
                        ? dataHome.resolve("destinations").resolve(destination.name() + ".yaml")
                        : org.fuin.porelo.app.base.Destination.write(dataHome, destination);
        replies.last(
                Map.of(
                        "destination",
                        destinationRow(destination, file, false, true),
                        "written",
                        !dryRun));
    }

    /** Answers {@code RemoveDestination}. */
    private static void handleRemoveDestination(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final java.nio.file.Path removed =
                org.fuin.porelo.app.base.Destination.remove(
                        context.paths().xdg().data(), text(parameters, "name"));
        replies.last(
                Map.of(
                        "removed",
                        removed != null,
                        "file",
                        removed == null ? "" : removed.toString()));
    }
}
