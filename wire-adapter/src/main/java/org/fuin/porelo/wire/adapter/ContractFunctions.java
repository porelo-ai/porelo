package org.fuin.porelo.wire.adapter;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.base.Function;

/**
 * What Porelo asks of a contract's functions: which cover a call, which every adapter must serve,
 * and how a refusal names the versions served.
 *
 * <p>A contract has a major and a minor that starts at 0. A breaking change raises the major; an
 * additive one, such as a new optional function, raises the minor. Porelo accepts an adapter of the
 * same major whose minor is at most its own, and refuses one of another major or of a higher minor.
 */
public final class ContractFunctions {

    private ContractFunctions() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns the contract a service name stands for.
     *
     * @param known The contracts a kit speaks.
     * @param service The service's name as a describe gives it.
     * @return The contract, or empty for a service the kit does not know.
     */
    public static Optional<Contract> named(final List<Contract> known, final String service) {
        return known.stream().filter(contract -> contract.service().equals(service)).findFirst();
    }

    /**
     * Returns the functions that cover a call: one for most, several where a call serves more than
     * one function and its parameters say which.
     *
     * @param contract The contract.
     * @param call The call's name.
     * @return The functions, in the contract's order.
     * @throws IllegalArgumentException When the contract has no such call.
     */
    public static List<Function> covering(final Contract contract, final String call) {
        final List<Function> covering =
                contract.functions().stream()
                        .filter(function -> function.calls().contains(call))
                        .toList();
        if (covering.isEmpty()) {
            throw new IllegalArgumentException(
                    "The contract " + contract.contract() + " has no call " + call);
        }
        return covering;
    }

    /**
     * Returns the names of the functions an adapter must serve.
     *
     * @param contract The contract.
     * @return The mandatory functions.
     */
    public static Set<String> mandatory(final Contract contract) {
        return contract.functions().stream()
                .filter(Function::mandatory)
                .map(Function::name)
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * Returns a function by the name an adapter gave, which the contract may not know.
     *
     * @param contract The contract.
     * @param function The function's name.
     * @return It, or empty when the contract does not know it.
     */
    static Optional<Function> find(final Contract contract, final String function) {
        return contract.functions().stream()
                .filter(known -> known.name().equals(function))
                .findFirst();
    }

    /**
     * Returns the versions a contract serves, as a refusal names them.
     *
     * @param contract The contract.
     * @return {@code <Contract> <major>.0}, or {@code <Contract> <major>.0 to <major>.<minor>}
     *     above minor 0.
     */
    static String served(final Contract contract) {
        return contract.contract()
                + " "
                + contract.major()
                + ".0"
                + (contract.minor() == 0 ? "" : " to " + contract.version());
    }
}
