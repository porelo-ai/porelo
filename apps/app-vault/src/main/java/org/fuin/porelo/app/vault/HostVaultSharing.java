package org.fuin.porelo.app.vault;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.fuin.porelo.app.base.KernelHostShare;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.vault.KernelKeyring;
import org.fuin.porelo.vault.NotAHostVaultException;
import org.fuin.porelo.vault.VaultException;

/** Keeps a share only for the owned host vault and clears rejected access. */
public final class HostVaultSharing {
    /** The requested vault and encoded secret; diagnostics never include the share. */
    public record Request(Path vault, String share) {
        @Override
        public String toString() {
            return "host vault share request";
        }
    }

    /** The submitted share is not base64. */
    public static final class InvalidShare extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    private final Supplier<Path> owned;
    private final BooleanSupplier hostVault;
    private final Consumer<byte[]> keep;
    private final Runnable forget;

    /** Uses this context's vault and host-share owner. */
    public HostVaultSharing(PoreloContext context) {
        this(
                () -> context.vault().path(),
                () -> context.vault().isHostVault(),
                bytes -> context.hostVault().keep(bytes),
                () -> context.hostVault().forget());
    }

    HostVaultSharing(
            Supplier<Path> owned,
            BooleanSupplier hostVault,
            Consumer<byte[]> keep,
            Runnable forget) {
        this.owned = owned;
        this.hostVault = hostVault;
        this.keep = keep;
        this.forget = forget;
    }

    /** Verifies ownership before decoding; wipes the decoded share after every attempt. */
    public void keep(Request request) {
        boolean matches;
        try {
            matches = owns(owned.get(), request.vault());
        } catch (VaultException ex) {
            matches = false;
        }
        if (!matches)
            throw new VaultException(
                    "porelod owns a different vault; run it with the same PORELO_VAULT setting");
        final byte[] share;
        try {
            share = Base64.getDecoder().decode(request.share());
        } catch (IllegalArgumentException ex) {
            forget.run();
            throw new InvalidShare();
        }
        try {
            if (!hostVault.getAsBoolean()) throw new NotAHostVaultException();
            keep.accept(share);
        } catch (VaultException ex) {
            forget.run();
            throw ex;
        } finally {
            Arrays.fill(share, (byte) 0);
        }
    }

    /**
     * Says when a restart of porelod will shut the vault just opened, because the keyring holds no
     * share for it.
     *
     * @param context The machine.
     * @param err Where it is said, never where a command's answer goes.
     */
    static void warnWhenARestartShuts(PoreloContext context, java.io.PrintWriter err) {
        if (new KernelHostShare(context.paths()).holds()) return;
        final String reason = KernelKeyring.unavailable();
        err.println(
                "porelo: the kernel keyring does not hold the host vault's share"
                        + (reason.isEmpty() ? "" : ": " + reason)
                        + "; a restart of porelod will shut the vault");
        err.flush();
    }

    /** Compares existing vaults and their resolved parents without opening a vault. */
    public static boolean owns(Path owned, Path requested) {
        try {
            return location(owned).equals(location(requested));
        } catch (IOException ex) {
            throw new VaultException(
                    "Cannot resolve the vault path; check PORELO_VAULT and retry 'porelo vault"
                            + " lock'",
                    ex);
        }
    }

    private static Path location(Path path) throws IOException {
        final Path absolute = path.toAbsolutePath().normalize();
        if (Files.exists(absolute)) return absolute.toRealPath();
        final Path parent = absolute.getParent();
        return parent == null ? absolute : location(parent).resolve(absolute.getFileName());
    }
}
