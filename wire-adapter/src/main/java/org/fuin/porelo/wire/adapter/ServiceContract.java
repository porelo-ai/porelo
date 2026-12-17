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
 * <p>A contract has a major, its {@code version}, the number in its varlink interface's name, and a
 * minor that starts at 0. A breaking change raises the major and names a new interface; an additive
 * one (a new optional function, a new optional member) raises the minor. Porelo accepts an adapter
 * of the same major whose minor is at most its own, and refuses one of another major or of a higher
 * minor.
 *
 * @param name How Porelo and a credential name the service ("review", "build").
 * @param contract The contract's name, as the varlink interface carries it ("Review", "Build").
 * @param version The contract's major: the number in its varlink interface's name.
 * @param minor The contract's minor, 0 or more.
 * @param functions Every function the contract knows, in a fixed order.
 */
public record ServiceContract(
        String name, String contract, int version, int minor, List<Function> functions) {

    /**
     * Checks the parts and copies the function list.
     *
     * @param name The service's name.
     * @param contract The contract's name.
     * @param version The major.
     * @param minor The minor.
     * @param functions The functions.
     * @throws IllegalArgumentException When the minor is negative or a function is of a later minor
     *     than the contract's.
     */
    public ServiceContract {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(contract, "contract");
        if (minor < 0) {
            throw new IllegalArgumentException(
                    "The contract " + contract + " has a negative minor");
        }
        functions = List.copyOf(functions);
        for (final Function function : functions) {
            if (function.sinceMinor() > minor) {
                throw new IllegalArgumentException(
                        "The function "
                                + function.name()
                                + " of "
                                + contract
                                + " is of minor "
                                + function.sinceMinor()
                                + ", above the contract's "
                                + minor);
            }
        }
    }

    /**
     * A contract at minor 0.
     *
     * @param name The service's name.
     * @param contract The contract's name.
     * @param version The major.
     * @param functions The functions.
     */
    public ServiceContract(
            final String name,
            final String contract,
            final int version,
            final List<Function> functions) {
        this(name, contract, version, 0, functions);
    }

    /**
     * Returns the contract's version as major and minor.
     *
     * @return {@code <major>.<minor>}.
     */
    public String versionText() {
        return version + "." + minor;
    }

    /**
     * Returns the versions this contract serves, as a refusal names them.
     *
     * @return {@code <Contract> <major>.0}, or {@code <Contract> <major>.0 to <major>.<minor>}
     *     above minor 0.
     */
    public String servedText() {
        return contract + " " + version + ".0" + (minor == 0 ? "" : " to " + versionText());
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
        return function(function).isPresent();
    }

    /**
     * Returns a function by name.
     *
     * @param function The function's name.
     * @return It, or empty when the contract does not know it.
     */
    public Optional<Function> function(final String function) {
        return functions.stream().filter(known -> known.name().equals(function)).findFirst();
    }

    /**
     * One function of a contract.
     *
     * @param name Its name as a describe spells it.
     * @param mandatory Whether every adapter serving the service must serve it.
     * @param sinceMinor The contract's minor that added it; 0 for a mandatory function.
     * @param methods The contract's methods it covers, by short name.
     */
    public record Function(String name, boolean mandatory, int sinceMinor, List<String> methods) {

        /**
         * Checks the minor and copies the method list.
         *
         * @param name The name.
         * @param mandatory Whether mandatory.
         * @param sinceMinor The minor that added it.
         * @param methods The methods.
         * @throws IllegalArgumentException When the minor is negative, or above 0 for a mandatory
         *     function: a new mandatory function is a breaking change and needs a new major.
         */
        public Function {
            Objects.requireNonNull(name, "name");
            if (sinceMinor < 0 || mandatory && sinceMinor > 0) {
                throw new IllegalArgumentException(
                        "The function " + name + " cannot be of minor " + sinceMinor);
            }
            methods = List.copyOf(methods);
        }

        /**
         * A function of minor 0.
         *
         * @param name The name.
         * @param mandatory Whether mandatory.
         * @param methods The methods.
         */
        public Function(final String name, final boolean mandatory, final List<String> methods) {
            this(name, mandatory, 0, methods);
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

        /**
         * Returns a function an adapter may leave out, added at a later minor of the contract.
         *
         * @param sinceMinor The minor that added it.
         * @param name Its name.
         * @param methods The methods it covers.
         * @return The function.
         */
        public static Function optionalSince(
                final int sinceMinor, final String name, final String... methods) {
            return new Function(name, false, sinceMinor, List.of(methods));
        }
    }
}
