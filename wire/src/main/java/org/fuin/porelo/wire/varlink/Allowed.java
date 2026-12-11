package org.fuin.porelo.wire.varlink;

import java.util.Set;

/**
 * Which kinds of {@link Caller} a method answers.
 *
 * <p>Each value is a set of kinds. {@link Caller.Unknown} is in none of them: a caller its source
 * could not establish is never let through, whatever a method allows.
 */
public enum Allowed {

    /** Only the account that owns the server. */
    OWNER(Set.of(Caller.Owner.class)),

    /** Only a task, over the socket Porelo made for it. */
    TASK(Set.of(Caller.Task.class)),

    /** The owner or a task. */
    OWNER_OR_TASK(Set.of(Caller.Owner.class, Caller.Task.class));

    private final Set<Class<? extends Caller>> kinds;

    Allowed(final Set<Class<? extends Caller>> kinds) {
        this.kinds = kinds;
    }

    /**
     * Returns the kinds of caller this value lets through.
     *
     * @return The kinds, unmodifiable.
     */
    public Set<Class<? extends Caller>> kinds() {
        return kinds;
    }

    /**
     * Tells whether a caller is of a kind this value lets through.
     *
     * @param caller The caller its source established.
     * @return {@code true} if its kind is one of {@link #kinds()}.
     */
    public boolean admits(final Caller caller) {
        return kinds.contains(caller.getClass());
    }
}
