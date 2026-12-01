package org.fuin.porelo.ecosystem.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * An ecosystem server as an image runs it, built with the jars' own metadata and nobody else's: it
 * serves the interface description the jar carries; that the jar registers it is held by {@link
 * InterfaceDescriptionMetadataTest}.
 */
class NativeEcosystemServerTest {

    @TempDir Path directory;

    @Test
    void anImageServesTheInterfaceDescription() throws IOException {
        try (EcosystemServer server =
                new EcosystemServer(new FakeEcosystem(), directory.resolve("p.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                assertThat(
                                client.call(
                                                "org.varlink.service.GetInterfaceDescription",
                                                Map.of("interface", EcosystemProtocol.INTERFACE))
                                        .get("description"))
                        .as("the ecosystem contract served as the jar carries it")
                        .asString()
                        .contains("interface " + EcosystemProtocol.INTERFACE);
            }
        }
    }
}
