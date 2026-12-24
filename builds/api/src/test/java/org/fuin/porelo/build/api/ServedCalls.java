package org.fuin.porelo.build.api;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.http.ContractRoutes;

/** The calls an adapter's server would answer, read off its routes without a socket. */
final class ServedCalls {

    private ServedCalls() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns the calls served of one contract.
     *
     * @param reader The adapter.
     * @param contract The contract.
     * @return The calls' paths; empty when the contract is not served.
     */
    static Set<String> of(final BuildReader reader, final Contract contract) {
        return routes(reader, List.of()).stream()
                .filter(routes -> routes.contract().contract().equals(contract.contract()))
                .map(ContractRoutes::routes)
                .flatMap(java.util.Collection::stream)
                .map(route -> route.operation().path())
                .collect(Collectors.toSet());
    }

    /**
     * Returns the calls a contract declares.
     *
     * @param contract The contract.
     * @return The calls' paths.
     */
    static Set<String> declared(final Contract contract) {
        return contract.functions().stream()
                .flatMap(function -> function.calls().stream())
                .map(call -> "/" + contract.contract() + "/" + call)
                .collect(Collectors.toSet());
    }

    /**
     * Returns the contracts an adapter's server serves, its describe the first of them.
     *
     * @param reader The adapter.
     * @param extra The adapter's own services.
     * @return The routes.
     */
    static List<ContractRoutes> routes(final BuildReader reader, final List<ExtraService> extra) {
        return BuildServer.settings(
                        reader,
                        java.nio.file.Path.of("unused.sock"),
                        extra,
                        java.util.function.UnaryOperator.identity())
                .routes();
    }
}
