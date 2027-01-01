package org.fuin.porelo.runtime;

/**
 * Runs the whole contract of the files once more where podman reaches no file of the running
 * container, so that what is copied out is read inside it.
 */
class GvisorFilesTest extends PodmanFilesTest {

    @Override
    protected String runtime() {
        return GvisorContainer.PROGRAM;
    }
}
