package org.fuin.porelo.wire.adapter;

import java.io.Serial;
import java.util.Objects;

/**
 * An adapter does not serve the function a call needs; nothing was asked of the forge.
 *
 * <p>An adapter throws it from a method of a function it leaves out, and the contract carries it as
 * {@code NotSupported(function)}; Porelo throws it, naming the adapter, for a function the
 * adapter's describe does not name, before it calls.
 */
public final class FunctionNotSupported extends RuntimeException {

    @Serial private static final long serialVersionUID = 1L;

    /** The varlink error's short name in every service contract. */
    public static final String ERROR = "NotSupported";

    private final String function;

    /**
     * Names the function.
     *
     * @param function The function as the contract spells it.
     */
    public FunctionNotSupported(final String function) {
        super("The adapter does not serve the function " + Objects.requireNonNull(function));
        this.function = function;
    }

    /**
     * Names the function and the adapter that leaves it out.
     *
     * @param adapter The adapter's name.
     * @param service The service's name.
     * @param function The function as the contract spells it.
     */
    public FunctionNotSupported(final String adapter, final String service, final String function) {
        super(
                "The adapter "
                        + adapter
                        + " does not serve the function "
                        + function
                        + " of its "
                        + service
                        + " service");
        this.function = function;
    }

    /**
     * Returns the function.
     *
     * @return The function as the contract spells it.
     */
    public String function() {
        return function;
    }
}
