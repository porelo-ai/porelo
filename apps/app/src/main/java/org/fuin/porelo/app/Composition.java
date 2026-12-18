package org.fuin.porelo.app;

import java.util.function.UnaryOperator;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.HostForgeAddress;
import org.fuin.porelo.app.model.MadeCheckouts;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.runtime.Podman;
import org.fuin.porelo.runtime.container.ContainerRuntime;
import org.fuin.porelo.runtime.container.RuntimeFactory;
import org.fuin.porelo.runtime.container.RuntimeSettings;

/**
 * What the command line and the daemon hand their context: the one place outside the runtime that
 * names the container runtime Porelo runs on, and builds it with the context's settings.
 */
public final class Composition implements RuntimeFactory {

    /** The composition both programs hand their context. */
    public static final RuntimeFactory RUNTIMES = new Composition();

    private Composition() {}

    /**
     * Returns how both programs read a project on this machine: at its host's forge where this is a
     * host, and with the checkouts Porelo made here.
     *
     * @return What is done with each project read.
     */
    public static UnaryOperator<Project> placement() {
        final HostForgeAddress forge = new HostForgeAddress();
        final MadeCheckouts made = new MadeCheckouts(() -> PoreloPaths.current().projects());
        return project -> made.placed(forge.placed(project));
    }

    @Override
    public ContainerRuntime runtime(final RuntimeSettings settings) {
        return Podman.of(settings);
    }
}
