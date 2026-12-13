package org.fuin.porelo.dist;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * Holds both packages to the feature locks' directory: {@code /run/porelo-features}, which every
 * installation needs before a feature's own lock file can be made in it, comes from porelo's
 * package as one {@code tmpfiles.d} line, made at every boot and at once by the package's script.
 *
 * <p>The packages this build wrote are read for the same file by {@code PackageVersionTest} under
 * {@code -Pdist}.
 */
class FeaturesDirectoryTest {

    private static final Path ROOT = Path.of("").toAbsolutePath().getParent().getParent();

    /** The directory's line, exactly as the feature locks' contract gives it. */
    static final String LINE = "d /run/porelo-features 0755 root root -";

    /** Where both packages put the file. */
    static final String INSTALLED = "/usr/lib/tmpfiles.d/porelo-features.conf";

    private static final String CREATE = "systemd-tmpfiles --create " + INSTALLED;

    @Test
    void theFileHoldsACommentAndTheDirectorysLineAlone() throws IOException {
        assertThat(read("systemd/porelo-features.conf").lines().toList())
                .hasSize(2)
                .satisfies(lines -> assertThat(lines.getFirst()).startsWith("# "))
                .endsWith(LINE);
    }

    @Test
    void theDebianPackageShipsItAndMakesTheDirectoryAtOnce() throws IOException {
        final String pom = read("dist/dist-deb/pom.xml");
        final int at = pom.indexOf("systemd/porelo-features.conf</src>");
        assertThat(at).as("the deb maps the file").isPositive();
        assertThat(pom.substring(at, pom.indexOf("</data>", at)))
                .contains("<prefix>/usr/lib/tmpfiles.d</prefix>", "<filemode>644</filemode>");
        final String postinst = read("dist/dist-deb/src/deb/control/postinst");
        assertThat(postinst)
                .contains("command -v systemd-tmpfiles", CREATE)
                .as("a machine without systemd-tmpfiles still installs")
                .contains("exit 0");
    }

    @Test
    void theRpmShipsItAndMakesTheDirectoryAtOnce() throws IOException {
        final String pom = read("dist/dist-rpm/pom.xml");
        assertThat(pom)
                .contains(
                        "<name>" + INSTALLED + "</name>",
                        "<file>${project.basedir}/../../systemd/porelo-features.conf</file>");
        final String post =
                pom.substring(
                        pom.indexOf("<afterInstallation>"), pom.indexOf("</afterInstallation>"));
        assertThat(post).contains("command -v systemd-tmpfiles", CREATE);
    }

    private static String read(final String file) throws IOException {
        return Files.readString(ROOT.resolve(file), StandardCharsets.UTF_8);
    }
}
