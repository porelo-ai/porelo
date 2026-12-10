package org.fuin.porelo.runtime;

import org.fuin.porelo.runtime.container.RuntimeFactory;

/** The container runtimes a test outside the runtime hands its context. */
public final class TestRuntimes {

    /**
     * Podman over the context's own runner: for a test that pins what is asked of podman, its
     * answers given by that runner.
     */
    public static final RuntimeFactory PODMAN = Podman::of;

    private TestRuntimes() {}
}
