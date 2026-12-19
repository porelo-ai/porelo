package org.fuin.porelo.wire.varlink;

/**
 * Starts the threads a daemon serves on and runs its long-lived passes on: platform threads,
 * always.
 *
 * <p>Platform threads since a daemon answered no call for four minutes, the cause inferred - not
 * measured - as a lost wake-up of the threads that watch the sockets of virtual ones in a native
 * image.
 */
public final class ServingThreads {

    private ServingThreads() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Starts a platform daemon thread.
     *
     * @param name The thread's name, which a thread dump shows.
     * @param work What it does.
     * @return The thread.
     */
    public static Thread start(final String name, final Runnable work) {
        return Thread.ofPlatform().daemon().name(name).start(work);
    }
}
