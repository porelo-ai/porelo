package org.fuin.porelo.dist;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * Holds which package brings the installation entry along. Harm: a window whose Installation entry
 * runs nothing until a person installs a package by hand, or an rpm that names one no channel has.
 */
class HostCollectionRecommendedTest {

    private static final String COLLECTION = "porelo-host-collection";

    private static final Path ROOT = Path.of("").toAbsolutePath().getParent().getParent();

    @Test
    void theDebianPackageRecommendsTheCollectionAndNeverRequiresIt() throws IOException {
        final String control = read("dist/dist-deb/src/deb/control/control");

        assertThat(field(control, "Recommends"))
                .as("apt brings what porelo recommends by default")
                .contains(COLLECTION);
        assertThat(field(control, "Depends"))
                .as("the collection depends on porelo, so requiring it would be a cycle")
                .doesNotContain(COLLECTION);
    }

    @Test
    void theRpmRecommendsNoCollectionSinceNoneIsBuiltForIt() throws IOException {
        assertThat(read("dist/dist-rpm/pom.xml"))
                .contains("<recommend>porelo-message-filter</recommend>")
                .doesNotContain("<recommend>" + COLLECTION)
                .doesNotContain("<require>" + COLLECTION);
    }

    private static String[] field(final String control, final String name) {
        return control.lines()
                .filter(line -> line.startsWith(name + ":"))
                .findFirst()
                .orElseThrow()
                .substring(name.length() + 1)
                .strip()
                .split(",\\s*");
    }

    private static String read(final String file) throws IOException {
        return Files.readString(ROOT.resolve(file), StandardCharsets.UTF_8);
    }
}
