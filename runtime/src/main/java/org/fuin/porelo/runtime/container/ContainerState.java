package org.fuin.porelo.runtime.container;

/** What inspection confirms about a particular container identity. */
public enum ContainerState {
    /** Inspection explicitly reported no such container. */
    ABSENT,
    /** The runtime reported exited, stopped or created. */
    TERMINAL,
    /** It may still run: a live, transitional, unknown or unreadable state. */
    UNCONFIRMED
}
