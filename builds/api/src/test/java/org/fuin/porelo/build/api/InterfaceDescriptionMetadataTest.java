package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.wire.Json;
import org.fuin.porelo.wire.adapter.AdapterProtocol;
import org.junit.jupiter.api.Test;

/**
 * The interface descriptions the servers read, declared to the native image by the jar itself: the
 * builder finds a resource read under a compile-time constant name on its own, and a reader must
 * not depend on that. Read from the class path, so a resource filter that drops the file fails
 * here.
 */
class InterfaceDescriptionMetadataTest {

    private static final String METADATA =
            "/META-INF/native-image/org.fuin.porelo/porelo-build-api/reachability-metadata.json";

    private static final String WIRE_METADATA =
            "/META-INF/native-image/org.fuin.porelo/porelo-wire/reachability-metadata.json";

    @Test
    void theDescribeDescriptionIsDeclaredToTheNativeImageByTheWireJar() throws IOException {
        assertThat(globs(WIRE_METADATA))
                .as("the resource globs of %s", WIRE_METADATA)
                .contains("org/fuin/porelo/wire/adapter/" + AdapterProtocol.INTERFACE + ".varlink");
    }

    @Test
    void theServiceDescriptionsAreDeclaredToTheNativeImage() throws IOException {
        assertThat(globs(METADATA))
                .as("the resource globs of %s", METADATA)
                .contains(
                        "org/fuin/porelo/build/api/" + BuildProtocol.INTERFACE + ".varlink",
                        "org/fuin/porelo/build/api/" + ReviewProtocol.INTERFACE + ".varlink",
                        "org/fuin/porelo/build/api/" + DirectoryProtocol.INTERFACE + ".varlink",
                        "org/fuin/porelo/build/api/" + AdminProtocol.INTERFACE + ".varlink",
                        "org/fuin/porelo/build/api/" + IssuesProtocol.INTERFACE + ".varlink");
    }

    private static List<Object> globs(final String metadata) throws IOException {
        try (InputStream in =
                InterfaceDescriptionMetadataTest.class.getResourceAsStream(metadata)) {
            assertThat(in).as("the jar's own metadata on the class path").isNotNull();
            final Object parsed = Json.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            assertThat(parsed).as("the metadata is an object").isInstanceOf(Map.class);
            final Object resources = ((Map<?, ?>) parsed).get("resources");
            assertThat(resources).as("its resources section").isInstanceOf(List.class);
            final List<Object> globs = new ArrayList<>();
            for (final Object entry : (List<?>) resources) {
                if (entry instanceof Map<?, ?> map && map.get("glob") instanceof String glob) {
                    globs.add(glob);
                }
            }
            return globs;
        }
    }
}
