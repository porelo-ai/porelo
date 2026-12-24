package org.fuin.porelo.agent.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.ContractRoutes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Which callers an agent's server answers: its owner alone, at every call it serves. */
class AgentServerCallersTest {

    @Test
    void everyCallIsTheOwners(@TempDir final Path dir) {
        final List<ContractRoutes> served =
                AgentServer.settings(
                                TestAgent.of(null),
                                dir.resolve("a.sock"),
                                java.util.function.UnaryOperator.identity())
                        .routes();

        assertThat(served)
                .extracting(routes -> routes.contract().contract())
                .containsExactly("Adapter", "Agent");
        for (final ContractRoutes routes : served) {
            assertThat(routes.routes()).isNotEmpty();
            for (final ContractRoutes.Route route : routes.routes()) {
                assertThat(route.allowed()).as(route.operation().call()).isEqualTo(Allowed.OWNER);
            }
        }
    }
}
