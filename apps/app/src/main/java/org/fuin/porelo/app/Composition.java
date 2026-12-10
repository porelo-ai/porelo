package org.fuin.porelo.app;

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

    @Override
    public ContainerRuntime runtime(final RuntimeSettings settings) {
        return Podman.of(settings);
    }
}
