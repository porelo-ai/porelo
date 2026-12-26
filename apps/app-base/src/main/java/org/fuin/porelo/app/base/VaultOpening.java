package org.fuin.porelo.app.base;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.fuin.porelo.app.account.HostVaultAccess;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.account.VaultShare;
import org.fuin.porelo.core.process.ProgramLog;
import org.fuin.porelo.vault.KernelKeyring;
import org.fuin.porelo.vault.PassphraseSource;
import org.fuin.porelo.vault.PassphraseTiers;
import org.fuin.porelo.vault.VaultException;
import org.fuin.porelo.vault.VaultFile;

/**
 * Opens a context's vault: built per call, it takes the prompt, the paths and the host vault from
 * the context and what this process knows from the context's {@link VaultSession}, so a copy of the
 * context with another prompt or host vault owner keeps what was typed.
 */
final class VaultOpening {

    /**
     * How often a wrong passphrase is asked again before the command refuses as it would without a
     * terminal. A bound on a person's guesses, so it follows no factor.
     */
    static final int TRIES = 3;

    /** The context whose vault is opened. */
    private final PoreloContext context;

    /** What the context's process knows. */
    private final VaultSession session;

    /** The vault file, by its absolute path, as the session knows it. */
    private final Path file;

    VaultOpening(final PoreloContext context) {
        this.context = context;
        this.session = context.vaultSession();
        this.file = context.paths().vault().vaultFile().toAbsolutePath();
    }

    private VaultFile vault() {
        return context.vault();
    }

    /** As {@link PoreloContext#requirePassphraseSlot()}. */
    void requirePassphraseSlot() {
        if (vault().exists() && !vault().hasPassphrase()) {
            throw new VaultException(
                    vault().isHostVault()
                            ? "This vault has no passphrase slot; use 'porelo host unlock <host>'"
                            : "This vault has no passphrase slot; unlock it with an enrolled device");
        }
    }

    /** As {@link PoreloContext#requireOpener(PassphraseSource...)}. */
    VaultFile.Opener requireOpener(final PassphraseSource... sources) {
        return checked(
                        opening(
                                () -> {
                                    final List<PassphraseSource> tiers =
                                            new ArrayList<>(Arrays.asList(sources));
                                    tiers.add(
                                            () ->
                                                    Optional.ofNullable(
                                                            context.prompt()
                                                                    .ask("Vault passphrase: ")));
                                    final char[] answer = new PassphraseTiers(tiers).require();
                                    final var opened = VaultFile.Opener.passphrase(answer);
                                    if (vault().exists()) {
                                        vault().read(opened);
                                        session.keep(file, answer);
                                    }
                                    return Optional.of(opened);
                                }))
                .orElseThrow(() -> new VaultException("No vault opener is available"));
    }

    private Optional<VaultFile.Opener> opening(final Supplier<Optional<VaultFile.Opener>> ask) {
        final var held = opener();
        if (held.isPresent()) {
            return held;
        }
        requirePassphraseSlot();
        return ask.get();
    }

    /** As {@link PoreloContext#opener()}. */
    Optional<VaultFile.Opener> opener() {
        return checked(whatOpens());
    }

    /** As {@link PoreloContext#openerWithoutMoving()}. */
    Optional<VaultFile.Opener> openerWithoutMoving() {
        return whatOpens();
    }

    private Optional<VaultFile.Opener> checked(final Optional<VaultFile.Opener> opener) {
        final PoreloContext.OpenedVault hook = session.hook();
        if (hook == null) {
            return opener;
        }
        if (opener.isEmpty()) {
            // Shut again: its next opening is looked at anew.
            session.shut(file);
            return opener;
        }
        if (session.done(file)) {
            return opener;
        }
        final ReentrantLock lock = session.lock(file);
        if (lock.isHeldByCurrentThread()) {
            // What the hook itself asks of this context.
            return opener;
        }
        // One thread moves, and the others wait: nothing is answered from the old names meanwhile.
        lock.lock();
        try {
            if (session.done(file) || !vault().exists() || session.waiting(file)) {
                return opener;
            }
            boolean done = false;
            try {
                done = hook.opened(context, opener.get());
            } catch (RuntimeException ex) {
                ProgramLog.failed(
                        "porelo: the old forge entries in the vault were not moved ("
                                + ex.getClass().getSimpleName()
                                + "); they are looked at again at a later opening",
                        "the old forge entries in the vault were not moved",
                        ex);
            }
            session.ran(file, done);
        } finally {
            lock.unlock();
        }
        return opener;
    }

    private Optional<VaultFile.Opener> whatOpens() {
        if (vault().isHostVault()) {
            final HostVaultAccess hostVault = context.hostVault();
            return hostVault.isOpen()
                    ? Optional.of(VaultFile.Opener.keptShare(hostVault::share))
                    : Optional.empty();
        }
        if (session.knows(file) && (!vault().exists() || vault().hasPassphrase())) {
            final char[] asked = session.asked(file);
            if (asked != null) {
                return Optional.of(VaultFile.Opener.passphrase(asked));
            }
        }
        final Optional<char[]> passphrase =
                new PassphraseTiers(KernelKeyring.source(context.paths().vault().vaultKeyringKey()))
                        .passphrase();
        if (passphrase.isPresent() && (!vault().exists() || vault().hasPassphrase())) {
            return Optional.of(VaultFile.Opener.passphrase(passphrase.get()));
        }
        return VaultShare.held(context.paths().vault().vaultShareKeyringKey())
                .map(VaultFile.Opener::share);
    }

    /** As {@link PoreloContext#openerAsking(boolean, PrintWriter)}. */
    Optional<VaultFile.Opener> openerAsking(final boolean unlock, final PrintWriter err) {
        try {
            return checked(
                    opening(() -> vault().exists() ? askOpener(unlock, err) : Optional.empty()));
        } catch (final VaultException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return Optional.empty();
        }
    }

    private Optional<VaultFile.Opener> askOpener(final boolean unlock, final PrintWriter err) {
        final String shown =
                unlock
                        ? "Vault passphrase (unlocks it as 'porelo vault unlock' does): "
                        : "Vault passphrase (for this command only): ";
        for (int tried = 0; tried < TRIES; tried++) {
            final char[] answer = context.prompt().ask(shown);
            if (answer == null) {
                return Optional.empty();
            }
            final boolean opens;
            try {
                opens = vault().accepts(answer);
            } catch (final VaultException ex) {
                err.println("porelo: " + ex.getMessage());
                err.flush();
                return Optional.empty();
            }
            if (opens) {
                if (unlock && KernelKeyring.available()) {
                    try {
                        // Until reboot, as 'vault unlock' without --for: the broker spends the
                        // tokens for the task's life, and the daemon and later sessions find it
                        // there.
                        new KernelKeyring(context.paths().vault().vaultKeyringKey())
                                .store(answer, null);
                    } catch (final VaultException ex) {
                        err.println(
                                "porelo: the vault opens, but the passphrase could not be kept: "
                                        + ex.getMessage());
                        err.flush();
                    }
                }
                session.keep(file, answer);
                return Optional.of(VaultFile.Opener.passphrase(answer));
            }
            err.println("porelo: that passphrase does not open " + vault().path());
            err.flush();
        }
        return Optional.empty();
    }

    /** As {@link PoreloContext#openIfShut(boolean, boolean, PrintWriter)}. */
    void openIfShut(final boolean needed, final boolean unlock, final PrintWriter err) {
        if (!needed || !vault().exists()) {
            return;
        }
        // A kept passphrase that no longer opens the vault - changed elsewhere, or a vault replaced
        // - is dropped and asked again, rather than every command failing in words that read like
        // a damaged vault. At a terminal only: checking costs one key derivation, and only a
        // person there can be asked again.
        if (Offer.atTerminal()
                && !session.knows(file)
                && KernelKeyring.available()
                && stale(
                        new PassphraseTiers(
                                        KernelKeyring.source(
                                                context.paths().vault().vaultKeyringKey()))
                                .passphrase(),
                        typed -> vault().accepts(typed))) {
            new KernelKeyring(context.paths().vault().vaultKeyringKey()).forget();
            err.println(
                    "porelo: the passphrase kept in this account's keyring no longer opens "
                            + vault().path()
                            + "; it was dropped");
            err.flush();
        }
        if (opener().isEmpty()) {
            openerAsking(unlock, err);
        }
    }

    /** As {@link PoreloContext#stale}. */
    static boolean stale(final Optional<char[]> kept, final Predicate<char[]> accepts) {
        if (kept.isEmpty()) {
            return false;
        }
        try {
            return !accepts.test(kept.get());
        } catch (final RuntimeException ex) {
            return false;
        } finally {
            Arrays.fill(kept.get(), '\0');
        }
    }

    /** As {@link PoreloContext#forgetTyped()}. */
    void forgetTyped() {
        session.forget(file);
    }
}
