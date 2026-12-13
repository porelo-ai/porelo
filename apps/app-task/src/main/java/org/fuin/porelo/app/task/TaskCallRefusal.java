package org.fuin.porelo.app.task;

/** Why a call on a task's socket is refused before its method runs, each answered by its error. */
public sealed interface TaskCallRefusal {

    /**
     * The task named is not the caller's own.
     *
     * @param task The task named.
     * @param parent Its recorded parent, {@code ""} when none is known.
     */
    record NotItsOwn(String task, String parent) implements TaskCallRefusal {}

    /**
     * The project named is not the caller's, or the answer names other projects.
     *
     * @param project The project named, {@code ""} for a reading held whole.
     * @param own The caller's project.
     */
    record ProjectNotItsOwn(String project, String own) implements TaskCallRefusal {}

    /** No gate push the caller may read is waiting under the name. */
    record NoSuchPush() implements TaskCallRefusal {}

    /** The base named is no commit of the caller's own push's history. */
    record AgainstRefused() implements TaskCallRefusal {}
}
