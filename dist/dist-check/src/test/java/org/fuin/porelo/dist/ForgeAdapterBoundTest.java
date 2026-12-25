package org.fuin.porelo.dist;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * Holds both packages to one bound on the forge adapters' packages. Harm: an update of Porelo alone
 * leaves an adapter that names no user for a token, and every use of that forge's token is refused.
 */
class ForgeAdapterBoundTest {

    private static final Path ROOT = Path.of("").toAbsolutePath().getParent().getParent();

    private static final String BOUND = "porelo.adapters.without.facts";

    @Test
    void theBoundIsOneVersionInTheRootPom() throws IOException {
        assertThat(read("pom.xml").split("<" + BOUND + ">[^<$]+</" + BOUND + ">", -1)).hasSize(2);
    }

    @Test
    void theDebianPackageBreaksBothAdaptersUpToTheBound() throws IOException {
        assertThat(read("dist/dist-deb/src/deb/control/control").lines())
                .filteredOn(line -> line.startsWith("Breaks: "))
                .singleElement()
                .satisfies(
                        line ->
                                assertThat(line.substring("Breaks: ".length()).split(", "))
                                        .contains(
                                                "porelo-adapter-forgejo (<= [[" + BOUND + "]])",
                                                "porelo-adapter-github (<= [[" + BOUND + "]])"));
    }

    @Test
    void theRpmConflictsWithBothAdaptersUpToTheBound() throws IOException {
        assertThat(read("dist/dist-rpm/pom.xml"))
                .contains(
                        "<conflict>porelo-adapter-forgejo &lt;= ${" + BOUND + "}</conflict>",
                        "<conflict>porelo-adapter-github &lt;= ${" + BOUND + "}</conflict>");
    }

    private static String read(String file) throws IOException {
        return Files.readString(ROOT.resolve(file), StandardCharsets.UTF_8);
    }
}
