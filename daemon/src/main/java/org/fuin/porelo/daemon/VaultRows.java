package org.fuin.porelo.daemon;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;
import org.fuin.porelo.app.account.ForgeFactsView;
import org.fuin.porelo.app.account.VaultReading;
import org.fuin.porelo.app.account.VaultShare;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.app.model.LeftDeployKeys;
import org.fuin.porelo.app.project.Clearing;
import org.fuin.porelo.app.vault.SshKeys;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.contracts.daemon.common.ClearedItem;
import org.fuin.porelo.contracts.daemon.common.CredentialHolder;
import org.fuin.porelo.contracts.daemon.common.CredentialInstance;
import org.fuin.porelo.contracts.daemon.common.MachineDeployKey;
import org.fuin.porelo.contracts.daemon.vault.CredentialAccount;
import org.fuin.porelo.contracts.daemon.vault.CredentialException;
import org.fuin.porelo.contracts.daemon.vault.CredentialRecord;
import org.fuin.porelo.contracts.daemon.vault.Destination;
import org.fuin.porelo.contracts.daemon.vault.Keyslot;
import org.fuin.porelo.contracts.daemon.vault.SshKey;
import org.fuin.porelo.core.credential.Credential;
import org.jspecify.annotations.Nullable;

/** The rows the vault's answers hold, each made from what the area keeps; none holds a secret. */
final class VaultRows {

    private VaultRows() {}

    /**
     * Returns a keyslot.
     *
     * <p>{@code self} is the one member the vault does not know: it is about this session, not
     * about the file. It is true for the slot whose share is the one currently held here, which is
     * what lets a list mark "this device".
     *
     * @param slot The slot.
     * @param context The machine.
     * @return Its row.
     */
    static Keyslot keyslot(final org.fuin.porelo.vault.Keyslot slot, final PoreloContext context) {
        final Optional<byte[]> held =
                context.vault().isHostVault()
                        ? context.hostVault().held()
                        : VaultShare.held(context.paths().vault().vaultShareKeyringKey());
        final boolean self;
        try {
            self =
                    !slot.recovery()
                            && held.isPresent()
                            && context.vault().takes(slot.id(), held.get());
        } finally {
            held.ifPresent(share -> Arrays.fill(share, (byte) 0));
        }
        return Keyslot.builder()
                .id(slot.id())
                .name(slot.name())
                .storage(slot.storage())
                .enrolled(slot.enrolled())
                .lastUsed(slot.lastUsed())
                .self(self)
                .recovery(slot.recovery())
                .build();
    }

    /** Every destination declared on this machine, the one in force of each name marked. */
    static List<Destination> destinations(final PoreloContext context) {
        return org.fuin.porelo.app.base.Destination.found(context.paths().xdg().data())
                .declared()
                .stream()
                .map(
                        declared ->
                                destination(
                                        declared.destination(),
                                        declared.file(),
                                        declared.packaged(),
                                        declared.inForce()))
                .toList();
    }

    /** One destination and the file it stands in. */
    static Destination destination(
            final org.fuin.porelo.app.base.Destination destination,
            final Path file,
            final boolean packaged,
            final boolean inForce) {
        return Destination.builder()
                .name(destination.name())
                .label(destination.label())
                .upstream(destination.upstream())
                .authHeader(destination.authHeader())
                .authPrefix(destination.authPrefix())
                .authQuery(orEmpty(destination.authQuery()))
                .file(file.toString())
                .packaged(packaged)
                .inForce(inForce)
                .build();
    }

    /** The name to show for a forge, or null where the installed adapters cannot be read. */
    private static @Nullable String forgeName(final PoreloContext context, final String address) {
        try {
            return ForgeFactsView.reused(context).displayName(address);
        } catch (final BuildReaderException ex) {
            return null;
        }
    }

    /** A credential's record and whether its value is there, never the value. */
    static CredentialRecord record(final PoreloContext context, final Credential record) {
        return record(context, record, context.vaultReading());
    }

    /** As {@link #record(PoreloContext, Credential)}, for one of several records of one answer. */
    static CredentialRecord record(
            final PoreloContext context, final Credential record, final VaultReading reading) {
        final Credential.Scope exception = record.exception();
        final Credential.Account account = record.account();
        return CredentialRecord.builder()
                .id(record.id())
                .instance(instance(record.instance()))
                .forgeName(forgeName(context, record.instance().address()))
                .exception(
                        exception == null
                                ? null
                                : CredentialException.builder()
                                        .service(exception.service())
                                        .functions(exception.functions())
                                        .build())
                .holder(
                        CredentialHolder.builder()
                                .kind(record.holder().kind())
                                .identity(record.holder().identity())
                                .build())
                .account(
                        account == null
                                ? null
                                : CredentialAccount.builder()
                                        .id(account.id())
                                        .login(account.login())
                                        .build())
                .kind(record.kind())
                .parameters(new TreeMap<>(record.parameters()))
                .carried(record.carried().keySet().stream().sorted().toList())
                .source(record.source().name())
                .location(record.location())
                .protected_(record.protectedHere())
                .present(new CredentialDeclarations(context).holdsValue(record, reading))
                .expires(record.expires())
                .confirmed(record.confirmed())
                .build();
    }

    /** A credential's instance. */
    static CredentialInstance instance(final Credential.Instance instance) {
        return CredentialInstance.builder()
                .adapter(instance.adapter())
                .address(instance.address())
                .path(instance.path())
                .build();
    }

    /** One thing a clearing looked at. */
    static ClearedItem cleared(final Clearing.Item item) {
        return ClearedItem.builder()
                .kind(item.kind())
                .what(item.what())
                .status(item.status().name())
                .why(item.why())
                .transport(item.transport())
                .project(item.project())
                .build();
    }

    /** A key a clearing leaves at a forge. */
    static MachineDeployKey left(final LeftDeployKeys.Key key) {
        return MachineDeployKey.builder()
                .credential(key.credential())
                .repository(key.repository())
                .upstream(key.upstream())
                .publicKey(key.publicKey())
                .fingerprint(key.fingerprint())
                .title(key.title())
                .writeAccess(key.writeAccess())
                .made(key.made())
                .build();
    }

    /** An SSH key of the account, described and never opened further than that. */
    static SshKey sshKey(final SshKeys.Key key) {
        return SshKey.builder()
                .path(key.path())
                .type(key.type())
                .fingerprint(key.fingerprint())
                .comment(key.comment())
                .encrypted(key.encrypted())
                .privateHalf(key.privateHalf())
                .usable(key.usable())
                .found(key.found().name())
                .obstacle(orEmpty(key.obstacle()))
                .publicKey(key.publicKey())
                .build();
    }

    private static String orEmpty(final @Nullable String text) {
        return text == null ? "" : text;
    }
}
