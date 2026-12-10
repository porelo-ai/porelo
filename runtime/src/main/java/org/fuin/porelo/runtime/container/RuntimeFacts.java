package org.fuin.porelo.runtime.container;

import java.util.List;
import java.util.Optional;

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
     * Names the promises this runtime keeps for a task, each in a few words.
     *
     * @return The guarantees, in a fixed order.
     */
    List<String> guarantees();

    /**
     * Says why this runtime cannot keep Porelo's promises, if it cannot.
     *
     * @return The reason, or empty when it is supported.
     */
    Optional<String> unsupported();
}
