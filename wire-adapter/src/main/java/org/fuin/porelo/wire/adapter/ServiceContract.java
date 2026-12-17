package org.fuin.porelo.wire.adapter;

import java.util.HashSet;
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
 * @param signatures Every method's parameters and reply, as its {@code .varlink} file declares
 *     them; empty for a contract that states none, as one without a {@code .varlink} file. They and
 *     the declarations are held to the file by a test and are never read on the wire.
 * @param declarations Every type and error the {@code .varlink} file declares, with its members;
 *     empty when the signatures are.
 */
public record ServiceContract(
        String name,
        String contract,
        int version,
        int minor,
        List<Function> functions,
        List<Signature> signatures,
        List<Declaration> declarations) {

    /**
     * Checks the parts and copies the function list.
     *
     * @param name The service's name.
     * @param contract The contract's name.
     * @param version The major.
     * @param minor The minor.
     * @param functions The functions.
     * @param signatures The methods' signatures, or none.
     * @param declarations The file's types and errors, or none.
     * @throws IllegalArgumentException When the minor is negative, a function is of a later minor
     *     than the contract's, or the signatures do not name each method of the functions once.
     */
    public ServiceContract {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(contract, "contract");
        if (minor < 0) {
            throw new IllegalArgumentException(
                    "The contract " + contract + " has a negative minor");
        }
        functions = List.copyOf(functions);
        signatures = List.copyOf(signatures);
        declarations = List.copyOf(declarations);
        if (!signatures.isEmpty()) {
            final List<String> named = signatures.stream().map(Signature::method).toList();
            final List<String> covered =
                    functions.stream().flatMap(f -> f.methods().stream()).distinct().toList();
            if (named.size() != new HashSet<>(named).size()
                    || !new HashSet<>(named).equals(new HashSet<>(covered))) {
                throw new IllegalArgumentException(
                        "The signatures of "
                                + contract
                                + " name "
                                + named
                                + ", not each of the methods "
                                + covered
                                + " once");
            }
        }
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
     * A contract stating no signatures.
     *
     * @param name The service's name.
     * @param contract The contract's name.
     * @param version The major.
     * @param minor The minor.
     * @param functions The functions.
     */
    public ServiceContract(
            final String name,
            final String contract,
            final int version,
            final int minor,
            final List<Function> functions) {
        this(name, contract, version, minor, functions, List.of(), List.of());
    }

    /**
     * Returns this contract with the signatures of its methods.
     *
     * @param each One signature per method.
     * @return The contract holding them.
     */
    public ServiceContract withSignatures(final Signature... each) {
        return new ServiceContract(
                name, contract, version, minor, functions, List.of(each), declarations);
    }

    /**
     * Returns this contract with the types and errors its file declares.
     *
     * @param each One declaration per type and error.
     * @return The contract holding them.
     */
    public ServiceContract withDeclarations(final Declaration... each) {
        return new ServiceContract(
                name, contract, version, minor, functions, signatures, List.of(each));
    }

    /**
     * Returns a method's signature.
     *
     * @param method The method's short name.
     * @return It, or empty when the contract states none for it.
     */
    public Optional<Signature> signature(final String method) {
        return signatures.stream().filter(each -> each.method().equals(method)).findFirst();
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
        this(name, contract, version, 0, functions, List.of(), List.of());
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
     * Returns every method the contract's functions cover, each once, in the functions' order.
     *
     * @return The methods' short names.
     */
    public List<String> methods() {
        return functions.stream()
                .flatMap(function -> function.methods().stream())
                .distinct()
                .toList();
    }

    /**
     * Returns the functions that cover a method: one for most, several where a method serves more
     * than one function and the call's parameters say which.
     *
     * @param method The method's short name.
     * @return The functions, in the contract's order; empty when the contract has no such method.
     */
    public List<Function> covering(final String method) {
        return functions.stream().filter(function -> function.methods().contains(method)).toList();
    }

    /**
     * Returns a method's name on the wire, refusing one the contract does not have, so a caller
     * names only methods its contract lists.
     *
     * @param method The method's short name.
     * @return {@code org.fuin.porelo.<contract><version>.<method>}.
     * @throws IllegalArgumentException When no function of the contract covers the method.
     */
    public String wireName(final String method) {
        if (covering(method).isEmpty()) {
            throw new IllegalArgumentException(
                    "The contract " + contract + " has no method " + method);
        }
        return method(method);
    }

    /**
     * Returns a function's name, refusing one the contract does not know, for a caller whose
     * parameters say which of several functions covering one method a call needs.
     *
     * @param function The function's name.
     * @return The name.
     * @throws IllegalArgumentException When the contract does not know it.
     */
    public String functionNamed(final String function) {
        if (!knows(function)) {
            throw new IllegalArgumentException(
                    "The contract " + contract + " has no function " + function);
        }
        return function;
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

    /**
     * One method's parameters and reply as its {@code .varlink} file declares them: the members
     * between the parentheses, each {@code name: type}, separated by {@code ", "}, with no comment.
     *
     * @param method The method's short name.
     * @param parameters The request's members; empty for none.
     * @param reply The reply's members; empty for none.
     */
    public record Signature(String method, String parameters, String reply) {

        /**
         * Checks the parts.
         *
         * @param method The method.
         * @param parameters The request's members.
         * @param reply The reply's members.
         */
        public Signature {
            Objects.requireNonNull(method, "method");
            Objects.requireNonNull(parameters, "parameters");
            Objects.requireNonNull(reply, "reply");
        }

        /**
         * Returns a signature.
         *
         * @param method The method.
         * @param parameters The request's members.
         * @param reply The reply's members.
         * @return The signature.
         */
        public static Signature of(
                final String method, final String parameters, final String reply) {
            return new Signature(method, parameters, reply);
        }
    }

    /**
     * A type or an error as the {@code .varlink} file declares it: its members between the
     * parentheses, written as in a {@link Signature}; an enum's values separated by {@code ", "}.
     *
     * @param kind {@code type} or {@code error}.
     * @param name The declared name.
     * @param members The members; empty for none.
     */
    public record Declaration(String kind, String name, String members) {

        /**
         * Checks the parts.
         *
         * @param kind The kind.
         * @param name The name.
         * @param members The members.
         */
        public Declaration {
            if (!"type".equals(kind) && !"error".equals(kind)) {
                throw new IllegalArgumentException("A declaration is a type or an error: " + kind);
            }
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(members, "members");
        }

        /**
         * Returns a type's declaration.
         *
         * @param name The name.
         * @param members The members.
         * @return The declaration.
         */
        public static Declaration type(final String name, final String members) {
            return new Declaration("type", name, members);
        }

        /**
         * Returns an error's declaration.
         *
         * @param name The name.
         * @param members The members.
         * @return The declaration.
         */
        public static Declaration error(final String name, final String members) {
            return new Declaration("error", name, members);
        }
    }
}
