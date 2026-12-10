package org.fuin.porelo.app.task;

import org.fuin.porelo.app.base.PoreloContext;

/**
 * A task class that reaches the container runtime through its context, never naming it, as no new
 * class may; read only by {@code PodmanDependentsTest}.
 */
public final class PlantedPodmanUser {

    private PlantedPodmanUser() {}

    /**
     * Asks the context for its runtime.
     *
     * @param context The context.
     * @return The runtime, typed as nothing in particular.
     */
    public static Object reaches(final PoreloContext context) {
        return context.podman();
    }
}
