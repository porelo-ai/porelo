package org.fuin.porelo.ecosystem.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.wire.adapter.AdapterHttp;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * An ecosystem server as an image runs it, built with the jars' own metadata and nobody else's: the
 * generated records are written and read without reflection.
 */
class NativeEcosystemServerTest {

    @TempDir Path directory;

    @Test
    void anImageServesTheAdaptersDescribe() throws Exception {
        try (EcosystemServer server =
                new EcosystemServer(new FakeEcosystem(), directory.resolve("p.sock"))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (HttpClient client =
                    AdapterHttp.client(server.socketPath(), Duration.ofSeconds(10))) {
                assertThat(
                                AdapterHttp.describe(
                                        client, "fake", AdapterHttp.within(Duration.ofSeconds(10))))
                        .as("what the adapter said of itself, whole")
                        .isEqualTo(new FakeEcosystem().describe());
            }
        }
    }
}
