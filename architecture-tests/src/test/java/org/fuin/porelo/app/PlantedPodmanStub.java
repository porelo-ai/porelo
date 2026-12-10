package org.fuin.porelo.app;

import org.fuin.porelo.testing.FakeCommandRunner;

/**
 * A test source file that stubs a Podman command fragment, as no file outside the frozen ones may;
 * the stub scan is shown to fail on it. It is never run.
 */
final class PlantedPodmanStub {

    private PlantedPodmanStub() {}

    static FakeCommandRunner runner() {
        return new FakeCommandRunner().answering("podman ps", "");
    }
}
