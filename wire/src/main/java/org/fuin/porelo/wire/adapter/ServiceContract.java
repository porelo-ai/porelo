package org.fuin.porelo.wire.adapter;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * A service contract as data: its name, the varlink contract and version that serve it, and every
 * function it knows, each mandatory or optional and mapped to the methods it covers.
 *
 * <p>An adapter's describe names the functions it serves; Porelo checks them against this before
 * any call, and calls a function only an adapter that named it.
 *
 * @param name How Porelo and a credential name the service ("review", "build").
 * @param contract The contract's name, as the varlink interface carries it ("Review", "Build").
 * @param version The contract's version.
 * @param functions Every function the contract knows, in a fixed order.
 */
public record ServiceContract(String name, String contract, int version, List<Function> functions) {

    /**
     * Checks the parts and copies the function list.
     *
     * @param name The service's name.
     * @param contract The contract's name.
     * @param version The version.
     * @param functions The functions.
     */
    public ServiceContract {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(contract, "contract");
        functions = List.copyOf(functions);
    }

    /**
     * Returns the contract a service name stands for.
     *
     * @param known The contracts a kit speaks.
     * @param name The service's name as a describe gives it.
     * @return The contract, or empty for a service the kit does not know.
     */
    public static Optional<ServiceContract> named(
            final List<ServiceContract> known, final String name) {
        return known.stream().filter(contract -> contract.name().equals(name)).findFirst();
    }

    /**
     * Returns the varlink interface that serves this contract.
     *
     * @return {@code org.fuin.porelo.<contract><version>}.
     */
    public String varlinkInterface() {
        return "org.fuin.porelo." + contract + version;
    }

    /**
     * Returns a method's fully qualified name.
     *
     * @param method The method's short name.
     * @return The name on the wire.
     */
    public String method(final String method) {
        return varlinkInterface() + "." + method;
    }

    /**
     * Returns the names of the functions an adapter must serve.
     *
     * @return The mandatory functions.
     */
    public Set<String> mandatory() {
        return functions.stream()
                .filter(Function::mandatory)
                .map(Function::name)
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * Tells whether the contract knows a function.
     *
     * @param function The function's name.
     * @return Whether it is one of {@link #functions()}.
     */
    public boolean knows(final String function) {
        return functions.stream().anyMatch(known -> known.name().equals(function));
    }

    /**
     * One function of a contract.
     *
     * @param name Its name as a describe spells it.
     * @param mandatory Whether every adapter serving the service must serve it.
     * @param methods The contract's methods it covers, by short name.
     */
    public record Function(String name, boolean mandatory, List<String> methods) {

        /**
         * Copies the method list.
         *
         * @param name The name.
         * @param mandatory Whether mandatory.
         * @param methods The methods.
         */
        public Function {
            Objects.requireNonNull(name, "name");
            methods = List.copyOf(methods);
        }

        /**
         * Returns a function every adapter serving the service must serve.
         *
         * @param name Its name.
         * @param methods The methods it covers.
         * @return The function.
         */
        public static Function mandatory(final String name, final String... methods) {
            return new Function(name, true, List.of(methods));
        }

        /**
         * Returns a function an adapter may leave out.
         *
         * @param name Its name.
         * @param methods The methods it covers.
         * @return The function.
         */
        public static Function optional(final String name, final String... methods) {
            return new Function(name, false, List.of(methods));
        }
    }
}
