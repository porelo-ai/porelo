package org.fuin.porelo.runtime;

import java.nio.file.Path;
import org.fuin.porelo.runtime.container.TaskRestarts;

/**
 * Starts a stopped task's container again through podman, and copies out of it while it is stopped:
 * a stopped podman container keeps its id and its filesystem until it is removed.
 */
final class PodmanRestarts implements TaskRestarts {

    private final PodmanSettings settings;

    /**
     * Constructor with the settings of the runtime it acts for.
     *
     * @param settings The runtime's settings.
     */
    PodmanRestarts(final PodmanSettings settings) {
        this.settings = settings;
    }

    /**
     * Starts the stopped container again with {@code podman start}, as a first start does: in a
     * scope of its own and with Porelo's own network configuration.
     *
     * @param container Container name.
     */
    @Override
    public void startAgain(final String container) {
        new PodmanContainers(settings).start(container);
    }

    /**
     * Copies out with {@code podman cp}, which reads a stopped container's filesystem as well as a
     * running one's.
     *
     * @param container Container name.
     * @param source Path in the container.
     * @param target Path on the host.
     */
    @Override
    public void copyOut(final String container, final String source, final Path target) {
        new PodmanFiles(settings).copyFromOutside(container, source, target);
    }
}
