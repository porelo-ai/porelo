package org.fuin.porelo.runtime;

/** The container runtime could not be asked; no container's absence has been confirmed. */
public final class RuntimeUnreachable extends ContainerException {

    private static final long serialVersionUID = 1L;

    /**
     * Constructor with the runtime's diagnostic.
     *
     * @param message What could not be asked and what the runtime said.
     */
    public RuntimeUnreachable(final String message) {
        super(message);
    }

    /**
     * Constructor retaining the failure of the runtime query.
     *
     * @param message What could not be asked and what the runtime said.
     * @param cause The query's failure.
     */
    public RuntimeUnreachable(final String message, final Throwable cause) {
        super(message, cause);
    }
}
