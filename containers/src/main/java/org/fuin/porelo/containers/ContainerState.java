package org.fuin.porelo.containers;

/** How far a task's container is. Each is reached once, and an ended one never starts again. */
public enum ContainerState {
    /** Podman made it, and its record is written. */
    RECORDED,
    /**
     * Its namespaces and limits are there and nothing of its image has run: where a network's rule
     * and copied files get their place.
     */
    PREPARED,
    /** Its program was started. */
    STARTED,
    /** Its program ended, or never came to run. */
    ENDED,
    /** Podman has it no more; its record goes next. */
    REMOVED
}
