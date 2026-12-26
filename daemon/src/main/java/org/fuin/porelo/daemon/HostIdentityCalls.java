package org.fuin.porelo.daemon;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.VaultNames;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.vault.HostIdentity;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.daemon.common.Failed;
import org.fuin.porelo.contracts.daemon.common.VaultLocked;
import org.fuin.porelo.contracts.daemon.vault.HostIdentitiesAnswer;
import org.fuin.porelo.contracts.daemon.vault.HostIdentitiesRequest;
import org.fuin.porelo.contracts.daemon.vault.HostIdentityExists;
import org.fuin.porelo.contracts.daemon.vault.HostIdentityKeepAnswer;
import org.fuin.porelo.contracts.daemon.vault.HostIdentityKeepRequest;
import org.fuin.porelo.contracts.daemon.vault.HostIdentityNotReadOnAHost;
import org.fuin.porelo.contracts.daemon.vault.HostIdentityPublicAnswer;
import org.fuin.porelo.contracts.daemon.vault.HostIdentityPublicRequest;
import org.fuin.porelo.contracts.daemon.vault.HostIdentityReadAnswer;
import org.fuin.porelo.contracts.daemon.vault.HostIdentityReadRequest;
import org.fuin.porelo.contracts.daemon.vault.HostIdentityUnknown;
import org.fuin.porelo.contracts.daemon.vault.Operation;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.contracts.http.MethodNotFound;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultException;
import org.fuin.porelo.vault.VaultFile;

/**
 * The calls that keep and read a host's identity in the vault: the person's alone, whatever a
 * task's list says.
 */
final class HostIdentityCalls {

    private final PoreloContext context;

    private final VaultFile vault;

    /**
     * Constructor.
     *
     * @param context The machine.
     * @param vault Its vault.
     */
    HostIdentityCalls(final PoreloContext context, final VaultFile vault) {
        this.context = context;
        this.vault = vault;
    }

    /**
     * Keeps a host's identity in the vault.
     *
     * <p>Without {@code replace}, a kept identity is replaced only by one that adds repositories to
     * it; anything else is {@code HostIdentityExists}, and the person decides.
     *
     * @param call The host, the identity offered and replace.
     * @return Nothing.
     */
    HostIdentityKeepAnswer keep(final Call<HostIdentityKeepRequest> call) {
        personOnly(Operation.HOST_IDENTITY_KEEP, call.caller());
        final HostIdentityKeepRequest request = call.request();
        final String host = host(request.host());
        final boolean replace = Boolean.TRUE.equals(request.replace());
        if (vault.isHostVault()) {
            // A host's vault is not the person's: a host's private keys are kept in neither.
            throw new HostIdentityNotReadOnAHost();
        }
        final VaultFile.Opener opener = opener();
        requireKnown(call.unknown());
        final Map<String, Object> offered;
        try {
            offered =
                    HostIdentity.checked(
                            request.identity().toDocument(),
                            host,
                            HostIdentity.centralOrigin(context),
                            HostIdentity.derivation(
                                    context.runner(), HostIdentity.derivations(context.paths())));
        } catch (HostIdentity.Refused ex) {
            throw new InvalidParameter(ex.field());
        }
        final String name = HostIdentity.entryName(host);
        final boolean[] exists = {false};
        try {
            vault.update(
                    opener,
                    entries -> {
                        final VaultEntry kept = entries.get(name);
                        if (kept != null && !replace && !onlyAdds(kept, offered)) {
                            exists[0] = true;
                            return entries;
                        }
                        final Map<String, VaultEntry> changed = new LinkedHashMap<>(entries);
                        changed.put(
                                name,
                                new VaultEntry(Json.write(offered), HostIdentity.KIND, Map.of()));
                        return changed;
                    });
        } catch (VaultException ex) {
            throw new VaultLocked();
        }
        if (exists[0]) {
            throw new HostIdentityExists(host);
        }
        return HostIdentityKeepAnswer.builder().build();
    }

    /**
     * Reads a host's identity whole, which is never read from a host's vault.
     *
     * @param call The host.
     * @return The identity, its private halves included.
     */
    HostIdentityReadAnswer read(final Call<HostIdentityReadRequest> call) {
        personOnly(Operation.HOST_IDENTITY_READ, call.caller());
        final String host = host(call.request().host());
        if (vault.isHostVault()) {
            throw new HostIdentityNotReadOnAHost();
        }
        return HostIdentityReadAnswer.builder().identity(identity(kept(host))).build();
    }

    /**
     * Reads a host's identity without any private half.
     *
     * @param call The host.
     * @return The identity's public halves.
     */
    HostIdentityPublicAnswer publicHalves(final Call<HostIdentityPublicRequest> call) {
        personOnly(Operation.HOST_IDENTITY_PUBLIC, call.caller());
        final String host = host(call.request().host());
        return HostIdentityPublicAnswer.builder()
                .identity(identity(HostIdentity.publicOnly(kept(host))))
                .build();
    }

    /**
     * Names the hosts whose identity the vault keeps.
     *
     * @param call The call.
     * @return The hosts, sorted.
     */
    HostIdentitiesAnswer hosts(final Call<HostIdentitiesRequest> call) {
        personOnly(Operation.HOST_IDENTITIES, call.caller());
        return HostIdentitiesAnswer.builder()
                .hosts(
                        entries().keySet().stream()
                                .filter(name -> name.startsWith(VaultNames.HOST_IDENTITY_PREFIX))
                                .map(
                                        name ->
                                                name.substring(
                                                        VaultNames.HOST_IDENTITY_PREFIX.length()))
                                .sorted()
                                .toList())
                .build();
    }

    /**
     * Refuses a call that came in on a task's socket, which never reaches a host's identity
     * whatever its list says: the person's own socket alone does.
     */
    private static void personOnly(final Operation operation, final Caller caller) {
        if (!(caller instanceof Caller.Owner)) {
            throw MethodNotFound.of(operation);
        }
    }

    /** The host a call names, as its card names it. */
    private static String host(final String host) {
        if (!HostIdentity.validHost(host)) {
            throw new InvalidParameter("host");
        }
        return host;
    }

    /**
     * Refuses an identity that holds a member it does not have, named by the object it lies in: its
     * own name is the caller's text, never answered back.
     *
     * @param unknown The places of the objects that hold one, as the call was read.
     */
    private static void requireKnown(final List<String> unknown) {
        for (final String place : unknown) {
            if (place.startsWith("identity")) {
                throw new InvalidParameter(place + ": an unknown field");
            }
        }
    }

    /** What opens the vault without asking anybody, or the vault's locked error. */
    private VaultFile.Opener opener() {
        if (!vault.exists()) {
            throw new VaultLocked();
        }
        return context.opener().orElseThrow(VaultLocked::new);
    }

    /** Everything the vault holds, or the vault's locked error when it does not open. */
    private Map<String, VaultEntry> entries() {
        final VaultFile.Opener opener = opener();
        try {
            return vault.read(opener);
        } catch (VaultException ex) {
            throw new VaultLocked();
        }
    }

    /** A host's kept identity, its fields checked again. */
    private Map<String, Object> kept(final String host) {
        final VaultEntry entry = entries().get(HostIdentity.entryName(host));
        if (entry == null) {
            throw new HostIdentityUnknown(host);
        }
        try {
            // Checked whole when it was kept: its fields again, and no key derived.
            return HostIdentity.checkedAsKept(
                    Json.parseExact(entry.value()), host, HostIdentity.centralOrigin(context));
        } catch (HostIdentity.Refused ex) {
            throw new Failed(
                    "the kept identity of "
                            + host
                            + " does not hold at "
                            + ex.field()
                            + "; keep it again with replace");
        } catch (RuntimeException ex) {
            throw new Failed(
                    "the kept identity of " + host + " does not read; keep it again with replace");
        }
    }

    /** The identity as the contract carries it, read from the checked document the vault keeps. */
    private static org.fuin.porelo.contracts.daemon.vault.HostIdentity identity(
            final Map<String, Object> checked) {
        return org.fuin.porelo.contracts.daemon.vault.HostIdentity.read(checked).orThrow();
    }

    private static boolean onlyAdds(final VaultEntry kept, final Map<String, Object> offered) {
        final Object stored;
        try {
            stored = Json.parseExact(kept.value());
        } catch (RuntimeException ex) {
            return false;
        }
        if (!(stored instanceof Map<?, ?> map)) {
            return false;
        }
        final Map<String, Object> value = new LinkedHashMap<>();
        map.forEach((field, each) -> value.put(String.valueOf(field), each));
        return HostIdentity.onlyAdds(value, offered);
    }
}
