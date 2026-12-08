package org.fuin.porelo.app.task;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;

/**
 * What a start takes back when it ends without handing its task on: the actions its steps added,
 * run once, the last added first.
 *
 * <p>Each action is best effort: a failing one does not stop the others, and the first failure is
 * thrown after the last has run.
 */
final class LaunchUndo {

    private final Deque<Runnable> actions = new ArrayDeque<>();

    /**
     * Adds an action to run when the start is taken back.
     *
     * @param action The action; it is safe to run after the code that made what it takes back ran
     *     its own undo.
     */
    void add(final Runnable action) {
        actions.push(Objects.requireNonNull(action, "action"));
    }

    /** Runs what was added, last first, and forgets it, so a second run does nothing. */
    void run() {
        RuntimeException first = null;
        while (!actions.isEmpty()) {
            final Runnable action = actions.pop();
            try {
                action.run();
            } catch (RuntimeException ex) {
                if (first == null) {
                    first = ex;
                } else {
                    first.addSuppressed(ex);
                }
            }
        }
        if (first != null) {
            throw first;
        }
    }
}
