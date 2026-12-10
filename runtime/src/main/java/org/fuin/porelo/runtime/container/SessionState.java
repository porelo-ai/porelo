package org.fuin.porelo.runtime.container;

/** What Porelo's tmux server says about a task's session. */
public enum SessionState {
    /** A window of the session lives. */
    ALIVE,
    /** tmux has no such session, or no server at all. */
    GONE,
    /** The question could not be put or was not answered. */
    UNKNOWN
}
