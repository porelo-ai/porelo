package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

/** Prevents a second forge HTTP client from bypassing the adapter and socket boundaries. */
@Isolated
class HostForgeBoundaryTest {
    private static final Set<String> PROXIES =
            Set.of("ForgeRoutes.java", "ForgeGate.java", "ForgeMeasure.java", "GateHttp.java");
    private static final List<String> MARKS =
            List.of("/api/v1", "java.net.http", "HttpURLConnection", "\"original_url\"");

    private static boolean speaksHttp(String name, String source) {
        return !name.equals("LocalForge.java")
                && !PROXIES.contains(name)
                && MARKS.stream().anyMatch(source::contains);
    }

    @Test
    void only_the_socket_client_and_named_proxies_speak_forge_http() throws IOException {
        final Path main = Path.of("src/main/java");
        try (var files = Files.walk(main)) {
            final List<Path> sources = files.filter(p -> p.toString().endsWith(".java")).toList();
            assertThat(sources).as("the host sources are scanned").hasSizeGreaterThan(20);
            for (Path source : sources) {
                assertThat(speaksHttp(source.getFileName().toString(), Files.readString(source)))
                        .as("%s must use the adapter or LocalForge", source)
                        .isFalse();
            }
        }
    }

    @Test
    void the_local_client_has_no_network_transport_or_central_constructor() throws IOException {
        final String source =
                Files.readString(Path.of("src/main/java/org/fuin/porelo/host/LocalForge.java"));
        final List<String> forbidden =
                List.of(
                        "java.net.http",
                        "HttpURLConnection",
                        "java.net.URI",
                        "central(",
                        "original_url",
                        "StandardProtocolFamily.INET",
                        "SocketChannel.open()",
                        "new Socket(");
        assertThat(forbidden.stream().filter(source::contains).toList())
                .as("the sole local HTTP client cannot be constructed for a network forge")
                .isEmpty();
    }

    @Test
    void a_planted_source_file_is_refused_for_every_http_marker() throws IOException {
        final Path planted =
                Path.of("src/main/java/org/fuin/porelo/host/PlantedForgeBoundary.java");
        Files.writeString(planted, "", StandardOpenOption.CREATE_NEW);
        try {
            for (String mark : MARKS) {
                Files.writeString(
                        planted,
                        "package org.fuin.porelo.host;\n// "
                                + mark
                                + "\nclass PlantedForgeBoundary {}\n");
                assertThatThrownBy(this::only_the_socket_client_and_named_proxies_speak_forge_http)
                        .as("the full source scan must find the planted file carrying %s", mark)
                        .isInstanceOf(AssertionError.class)
                        .hasMessageContaining(planted.toString());
            }
        } finally {
            Files.delete(planted);
        }
    }
}
