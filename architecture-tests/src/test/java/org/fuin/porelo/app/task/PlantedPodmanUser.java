package org.fuin.porelo.app.task;

import org.fuin.porelo.app.base.PoreloContext;

/**
 * A task class that builds the container runtime itself, as none but the composition may; read only
 * by {@code PodmanDependentsTest}.
 */
public final class PlantedPodmanUser {

    private PlantedPodmanUser() {}

    /**
     * Builds a runtime over the context's runner.
     *
     * @param context The context.
     * @return The runtime, typed as nothing in particular.
     */
    public static Object reaches(final PoreloContext context) {
        return new org.fuin.porelo.runtime.Podman(context.runner());
    }
}
