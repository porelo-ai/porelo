package org.fuin.porelo.core.process;

/**
 * Which threads watch the sockets that virtual threads wait on.
 *
 * <p>The runtime's own choice on Linux is virtual threads. In a native image a wait for another
 * thread's class initialization, or for a contended monitor, spends the thread's park permit, so
 * one of them can lose its only wake-up while they start, and every connection it watches then
 * hangs until the process ends. Ordinary threads wait for a socket in the kernel, not parked.
 */
public final class SocketPollers {

    /** The runtime's setting, read once, when the first virtual thread waits on a socket. */
    static final String MODE = "jdk.pollerMode";

    private SocketPollers() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Has ordinary threads watch the sockets, unless the process was told otherwise. It is the
     * first call of a program's {@code main}: once a virtual thread waited on a socket it has no
     * effect.
     */
    public static void onOrdinaryThreads() {
        if (System.getProperty(MODE) == null) {
            System.setProperty(MODE, "1");
        }
    }
}
