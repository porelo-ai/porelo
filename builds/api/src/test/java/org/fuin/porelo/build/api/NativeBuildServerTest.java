package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.wire.adapter.AdapterProtocol;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A build server as an image runs it, built with the jars' own metadata and nobody else's: it
 * serves every interface description the jars carry; that the jars register them is held by {@link
 * InterfaceDescriptionMetadataTest}.
 */
class NativeBuildServerTest {

    @TempDir Path directory;

    @Test
    void anImageServesEveryInterfaceDescription() throws IOException {
        try (BuildServer server =
                new BuildServer(new FakeReviewReader(), directory.resolve("r.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                assertThat(description(client, AdapterProtocol.INTERFACE))
                        .as("the describe contract served as the wire-adapter jar carries it")
                        .asString()
                        .contains("interface " + AdapterProtocol.INTERFACE);
                assertThat(description(client, BuildProtocol.INTERFACE))
                        .as("the build contract served as the jar carries it")
                        .asString()
                        .contains("interface " + BuildProtocol.INTERFACE);
                assertThat(description(client, ReviewProtocol.INTERFACE))
                        .as("the review contract served beside it")
                        .asString()
                        .contains("interface " + ReviewProtocol.INTERFACE);
            }
        }
    }

    private static Object description(final VarlinkClient client, final String name) {
        return client.call("org.varlink.service.GetInterfaceDescription", Map.of("interface", name))
                .get("description");
    }
}
