package org.fuin.porelo.app.task;

import java.util.List;

/**
 * Why a task may not start the task it asks for over its socket: each reason with the fields the
 * contract's error names, so the daemon only spells it.
 */
public sealed interface ChildStartRefusal {

    /**
     * The task named is not the caller's own: the caller itself when its records are gone, or a
     * task another task or the person started.
     *
     * @param task The task.
     * @param parent The task its record names as its parent, "" when none.
     */
    record NotItsOwn(String task, String parent) implements ChildStartRefusal {}

    /**
     * The start carries a parameter only the person or the project's file may set.
     *
     * @param parameter Its name, the first in their natural order.
     */
    record ParameterNotAllowed(String parameter) implements ChildStartRefusal {}

    /** The caller's recorded parts do not read or do not hold the right to start. */
    record NoRightToStart() implements ChildStartRefusal {}

    /**
     * The child's parts break one of Porelo's start rules or exceed the caller's.
     *
     * @param rule The rule.
     * @param detail The part and its value.
     */
    record RuleBroken(String rule, String detail) implements ChildStartRefusal {}

    /**
     * The start names another project than the caller's.
     *
     * @param project The project named, "" when none.
     * @param own The caller's project.
     */
    record ProjectNotItsOwn(String project, String own) implements ChildStartRefusal {}

    /**
     * The start asks another mode than an unattended run.
     *
     * @param mode The mode sent, as it was sent.
     */
    record UnattendedOnly(String mode) implements ChildStartRefusal {}

    /** The start names no prompt, so its container would stay up with no run to end it. */
    record PromptRequired() implements ChildStartRefusal {}

    /**
     * The run's limit is below one minute.
     *
     * @param minutes The minutes asked.
     */
    record RunTooShort(int minutes) implements ChildStartRefusal {}

    /**
     * The run's limit is above what the project's file allows.
     *
     * @param minutes The minutes asked, or the default when none were.
     * @param limit The file's limit.
     */
    record RunTooLong(int minutes, int limit) implements ChildStartRefusal {}

    /**
     * Another start makes or brings back the same container now.
     *
     * @param task The container.
     */
    record AlreadyStarting(String task) implements ChildStartRefusal {}

    /**
     * A task brought back is asked with another agent or model than it was made with.
     *
     * @param task The task.
     * @param agent The agent it was made with, "" when none.
     * @param model The model it was made with, "" when none.
     */
    record MadeWithAnother(String task, String agent, String model) implements ChildStartRefusal {}

    /**
     * The agent and model the start runs with are not among those the file allows.
     *
     * @param agent The agent, "" when none.
     * @param model The model, "" when none.
     * @param allowed What the file allows, as it lists them.
     */
    record AgentNotAllowed(String agent, String model, List<String> allowed)
            implements ChildStartRefusal {
        /** Copies the list. */
        public AgentNotAllowed {
            allowed = List.copyOf(allowed);
        }
    }

    /** A task brought back is asked with other parts than it recorded. */
    record RightsChanged() implements ChildStartRefusal {}

    /**
     * The caller's running children and starts in flight already fill the file's limit.
     *
     * @param parent The caller.
     * @param running Its children running and its starts in flight, the one asked left out.
     * @param limit The file's limit.
     */
    record ChildLimitReached(String parent, int running, int limit) implements ChildStartRefusal {}
}
