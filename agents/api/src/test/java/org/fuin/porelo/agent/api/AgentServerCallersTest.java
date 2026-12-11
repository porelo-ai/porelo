package org.fuin.porelo.agent.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.wire.varlink.Allowed;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Which callers an agent's server answers: its owner alone, at every method it registers. */
class AgentServerCallersTest {

    @Test
    void everyMethodIsTheOwners(@TempDir final Path dir) {
        try (AgentServer server = new AgentServer(TestAgent.of(null), dir.resolve("a.sock"))) {
            final List<String> own =
                    server.varlink().methodNames().stream()
                            .filter(name -> !name.startsWith("org.varlink.service."))
                            .sorted()
                            .toList();
            assertThat(own).contains(AgentProtocol.INTERFACE + ".Definition");
            for (final String name : own) {
                assertThat(server.varlink().allowedOf(name)).as(name).contains(Allowed.OWNER);
            }
            final Allowed none = null;
            assertThatThrownBy(
                            () ->
                                    server.varlink()
                                            .method(
                                                    "Planted",
                                                    none,
                                                    (caller, parameters, replies) -> {}))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining(
                            org.fuin.porelo.wire.adapter.AdapterProtocol.INTERFACE + ".Planted");
        }
    }
}
