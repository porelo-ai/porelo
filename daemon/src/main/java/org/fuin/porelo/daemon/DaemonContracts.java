package org.fuin.porelo.daemon;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.contracts.http.ContractOperation;
import org.fuin.porelo.contracts.http.ContractRoutes;
import org.fuin.porelo.contracts.http.Guard;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.contracts.http.OperationRoutes;

/**
 * Gathers the contracts one socket of the daemon serves: each area adds its own, and what the
 * socket holds its callers to is put around every one of them here, so that no area can add a
 * contract without it.
 */
final class DaemonContracts {

    /** What a socket holds its callers to. */
    interface Rules {

        /** The person's socket: every call the contract's {@code Allowed} admits. */
        Rules NONE =
                new Rules() {
                    @Override
                    public <O extends Enum<O> & ContractOperation> Guard<O> guard() {
                        return Guard.none();
                    }

                    @Override
                    public <O extends Enum<O> & ContractOperation> OperationRoutes<O> cut(
                            final OperationRoutes<O> routes) {
                        return routes;
                    }
                };

        /**
         * Gives what stands around every call of a contract.
         *
         * @param <O> The contract's operations.
         * @return The guard.
         */
        <O extends Enum<O> & ContractOperation> Guard<O> guard();

        /**
         * Leaves out the calls the socket does not offer, read anew at each call.
         *
         * @param <O> The contract's operations.
         * @param routes The contract's routes.
         * @return The routes offered.
         */
        <O extends Enum<O> & ContractOperation> OperationRoutes<O> cut(OperationRoutes<O> routes);
    }

    private final Rules rules;

    private final OfferedFunctions functions;

    private final List<ContractRoutes> routes = new ArrayList<>();

    /** The names of the calls added: a project's file and the rules name a call by it alone. */
    private final Set<String> calls = new HashSet<>();

    /**
     * Constructor for a daemon that offers every function.
     *
     * @param rules What the socket holds its callers to.
     */
    DaemonContracts(final Rules rules) {
        this(rules, OfferedFunctions.ALL);
    }

    /**
     * Constructor.
     *
     * @param rules What the socket holds its callers to.
     * @param functions The functions the daemon offers.
     */
    DaemonContracts(final Rules rules, final OfferedFunctions functions) {
        this.rules = rules;
        this.functions = functions;
    }

    /**
     * Returns the functions the daemon offers.
     *
     * @return They.
     */
    OfferedFunctions functions() {
        return functions;
    }

    /**
     * Adds a contract, as {@code contracts.<Operation>add(guard -> EventsRoutes.of(server, allowed,
     * guard))}: the operations are named, since they are not inferred through the lambda. A
     * contract whose mandatory function the daemon does not offer is left out, and so are the calls
     * of any other function it does not offer.
     *
     * @param <O> The contract's operations.
     * @param contract Makes its routes with the guard given, which it hands to the generated {@code
     *     Routes.of}.
     * @throws IllegalStateException When a call has the name of one added before.
     * @throws IllegalArgumentException When its function is none {@link OfferedFunctions} knows.
     */
    <O extends Enum<O> & ContractOperation> void add(
            final Function<Guard<O>, OperationRoutes<O>> contract) {
        final OperationRoutes<O> made = contract.apply(readable(rules.<O>guard()));
        OfferedFunctions.requireKnown(
                made.contract().functions().stream()
                        .map(org.fuin.porelo.contracts.base.Function::name)
                        .toList());
        if (!made.contract().functions().stream()
                .filter(org.fuin.porelo.contracts.base.Function::mandatory)
                .allMatch(function -> functions.offers(function.name()))) {
            return;
        }
        for (final ContractRoutes.Route route : made.routes()) {
            if (!calls.add(route.operation().call())) {
                throw new IllegalStateException(
                        "Two contracts have a call " + route.operation().call());
            }
        }
        routes.add(rules.cut(offered(made)));
    }

    /** Leaves out the calls of a function of the contract that the daemon does not offer. */
    @SuppressWarnings("unchecked") // a contract's routes hold its own operations alone
    private <O extends Enum<O> & ContractOperation> OperationRoutes<O> offered(
            final OperationRoutes<O> made) {
        final Set<O> offered =
                made.routes().stream()
                        .map(route -> (O) route.operation())
                        .filter(operation -> functions.offers(operation.function()))
                        .collect(Collectors.toUnmodifiableSet());
        return offered.size() == made.routes().size() ? made : made.only(() -> offered);
    }

    /**
     * Answers an area's own refusal of a member as the contract's: the areas know no contract's
     * error, so this is the one place that makes it, around the socket's guard, since a rule reads
     * members too.
     */
    private static <O extends Enum<O> & ContractOperation> Guard<O> readable(final Guard<O> guard) {
        return (operation, call, answers, handler) -> {
            try {
                guard.around(operation, call, answers, handler);
            } catch (final BadRequest bad) {
                throw new InvalidParameter(bad.field());
            }
        };
    }

    /**
     * Returns the contracts added.
     *
     * @return Their routes, in the order added.
     */
    List<ContractRoutes> routes() {
        return List.copyOf(routes);
    }
}
