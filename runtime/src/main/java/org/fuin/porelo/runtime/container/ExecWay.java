package org.fuin.porelo.runtime.container;

/** How a command is run in a container that already runs. */
public enum ExecWay {

    /** The runtime's exec starts a command as the user it is told. */
    NAMES_USERS,

    /** The runtime's exec starts every command as the container's root, whatever is asked. */
    ROOT_ONLY,

    /** The runtime starts no command in a container that runs. */
    NONE
}
