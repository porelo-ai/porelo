package org.fuin.porelo.runtime.container;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.runtime.ContainerDescription;
import org.fuin.porelo.runtime.ContainerSummary;
import org.jspecify.annotations.Nullable;

/**
 * The task containers on this machine: which there are, what state each is in, and making,
 * starting, stopping and removing them.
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

    /**
     * Creates a container without starting it.
     *
     * @param description What to create.
     * @return Container id.
     */
    String create(ContainerDescription description);

    /**
     * Starts a created container.
     *
     * @param container Container name.
     */
    void start(String container);

    /**
     * Stops a container, giving it the stop grace under the machine's factor before it is killed.
     *
     * @param container Container name.
     * @return {@code true} if the runtime stopped it.
     */
    boolean stop(String container);

    /**
     * Removes a stopped container; one that is already gone is the outcome asked for.
     *
     * @param container Container name.
     * @return {@code null} when it is gone, else why the runtime refused, in Porelo's words.
     */
    @Nullable String remove(String container);

    /**
     * Removes a container, running or not.
     *
     * @param container Container name.
     * @return {@code null} when it is gone, else why the runtime refused, in Porelo's words.
     */
    @Nullable String forceRemove(String container);

    /**
     * Tells whether a container runs: a stopped one, or one that is not there, does not.
     *
     * @param container Container name.
     * @return {@code true} while it runs.
     */
    boolean running(String container);
}
