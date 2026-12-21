package org.fuin.porelo.app.base;

/**
 * A role of this machine's container runtime that a runtime may lack, as Porelo names it when a
 * step that needs it is refused.
 */
public enum RuntimeRole {

    /** The role that builds, loads and removes task images. */
    IMAGES("image role", "it builds and holds no images of its own"),

    /** The role that tells a task's processes, through which Porelo enters a task's run. */
    PROCESSES("process role", "its tasks do not run as processes of this machine"),

    /** The role that tells what the runtime needs of this machine and where a task reaches it. */
    HOST("host role", "it has no host of its own on this machine");

    private final String role;

    private final String lack;

    RuntimeRole(final String role, final String lack) {
        this.role = role;
        this.lack = lack;
    }

    /**
     * Says that a step is refused for this role, naming it.
     *
     * @param what The step, as a person reads it, such as "a login".
     * @return One line, without Porelo's prefix.
     */
    public String refusal(final String what) {
        return what
                + " needs the container runtime's "
                + role
                + ", which this machine's runtime does not have: "
                + lack;
    }
}
