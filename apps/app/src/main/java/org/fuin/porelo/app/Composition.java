package org.fuin.porelo.app;

import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.HostForgeAddress;
import org.fuin.porelo.app.model.MadeCheckouts;
import org.fuin.porelo.core.project.file.ProjectReader;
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
     * @param paths The account's paths.
     * @return The reader that does so with each project.
     */
    public static ProjectReader reader(final PoreloPaths paths) {
        final HostForgeAddress forge = new HostForgeAddress();
        final MadeCheckouts made = new MadeCheckouts(paths::projects);
        return ProjectReader.placing(project -> made.placed(forge.placed(project)));
    }

    @Override
    public ContainerRuntime runtime(final RuntimeSettings settings) {
        return Podman.of(settings);
    }
}
