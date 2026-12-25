package org.fuin.porelo.runtime.container;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.runtime.ContainerDescription;
import org.fuin.porelo.runtime.ContainerSummary;
import org.fuin.porelo.runtime.RuntimeUnreachable;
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
     * Lists Porelo's task containers with the state the runtime reports for each. A runtime that
     * cannot be asked throws {@link org.fuin.porelo.core.process.CommandException}.
     *
     * @return Summaries, running or not, in the order the containers were created.
     */
    List<ContainerSummary> poreloTasks();

    /**
     * Lists what {@link #poreloTasks()} lists, for a caller that asks again and again beside other
     * work: gives up after {@link #QUESTION_LIMIT}.
     *
     * @return Summaries, running or not, in the order the containers were created.
     */
    List<ContainerSummary> poreloTasksSoon();

    /**
     * Lists the containers shaped like a task, whether or not their id is the one Porelo recorded.
     * A runtime that cannot be asked throws {@link org.fuin.porelo.core.process.CommandException}.
     *
     * @return Summaries, running or not, in the order the containers were created.
     */
    List<ContainerSummary> taskCandidates();

    /**
     * Lists the names of all containers Porelo created. A runtime that cannot be asked throws
     * {@link org.fuin.porelo.core.process.CommandException}.
     *
     * @return Container names, running or not.
     */
    List<String> poreloContainers();

    /**
     * Lists all container identities in the order the containers were created, failing if the
     * inventory cannot be read. A runtime that cannot be asked throws {@link
     * org.fuin.porelo.core.process.CommandException}.
     *
     * @return Full ids and states from one query.
     */
    List<IdentityState> containerStates();

    /**
     * Asks the state of one container by the id recorded for it, whatever its current name. A
     * runtime that cannot be asked answers {@link ContainerState#UNCONFIRMED}.
     *
     * @param id The recorded container id.
     * @return Absence or a terminal state only when positively confirmed.
     */
    ContainerState stateOf(String id);

    /**
     * Returns the id of a container, if the runtime confirms it exists.
     *
     * @param container Container name.
     * @return Container id, or empty only for confirmed absence or a task name without a record.
     * @throws RuntimeUnreachable If the runtime cannot be asked or its answer gives no id.
     */
    Optional<String> idOf(String container);

    /**
     * Returns the image a container was made from, by name and id: every runtime knows it of its
     * own containers, whether or not it builds images.
     *
     * @param container Container name or id.
     * @return The image's name and id, or empty when the container is unknown.
     */
    Optional<String[]> imageOf(String container);

    /**
     * Lists the login containers on this machine, running or not, each with the value of one label.
     * A runtime that cannot be asked throws {@link org.fuin.porelo.core.process.CommandException}.
     *
     * @param label The label naming whose login it is.
     * @return Each login container's name with that label's value, "" where it carries none.
     */
    Map<String, String> loginContainers(String label);

    /**
     * Creates a container without starting it. A runtime that cannot be asked throws {@link
     * org.fuin.porelo.core.process.CommandException}.
     *
     * @param description What to create.
     * @return Container id.
     */
    String create(ContainerDescription description);

    /**
     * Starts a created container for the first time. A stopped container is started again only
     * through {@link TaskRestarts}, which a runtime may lack. A runtime that cannot be asked throws
     * {@link org.fuin.porelo.core.process.CommandException}.
     *
     * @param container Container name.
     */
    void start(String container);

    /**
     * Stops a container, giving it the stop grace under the machine's factor before it is killed. A
     * refused query answers {@code false}; a runtime that cannot be run throws {@link
     * org.fuin.porelo.core.process.CommandException}.
     *
     * @param container Container name.
     * @return {@code true} if the runtime stopped it.
     */
    boolean stop(String container);

    /**
     * Removes a stopped container; one that is already gone is the outcome asked for. A runtime
     * refusal is returned as a diagnostic; a runtime that cannot be run throws {@link
     * org.fuin.porelo.core.process.CommandException}.
     *
     * @param container Container name.
     * @return {@code null} when it is gone, else why the runtime refused, in Porelo's words.
     */
    @Nullable String remove(String container);

    /**
     * Removes a container, running or not. A runtime refusal is returned as a diagnostic; a runtime
     * that cannot be run throws {@link org.fuin.porelo.core.process.CommandException}.
     *
     * @param container Container name.
     * @return {@code null} when it is gone, else why the runtime refused, in Porelo's words.
     */
    @Nullable String forceRemove(String container);

    /**
     * How long one question about a run may take before it counts as unanswered, under the
     * machine's factor.
     */
    Duration QUESTION_LIMIT = Duration.ofSeconds(10);

    /**
     * Returns the mark of a container's current run, read so that it names that run alone: asked
     * twice around what binds it, and refused when the two answers differ. Never cached.
     *
     * @param container Container name.
     * @return The mark, or empty when the container does not run, does not exist, or is a task name
     *     without a record.
     * @throws RuntimeUnreachable If the runtime cannot be asked, does not answer within {@link
     *     #QUESTION_LIMIT}, or the run changed while it was read.
     */
    Optional<RunMark> markOf(String container);

    /**
     * Asks whether the run a mark names still goes on, within {@link #QUESTION_LIMIT}; never
     * cached. A container that does not exist has ended, told apart from a call that failed.
     *
     * @param mark A mark this runtime gave.
     * @return The answer; {@link RunAnswer#UNANSWERED} for a failed call or a timeout.
     */
    RunAnswer ask(RunMark mark);

    /**
     * Asks whether a container runs, by the mark of its current run.
     *
     * @param container Container name.
     * @return {@link RunAnswer#RUNS} when it has a run, {@link RunAnswer#ENDED} when it has none or
     *     does not exist, {@link RunAnswer#UNANSWERED} when the runtime could not be asked.
     */
    default RunAnswer runs(final String container) {
        try {
            return markOf(container).isPresent() ? RunAnswer.RUNS : RunAnswer.ENDED;
        } catch (final RuntimeUnreachable ex) {
            return RunAnswer.UNANSWERED;
        }
    }
}
