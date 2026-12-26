package org.fuin.porelo.app.base;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.vault.KernelKeyring;
import org.fuin.porelo.vault.VaultException;

/** Keeps a host vault's share in the account's kernel keyring, which no other account can read. */
public final class KernelHostShare implements HostVaultOwner.Keeper {

    /** The length of 32 bytes in base64. */
    private static final int SHARE_LENGTH = 44;

    /** The length of a SHA-256 digest in hexadecimal. */
    private static final int IDENTITY_LENGTH = 64;

    private static final int PATH_AT = SHARE_LENGTH + IDENTITY_LENGTH;

    private final KernelKeyring keyring;

    /**
     * Uses the entry of these paths' vault.
     *
     * @param paths Where this machine keeps things.
     */
    public KernelHostShare(final PoreloPaths paths) {
        keyring = new KernelKeyring(paths.vault().hostShareKeyringKey());
    }

    @Override
    public void keep(final Kept share) {
        final byte[] encoded = Base64.getEncoder().encode(share.share());
        final char[] entry = new char[PATH_AT + share.path().length()];
        try {
            if (encoded.length != SHARE_LENGTH || share.identity().length() != IDENTITY_LENGTH) {
                throw new VaultException("A host vault share is 32 bytes with a keyslot's digest");
            }
            if (PATH_AT + share.path().getBytes(StandardCharsets.UTF_8).length
                    > KernelKeyring.MOST) {
                throw new VaultException("The vault's path is too long to be kept with its share");
            }
            for (int at = 0; at < encoded.length; at++) {
                entry[at] = (char) encoded[at];
            }
            share.identity().getChars(0, IDENTITY_LENGTH, entry, SHARE_LENGTH);
            share.path().getChars(0, share.path().length(), entry, PATH_AT);
            keyring.store(entry);
        } finally {
            Arrays.fill(encoded, (byte) 0);
            Arrays.fill(entry, '\0');
        }
    }

    @Override
    public Optional<Kept> held() {
        return keyring.read().map(KernelHostShare::decoded);
    }

    private static Kept decoded(final char[] entry) {
        final byte[] encoded = new byte[SHARE_LENGTH];
        try {
            if (entry.length <= PATH_AT) {
                throw new VaultException("The keyring entry holds no host vault share");
            }
            for (int at = 0; at < SHARE_LENGTH; at++) {
                encoded[at] = (byte) entry[at];
            }
            return new Kept(
                    new String(entry, PATH_AT, entry.length - PATH_AT),
                    new String(entry, SHARE_LENGTH, IDENTITY_LENGTH),
                    Base64.getDecoder().decode(encoded));
        } catch (final IllegalArgumentException ex) {
            throw new VaultException("The keyring entry holds no host vault share", ex);
        } finally {
            Arrays.fill(encoded, (byte) 0);
            Arrays.fill(entry, '\0');
        }
    }

    /**
     * Tells whether anything is kept, without checking it against the vault.
     *
     * @return Whether the entry is there.
     */
    public boolean holds() {
        final Optional<char[]> entry = keyring.read();
        entry.ifPresent(value -> Arrays.fill(value, '\0'));
        return entry.isPresent();
    }

    @Override
    public KernelKeyring.Forgotten forget() {
        return keyring.forget();
    }
}
