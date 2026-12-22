package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.ContractRoutes;
import org.junit.jupiter.api.Test;

/** Which callers an adapter's server answers: its owner alone, at every call it serves. */
class BuildServerCallersTest {

    @Test
    void everyMethodOfABuildDirectoryAndAdminAdapterIsTheOwners() {
        everyCallIsTheOwners(ServedCalls.routes(new FakeForgeReader(), List.of()), "Build/Head");
    }

    @Test
    void everyMethodOfAReviewAdapterIsTheOwners() {
        everyCallIsTheOwners(
                ServedCalls.routes(new FakeReviewReader(), List.of()), "Review/PullRequest");
    }

    @Test
    void everyMethodOfAnExtraServiceIsTheOwners() {
        everyCallIsTheOwners(
                ServedCalls.routes(new FakeLedgerAdapter(), List.of(FakeLedgerAdapter.SERVICE)),
                "Ledger/Tally");
    }

    /** Holds every call served, the describe's among them, to the socket's owner. */
    private static void everyCallIsTheOwners(
            final List<ContractRoutes> served, final String among) {
        final List<ContractRoutes.Route> all =
                served.stream().flatMap(routes -> routes.routes().stream()).toList();
        assertThat(all)
                .extracting(route -> route.operation().contract() + "/" + route.operation().call())
                .contains("Adapter/Describe", among);
        assertThat(all)
                .allSatisfy(
                        route ->
                                assertThat(route.allowed())
                                        .as(route.operation().call())
                                        .isEqualTo(Allowed.OWNER));
    }
}
