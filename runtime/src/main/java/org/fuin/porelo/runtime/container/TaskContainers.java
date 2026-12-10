package org.fuin.porelo.runtime.container;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.runtime.ContainerSummary;

/**
 * The task containers on this machine: which there are and what state each is in.
 *
 * <p>A runtime that recognizes tasks lists a task only when its live id is the one Porelo recorded
 * when it created it, and answers for a task name with no record as for nothing.
 */
public interface TaskContainers {

    /**
     * Lists Porelo's task containers with the state the runtime reports for each.
     *
     * @return Summaries, running or not, in the runtime's own order.
     */
    List<ContainerSummary> poreloTasks();

    /**
     * Lists the containers shaped like a task, whether or not their id is the one Porelo recorded.
     *
     * @return Summaries, running or not, in the runtime's own order.
     */
    List<ContainerSummary> taskCandidates();

    /**
     * Lists the names of all containers Porelo created.
     *
     * @return Container names, running or not.
     */
    List<String> poreloContainers();

    /**
     * Lists all container identities in the runtime's order, failing if the inventory cannot be
     * read.
     *
     * @return Full ids and states from one query.
     */
    List<IdentityState> containerStates();

    /**
     * Asks the state of one container by the id recorded for it, whatever its current name.
     *
     * @param id The recorded container id.
     * @return Absence or a terminal state only when positively confirmed.
     */
    ContainerState stateOf(String id);

    /**
     * Returns the id of a container, if it exists.
     *
     * @param container Container name.
     * @return Container id, or empty; empty too for a task name with no record.
     */
    Optional<String> idOf(String container);

    /**
     * Lists the login containers on this machine, running or not, each with the value of one label.
     *
     * @param label The label naming whose login it is.
     * @return Each login container's name with that label's value, "" where it carries none.
     */
    Map<String, String> loginContainers(String label);
}
