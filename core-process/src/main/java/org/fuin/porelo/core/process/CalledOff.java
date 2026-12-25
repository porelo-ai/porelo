package org.fuin.porelo.core.process;

import org.jspecify.annotations.Nullable;

/**
 * Work was called off while it ran, its thread interrupted: whoever asked waits for it no more.
 *
 * <p>Being called off says nothing about what was asked, so it is never turned into an answer. A
 * catch that makes one of a failure hands the failure to {@link #passOn} first.
 */
public final class CalledOff extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Constructor.
     *
     * @param cause What the interrupt broke off, or {@code null}.
     */
    public CalledOff(final @Nullable Throwable cause) {
        super("the work was called off", cause);
    }

    /**
     * Tells whether a failure is no more than the work being called off.
     *
     * @param failure The failure.
     * @return Whether an interrupt is among its causes, or this thread is interrupted.
     */
    public static boolean is(final Throwable failure) {
        for (Throwable each = failure; each != null; each = each.getCause()) {
            if (each instanceof InterruptedException || each instanceof CalledOff) {
                return true;
            }
        }
        return Thread.currentThread().isInterrupted();
    }

    /**
     * Throws on what came of being called off, and returns for every other failure.
     *
     * @param failure The failure a caller is about to answer with.
     * @throws CalledOff When the work was called off.
     */
    public static void passOn(final Throwable failure) {
        if (is(failure)) {
            throw failure instanceof CalledOff already ? already : new CalledOff(failure);
        }
    }

    /**
     * Ends work whose thread was interrupted, which stays interrupted.
     *
     * @throws CalledOff When it was.
     */
    public static void check() {
        if (Thread.currentThread().isInterrupted()) {
            throw new CalledOff(null);
        }
    }
}
