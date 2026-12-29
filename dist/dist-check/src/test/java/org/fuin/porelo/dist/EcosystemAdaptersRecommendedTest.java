package org.fuin.porelo.dist;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Holds the deb, the rpm and the setup script to the same ecosystem adapters. Harm: an adapter
 * added in one place is missing on the other system, or where the message filter is left out.
 */
class EcosystemAdaptersRecommendedTest {

    private static final List<String> ADAPTERS =
            List.of(
                    "porelo-ecosystem-maven",
                    "porelo-ecosystem-gradle",
                    "porelo-ecosystem-npm",
                    "porelo-ecosystem-pip",
                    "porelo-ecosystem-flutter");

    private static final Path ROOT = Path.of("").toAbsolutePath().getParent().getParent();

    @Test
    void bothPackagesAndTheSetupScriptNameTheSameAdapters() throws IOException {
        assertThat(named("dist/dist-deb/src/deb/control/control", "(?m)^Recommends:.*$"))
                .as("what the deb recommends")
                .containsExactlyInAnyOrderElementsOf(ADAPTERS);
        assertThat(named("dist/dist-rpm/pom.xml", "<recommend>[^<]*</recommend>"))
                .as("what the rpm recommends")
                .containsExactlyInAnyOrderElementsOf(ADAPTERS);
        assertThat(named("dist/dist-setup/target/porelo-setup.sh", "(?m)^[^#\\n]*$"))
                .as("what the setup script names where the filter is left out")
                .containsExactlyInAnyOrderElementsOf(ADAPTERS);
    }

    /** The ecosystem adapters named in the parts of a file the pattern finds. */
    private static List<String> named(final String file, final String parts) throws IOException {
        return Pattern.compile(parts)
                .matcher(Files.readString(ROOT.resolve(file), StandardCharsets.UTF_8))
                .results()
                .flatMap(
                        part ->
                                Pattern.compile("porelo-ecosystem-[a-z0-9-]+")
                                        .matcher(part.group())
                                        .results())
                .map(name -> name.group())
                .toList();
    }
}
