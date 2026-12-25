package org.fuin.porelo.app.kernel;

/**
 * Starts one of the daemon's long-lived background passes - following projects, measuring
 * upstreams, moving mail, watching what agents do.
 *
 * <p><strong>On a platform thread of its own, never a virtual one.</strong> Virtual threads share a
 * few carrier threads - as many as the machine has CPUs - with every call on the daemon's socket. A
 * pass that blocks in a native call pins its carrier, and on a two-CPU machine two such passes
 * would leave no carrier at all. A pass lives as long as the daemon and there are few of them, so a
 * thread each costs nothing; what it buys is that no pass can hold up another virtual thread.
 */
public final class BackgroundPass {

    private BackgroundPass() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Starts a pass.
     *
     * @param name The thread's name, which a thread dump shows.
     * @param pass What it does.
     * @return The thread.
     */
    public static Thread start(final String name, final Runnable pass) {
        return Thread.ofPlatform().daemon().name(name).start(pass);
    }
}
