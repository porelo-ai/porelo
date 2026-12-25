package org.fuin.porelo.supervisor;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;

/**
 * Has the owners of connections looked up one after another, in the order they were asked for.
 *
 * <p>The socket tables are read for each, and there ({@link ProcNetTcp}) a lookup that has to wait
 * for its turn is refused after a moment, so a burst of a task's own connections would lose some.
 */
public final class LookupTurns {

    private final ReentrantLock turn = new ReentrantLock(true);

    private final Duration patience;

    private final Runnable late;

    /**
     * Constructor.
     *
     * @param patience How long a lookup waits for its turn; one that waits longer is refused.
     * @param late Told of each that is refused for it.
     */
    public LookupTurns(Duration patience, Runnable late) {
        this.patience = patience;
        this.late = late;
    }

    /**
     * Asks once it is this lookup's turn.
     *
     * @param lookup Looks the owner up and says whether the connection is admitted.
     * @return Its answer, or {@code false} when its turn did not come in time.
     */
    public boolean admits(BooleanSupplier lookup) {
        try {
            if (!turn.tryLock(patience.toNanos(), TimeUnit.NANOSECONDS)) {
                late.run();
                return false;
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
        try {
            return lookup.getAsBoolean();
        } finally {
            turn.unlock();
        }
    }

    /**
     * Returns a check of connections that takes its turn here.
     *
     * @param admission The check.
     * @return The same check, asked one after another.
     */
    public PortRelay.Admission of(PortRelay.Admission admission) {
        return client -> admits(() -> admission.admits(client));
    }
}
