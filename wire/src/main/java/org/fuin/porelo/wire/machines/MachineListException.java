package org.fuin.porelo.wire.machines;

/** A machine list could not be read; the message says why in words a person can act on. */
public class MachineListException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Constructor with message.
     *
     * @param message What is wrong with the list.
     */
    public MachineListException(final String message) {
        super(message);
    }
}
