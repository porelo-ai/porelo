package org.fuin.porelo.agent.api;

/**
 * A provider is refused because its address holds user information.
 *
 * <p>Its message never repeats the address. It carries the provider's name, so that a refused file
 * can be named and keeps its name.
 */
public class AddressRefused extends AgentException {

    private static final long serialVersionUID = 1L;

    /** The provider's name as declared. */
    private final String name;

    /**
     * Constructor.
     *
     * @param name The provider's name as declared, {@code ""} when it declares none.
     * @param message What is wrong and what to do, without the address.
     */
    public AddressRefused(String name, String message) {
        super(message);
        this.name = name;
    }

    /**
     * Returns the provider's name.
     *
     * @return The name as declared, {@code ""} when it declares none.
     */
    public String name() {
        return name;
    }
}
