package org.fuin.porelo.supervisor;

import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Ends what takes too long: a blocked read, write or connect has no time limit of its own, so one
 * thread looks at every deadline and has the late ones ended.
 */
public final class Deadlines implements AutoCloseable {

    private final Set<Deadline> open = ConcurrentHashMap.newKeySet();

    private final Thread looking;

    /**
     * Starts looking.
     *
     * @param every How often.
     */
    public Deadlines(Duration every) {
        this.looking =
                Thread.ofPlatform()
                        .name("porelo-deadlines")
                        .daemon(true)
                        .start(
                                () -> {
                                    try {
                                        while (true) {
                                            Thread.sleep(every);
                                            open.forEach(Deadline::look);
                                        }
                                    } catch (InterruptedException ex) {
                                        // Closed.
                                    }
                                });
    }

    /**
     * Watches one thing.
     *
     * @param first How long it has at first.
     * @param late Ends it; must not block or throw.
     * @return Its deadline, to be closed with it.
     */
    public Deadline watch(Duration first, Runnable late) {
        final Deadline deadline = new Deadline(first, late);
        open.add(deadline);
        return deadline;
    }

    @Override
    public void close() {
        looking.interrupt();
    }

    /** When one thing is ended, unless it is given longer. */
    public final class Deadline implements AutoCloseable {

        private final Runnable late;

        private volatile long at;

        private Deadline(Duration first, Runnable late) {
            this.late = late;
            this.at = System.nanoTime() + first.toNanos();
        }

        /**
         * Gives it so long from now.
         *
         * @param limit How long.
         */
        public void in(Duration limit) {
            at = System.nanoTime() + limit.toNanos();
        }

        private void look() {
            if (System.nanoTime() - at > 0 && open.remove(this)) {
                late.run();
            }
        }

        @Override
        public void close() {
            open.remove(this);
        }
    }
}
