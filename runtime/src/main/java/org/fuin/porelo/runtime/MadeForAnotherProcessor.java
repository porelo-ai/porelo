package org.fuin.porelo.runtime;

/**
 * An image a task's image would be built from is not made for this machine's processor, or podman
 * does not say which one it is made for. Its message says it whole, so nobody adds advice to it.
 */
public final class MadeForAnotherProcessor extends ContainerException {

    private static final long serialVersionUID = 1L;

    /**
     * Constructor with message.
     *
     * @param message The image, its architecture and the machine's.
     */
    MadeForAnotherProcessor(final String message) {
        super(message);
    }
}
