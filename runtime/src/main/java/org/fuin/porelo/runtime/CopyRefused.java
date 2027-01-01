package org.fuin.porelo.runtime;

/**
 * Something is not copied out of a task, and asking again would change nothing: its image holds no
 * {@code tar}, or what came is no archive Porelo takes. The message holds nothing the task wrote.
 *
 * <p>Its own type, so that who looks again until a file is there stops looking.
 */
public final class CopyRefused extends ContainerException {

    private static final long serialVersionUID = 1L;

    /**
     * Constructor with message.
     *
     * @param message What was not copied and why.
     */
    public CopyRefused(final String message) {
        super(message);
    }
}
