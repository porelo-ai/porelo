package org.fuin.porelo.app.base;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledInNativeImage;
import picocli.CommandLine;

/**
 * The version as an image reads it: picocli creates {@link PoreloVersion} reflectively, as it does
 * for {@code versionProvider = PoreloVersion.class}, built with this module's metadata alone.
 */
class NativeVersionTest {

    @Test
    void theImageCreatesTheProviderAndAsksForTheVersion() throws Exception {
        final PoreloVersion provider = CommandLine.defaultFactory().create(PoreloVersion.class);

        assertThat(provider.getVersion()).singleElement().asString().startsWith("porelo ");
    }

    @Test
    @DisabledInNativeImage
    void theJarDeclaresTheVersionFile() throws Exception {
        // The file is read under a constant name, which an image finds without the entry while
        // this test's image is built; the binary's own build is not, so the entry is held here.
        try (InputStream in =
                NativeVersionTest.class.getResourceAsStream(
                        "/META-INF/native-image/org.fuin.porelo/porelo-app-base/reachability-metadata.json")) {
            assertThat(in).isNotNull();
            assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8))
                    .contains("\"glob\": \"porelo-version.properties\"");
        }
    }
}
