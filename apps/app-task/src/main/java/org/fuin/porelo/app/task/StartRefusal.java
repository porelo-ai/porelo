package org.fuin.porelo.app.task;

/**
 * Why a start ended without a task, each with the exit code the start answers: the one place that
 * code is written. The lines a person reads for one are made by {@link StartLines}.
 */
public enum StartRefusal {

    /** The options, names or values given cannot go together or are not allowed. */
    WRONG_USE(64),

    /** This machine is not set up for tasks yet. */
    NOT_SET_UP(69),

    /** The project file cannot be read, or the project refuses the start. */
    PROJECT_REFUSED(2),

    /** A task given work needs central's newest main, and this machine's copy is behind it. */
    CENTRAL_BEHIND(69),

    /** The repository's own settings or its image cannot be used for this start. */
    SETTINGS_REFUSED(64),

    /** The agent or provider asked for cannot run this start. */
    AGENT_REFUSED(2),

    /** This machine's podman, OpenSSH or commit hooks are below what a task needs. */
    MACHINE_UNSUPPORTED(69),

    /** The project's tool repositories cannot be matched to a credential or set up. */
    TOOL_SETTINGS_REFUSED(69),

    /** Another task already holds the container's name. */
    NAME_TAKEN(64),

    /** What an earlier start left behind under the name could not be deleted. */
    LEFTOVER_NOT_DELETED(70),

    /** The vault is shut and the start needs it open. */
    VAULT_LOCKED(69),

    /** The vault is shut and the task's messages or its shell are not allowed without it. */
    VAULT_NEEDED(77);

    private final int exitCode;

    StartRefusal(final int exitCode) {
        this.exitCode = exitCode;
    }

    /**
     * The exit code a start answers for this reason.
     *
     * @return The code, never {@code 0}.
     */
    public int exitCode() {
        return exitCode;
    }
}
