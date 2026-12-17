package org.fuin.porelo.wire.adapter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;

/**
 * The host side of one contract as one table: each method of the contract with its handler. The
 * functions, their minors and the methods each covers come from the {@link ServiceContract}; the
 * table adds only the handler, so a new function is one entry in the contract, one handler here and
 * the text of the contract's {@code .varlink} file.
 *
 * <p>Registering refuses a table that leaves a method of the contract without a handler, and the
 * table refuses a handler for a method the contract has not or a method handled twice, so the
 * dispatcher and the contract cannot drift apart. Each method is answered {@code NotSupported},
 * without calling its handler, when the adapter's describe leaves out the one function covering it,
 * and when the handler refuses a function by {@link FunctionNotSupported}. A method several
 * functions cover is told apart by its parameters, so its handler says which function a call needs.
 */
public final class ContractMethods {

    /** A method's declaration in a varlink interface description. */
    private static final Pattern METHOD = Pattern.compile("(?m)^\\s*method\\s+(\\w+)\\s*\\(");

    private final ServiceContract contract;

    private final Map<String, VarlinkServer.Method> handlers = new LinkedHashMap<>();

    private ContractMethods(final ServiceContract contract) {
        this.contract = Objects.requireNonNull(contract, "contract");
    }

    /**
     * Starts the table of a contract.
     *
     * @param contract The contract.
     * @return An empty table.
     */
    public static ContractMethods of(final ServiceContract contract) {
        return new ContractMethods(contract);
    }

    /**
     * Adds the handler of a method.
     *
     * @param method The method's short name.
     * @param handler What answers it.
     * @return This table.
     * @throws IllegalArgumentException When the contract has no such method, or it has a handler.
     */
    public ContractMethods handle(final String method, final VarlinkServer.Method handler) {
        Objects.requireNonNull(handler, "handler");
        contract.wireName(method);
        if (handlers.putIfAbsent(method, handler) != null) {
            throw new IllegalArgumentException(
                    "The method " + method + " of " + contract.contract() + " is handled twice");
        }
        return this;
    }

    /**
     * Returns the contract.
     *
     * @return The contract the table serves.
     */
    public ServiceContract contract() {
        return contract;
    }

    /**
     * Returns the methods handled, in the order they were added.
     *
     * @return The methods' short names.
     */
    public List<String> handled() {
        return List.copyOf(handlers.keySet());
    }

    /**
     * Serves the contract's interface on a server and registers every method.
     *
     * @param server The adapter's server.
     * @param idl The text of the contract's {@code .varlink} file.
     * @param description The adapter's describe.
     * @throws IllegalStateException When a method of the contract has no handler, or the contract
     *     and the text do not declare the same methods.
     */
    public void register(
            final VarlinkServer server, final String idl, final AdapterDescription description) {
        final List<String> missing =
                contract.methods().stream()
                        .filter(method -> !handlers.containsKey(method))
                        .toList();
        if (!missing.isEmpty()) {
            throw new IllegalStateException(
                    "The contract "
                            + contract.contract()
                            + " has methods without a handler: "
                            + String.join(", ", missing));
        }
        final List<String> differences = differences(contract, idl);
        if (!differences.isEmpty()) {
            throw new IllegalStateException(String.join("; ", differences));
        }
        server.serving(contract.varlinkInterface(), idl);
        for (final Map.Entry<String, VarlinkServer.Method> each : handlers.entrySet()) {
            final List<ServiceContract.Function> covering = contract.covering(each.getKey());
            final VarlinkServer.Method handler = each.getValue();
            server.method(
                    contract.varlinkInterface(),
                    each.getKey(),
                    Allowed.OWNER,
                    (caller, parameters, replies) -> {
                        if (covering.size() == 1
                                && !description.serves(
                                        contract.name(), covering.getFirst().name())) {
                            throw notSupported(contract, covering.getFirst().name());
                        }
                        try {
                            handler.call(caller, parameters, replies);
                        } catch (FunctionNotSupported ex) {
                            throw notSupported(contract, ex.function());
                        }
                    });
        }
    }

    /**
     * Compares a contract's methods with the methods its {@code .varlink} text declares, in both
     * directions. The parameters and replies of each method are the text's alone; the contract
     * holds only which functions cover which methods.
     *
     * @param contract The contract.
     * @param idl The text of its {@code .varlink} file.
     * @return One line per difference; empty when the two agree.
     */
    public static List<String> differences(final ServiceContract contract, final String idl) {
        final List<String> declared =
                METHOD.matcher(idl).results().map(match -> match.group(1)).toList();
        final List<String> lines = new ArrayList<>();
        for (final String method : contract.methods()) {
            if (!declared.contains(method)) {
                lines.add(
                        "The contract "
                                + contract.contract()
                                + " lists the method "
                                + method
                                + ", which its .varlink file does not declare");
            }
        }
        for (final String method : declared) {
            if (contract.covering(method).isEmpty()) {
                lines.add(
                        "The .varlink file of "
                                + contract.contract()
                                + " declares the method "
                                + method
                                + ", which no function of the contract covers");
            }
        }
        return List.copyOf(lines);
    }

    /**
     * Returns the contract's {@code NotSupported} for a function the describe leaves out.
     *
     * @param contract The service's contract.
     * @param function The function.
     * @return The error to throw from a method.
     */
    public static VarlinkException notSupported(
            final ServiceContract contract, final String function) {
        return new VarlinkException(
                contract.method(FunctionNotSupported.ERROR), Map.of("function", function));
    }
}
