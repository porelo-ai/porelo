package org.fuin.porelo.dist;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Holds each package this build wrote to the architecture of the executables in it.
 *
 * <p>Harm: a package that names another architecture installs where its programs cannot start, or
 * is refused where they could, and the name is written by the packaging, never read from them.
 */
class PackageArchitectureTest {

    private static final int X86_64 = 62;

    private static final int AARCH64 = 183;

    @TempDir Path directory;

    @Test
    void everyDebNamesTheArchitectureOfItsExecutables() throws Exception {
        for (final Path deb :
                List.of(
                        newest("porelo.check.deb", "porelo_*.deb"),
                        newest("porelo.check.deb", "porelo-host_*.deb"),
                        newest("porelo.check.client", "porelo-client_*.deb"),
                        newest("porelo.check.stub", "porelo-agent-stub_*.deb"))) {
            final Path unpacked = unpack(deb, "dpkg-deb -x \"$1\" \"$2\"");
            final String named =
                    PackageVersionTest.run("dpkg-deb", "-f", deb.toString(), "Architecture");

            assertThat(machines(unpacked))
                    .as("the processors the executables in " + deb.getFileName() + " are for")
                    .isNotEmpty()
                    .containsOnly(named.equals("arm64") ? AARCH64 : X86_64);
            assertThat(named).as(deb.toString()).isIn("amd64", "arm64");
            assertThat(deb.getFileName().toString()).endsWith("_" + named + ".deb");
        }
    }

    @Test
    void everyRpmNamesTheArchitectureOfItsExecutables() throws Exception {
        for (final Path rpm :
                List.of(
                        newest("porelo.check.rpm", "porelo-*.rpm"),
                        newest("porelo.check.client", "porelo-client-*.rpm"),
                        newest("porelo.check.stub", "porelo-agent-stub-*.rpm"))) {
            final Path unpacked =
                    unpack(rpm, "rpm2cpio \"$1\" | (cd \"$2\" && cpio -i --quiet -d)");
            final String named =
                    PackageVersionTest.run("rpm", "-qp", "--qf", "%{ARCH}", rpm.toString());

            assertThat(machines(unpacked))
                    .as("the processors the executables in " + rpm.getFileName() + " are for")
                    .isNotEmpty()
                    .containsOnly(named.equals("aarch64") ? AARCH64 : X86_64);
            assertThat(named).as(rpm.toString()).isIn("x86_64", "aarch64");
            assertThat(rpm.getFileName().toString()).endsWith("." + named + ".rpm");
        }
    }

    private static Path newest(final String property, final String glob) throws IOException {
        return PackageVersionTest.newest(PackageVersionTest.property(property), glob);
    }

    private Path unpack(final Path file, final String command) throws Exception {
        final Path into = Files.createDirectory(directory.resolve(file.getFileName().toString()));
        PackageVersionTest.run("sh", "-c", command, "sh", file.toString(), into.toString());
        return into;
    }

    /** The machine each ELF file under a directory names in its header. */
    private static List<Integer> machines(final Path unpacked) throws IOException {
        final List<Integer> machines = new ArrayList<>();
        final List<Path> files;
        try (Stream<Path> found = Files.walk(unpacked)) {
            files = found.filter(Files::isRegularFile).toList();
        }
        for (final Path file : files) {
            final byte[] head;
            try (InputStream in = Files.newInputStream(file)) {
                head = in.readNBytes(20);
            }
            if (head.length == 20
                    && head[0] == 0x7f
                    && head[1] == 'E'
                    && head[2] == 'L'
                    && head[3] == 'F') {
                machines.add((head[18] & 0xff) | (head[19] & 0xff) << 8);
            }
        }
        return machines;
    }
}
