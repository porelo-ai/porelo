package org.fuin.porelo.app.base;

import java.time.Duration;
import java.util.function.LongSupplier;
import org.fuin.porelo.app.account.VaultCache;
import org.fuin.porelo.app.account.VaultMemory;
import org.fuin.porelo.app.account.VaultOpening;
import org.jspecify.annotations.Nullable;

/**
 * What one process knows about opening its vaults: the passphrases a person typed, and what runs at
 * an opening and whether it ran.
 *
 * <p>A command or the daemon makes one with its context, and every copy of that context hands it
 * on, so a passphrase is asked once per process and vault file. Two sessions share nothing, so two
 * contexts built apart never see what the other was told.
 */
public final class VaultSession {

    /** What runs at an opening, or {@code null} for nothing. */
    private final PoreloContext.@Nullable OpenedVault hook;

    /** What was typed and done, by vault file. */
    private final VaultMemory memory;

    /** Creates a session that runs nothing at an opening. */
    public VaultSession() {
        this(null, VaultMemory.RETRY_EVERY, System::nanoTime);
    }

    /**
     * Creates a session.
     *
     * @param hook What runs when a vault is opened, or {@code null} for nothing.
     * @param retryEvery How long a failed run waits before it is run again.
     * @param nanos A monotonic clock in nanoseconds, {@code System::nanoTime} outside a test.
     */
    public VaultSession(
            final PoreloContext.@Nullable OpenedVault hook,
            final Duration retryEvery,
            final LongSupplier nanos) {
        this.hook = hook;
        this.memory = new VaultMemory(retryEvery, nanos);
    }

    /**
     * Creates a session that runs the given hook at an opening, a failed run again after a minute.
     *
     * @param hook What runs when a vault is opened.
     * @return The session.
     */
    public static VaultSession opening(final PoreloContext.OpenedVault hook) {
        return new VaultSession(hook, VaultMemory.RETRY_EVERY, System::nanoTime);
    }

    /**
     * Returns a context as the given one, but holding this session in place of its own: for a test
     * that gives its context a hook, a retry period or a clock.
     *
     * @param like The context to take every other part from.
     * @return The context, sharing nothing about opening with the one given.
     */
    public PoreloContext heldBy(final PoreloContext like) {
        return new PoreloContext(
                like.runner(),
                like.paths(),
                like.exec(),
                like.environment(),
                like.recognizesTasks(),
                like.prompt(),
                like.input(),
                like.machineName(),
                like.hostVault(),
                like.accountSettings(),
                this,
                like.runtimes(),
                like.enforcements(),
                new VaultCache(),
                like.projectReader(),
                like.execWays());
    }

    /** Returns what opens the vault of a context that holds this session. */
    VaultOpening openingOf(final PoreloContext context) {
        final PoreloContext.OpenedVault runs = hook;
        return new VaultOpening(
                context,
                context.prompt(),
                context.hostVault(),
                memory,
                runs == null ? null : opener -> runs.opened(context, opener));
    }

    /** Forgets every passphrase typed in this session, zeroing each. */
    public void forgetAll() {
        memory.forgetAll();
    }
}
