package org.fuin.porelo.app.vault;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * Whether the terminal of a detached login was closed: something was attached to its container, and
 * nothing has been for a while. A login nobody attached to yet is not one somebody left.
 */
final class LoginTerminal {

    /** How long nothing may be attached before the terminal counts as closed: one is made anew. */
    static final Duration ANEW = Duration.ofSeconds(2);

    private final long anew;

    private boolean seen;

    private @Nullable Long goneSince;

    /**
     * Constructor.
     *
     * @param anew How long nothing may be attached before the terminal counts as closed.
     */
    LoginTerminal(final Duration anew) {
        this.anew = anew.toNanos();
    }

    /**
     * Takes one look and says whether the terminal is closed.
     *
     * @param attached Whether something is attached now.
     * @param now When, as {@link System#nanoTime} says.
     * @return Whether it was attached once and has been gone for longer than one is made anew.
     */
    boolean closed(final boolean attached, final long now) {
        if (attached) {
            seen = true;
            goneSince = null;
            return false;
        }
        if (!seen) {
            return false;
        }
        if (goneSince == null) {
            goneSince = now;
        }
        return now - goneSince >= anew;
    }

    /**
     * Returns whether a process of this account is attached to a container's terminal.
     *
     * @param container The container.
     * @return {@code true} too where the processes cannot be listed: a login is never ended for
     *     what nobody could see.
     */
    static boolean attached(final String container) {
        try {
            final Optional<String> own = ProcessHandle.current().info().user();
            if (own.isEmpty()) {
                return true;
            }
            return ProcessHandle.allProcesses()
                    .map(ProcessHandle::info)
                    .filter(info -> info.user().equals(own))
                    .anyMatch(
                            info ->
                                    info.arguments()
                                            .map(List::of)
                                            .filter(each -> each.contains("attach"))
                                            .filter(each -> each.contains(container))
                                            .isPresent());
        } catch (final RuntimeException ex) {
            return true;
        }
    }
}
