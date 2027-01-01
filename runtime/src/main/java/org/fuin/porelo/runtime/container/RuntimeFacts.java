package org.fuin.porelo.runtime.container;

import java.util.Optional;
import java.util.Set;
import org.fuin.porelo.core.project.TaskRuntime;

/** What the container runtime on this machine is, and what it gives. */
public interface RuntimeFacts {

    /**
     * Names the kind of runtime.
     *
     * @return For example {@code podman}.
     */
    String kind();

    /**
     * Returns the runtime's version.
     *
     * @return The version it reports.
     */
    String version();

    /**
     * Returns the promises this runtime keeps for every task, which Porelo asks before a start.
     *
     * @return The guarantees.
     */
    Set<Guarantee> guarantees();

    /**
     * Says whether this runtime gives the containers it creates an SELinux label, asked anew each
     * time: the account's settings can take the labels off.
     *
     * @return {@code false} too where it could not be asked.
     */
    boolean selinuxLabels();

    /**
     * Says whether a container made for a runtime can have folders of this machine mounted. Where
     * it cannot, Porelo carries into it what a task is given, through {@link TaskFiles#carryIn}.
     *
     * @param runtime What the container is made for.
     * @return Whether it can.
     */
    boolean sharesFolders(TaskRuntime runtime);

    /**
     * Says why this runtime cannot keep Porelo's promises, if it cannot.
     *
     * @return The reason, or empty when it is supported.
     */
    Optional<String> unsupported();
}
