package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.contracts.base.Json;
import org.junit.jupiter.api.Test;

/** The native daemon carries the documents it describes itself with: without them none starts. */
class DaemonDocumentMetadataTest {

    @Test
    void theNativeImageKeepsBothDocuments() throws IOException {
        final String metadata =
                read("/META-INF/native-image/org.fuin.porelo/porelod/reachability-metadata.json");
        final List<?> resources = (List<?>) ((Map<?, ?>) Json.parse(metadata)).get("resources");

        assertThat(resources)
                .isEqualTo(
                        List.of(
                                Map.of("glob", "porelo-contracts/daemon.json"),
                                Map.of("glob", "porelo-contracts/daemon-task.json")));
        for (final Object resource : resources) {
            assertThat(read("/" + ((Map<?, ?>) resource).get("glob"))).isNotEmpty();
        }
    }

    private static String read(final String name) throws IOException {
        try (InputStream in = DaemonDocumentMetadataTest.class.getResourceAsStream(name)) {
            assertThat(in).as(name).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
