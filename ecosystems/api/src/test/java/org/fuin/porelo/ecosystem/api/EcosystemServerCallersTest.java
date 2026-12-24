package org.fuin.porelo.ecosystem.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.ContractRoutes.Route;
import org.junit.jupiter.api.Test;

/** Which callers an ecosystem's server answers: its owner alone, at every call it serves. */
class EcosystemServerCallersTest {

    @Test
    void everyCallIsTheOwners() {
        final List<Route> served =
                EcosystemServer.settings(
                                new FakeEcosystem(),
                                Path.of("unused.sock"),
                                java.util.function.UnaryOperator.identity())
                        .routes()
                        .stream()
                        .flatMap(routes -> routes.routes().stream())
                        .toList();
        assertThat(served)
                .extracting(route -> route.operation().path())
                .contains(EcosystemProtocol.DETECT);
        for (final Route route : served) {
            assertThat(route.allowed()).as(route.operation().path()).isEqualTo(Allowed.OWNER);
        }
    }
}
