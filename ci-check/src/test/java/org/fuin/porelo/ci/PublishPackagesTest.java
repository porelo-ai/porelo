package org.fuin.porelo.ci;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs {@code publish-packages.sh} against a stand-in channel, folders that answer its reads. Harm
 * guarded: a version published for one architecture alone, and an index that is waited for and does
 * not hold the package.
 */
class PublishPackagesTest {

    private static final Path ROOT = Path.of("").toAbsolutePath().getParent();

    private static final String V = "1.0.0~snapshot.7+local.1";

    /** Answers the package's fields from its name, as the packaging writes both. */
    private static final String DPKG_DEB =
            """
            #!/bin/bash
            name=${2##*/} name=${name%.deb}
            case $3 in
                Package) echo "${name%%_*}" ;;
                Version) name=${name#*_}; echo "${name%_*}" ;;
                Architecture) echo "${name##*_}" ;;
            esac
            """;

    /** The channel: reads come from the folder {@code channel}. */
    private static final String CHANNEL =
            """
            . .github/scripts/publish-packages.sh
            JF_URL=https://channel.invalid
            sleep() { :; }
            art_read() {
                local file=channel/${1#https://channel.invalid/artifactory/}
                if [ -f "$file" ]; then cat "$file" >"$2"; echo 200; else echo 404; fi
            }
            """;

    @TempDir Path dir;

    @BeforeEach
    void bothFolders() throws IOException {
        final Path bin = Files.createDirectories(dir.resolve("bin"));
        Files.writeString(bin.resolve("dpkg-deb"), DPKG_DEB);
        Files.setPosixFilePermissions(
                bin.resolve("dpkg-deb"), PosixFilePermissions.fromString("rwx------"));
        for (final String copied :
                List.of(
                        ".github/scripts/publish-packages.sh",
                        ".github/scripts/artifactory.sh",
                        ".github/actions/porelo-fetch/pinned.sh")) {
            Files.createDirectories(dir.resolve(copied).getParent());
            Files.copy(ROOT.resolve(copied), dir.resolve(copied));
        }
        file("x86/porelo_" + V + "_amd64.deb");
        file("x86/porelo-host_" + V + "_amd64.deb");
        file("x86/porelo-" + V + "-1.x86_64.rpm");
        file("x86/porelo.cdx.json");
        file("x86/porelo-setup.sh");
        file("arm/porelo_" + V + "_arm64.deb");
        file("arm/porelo-host_" + V + "_arm64.deb");
        file("arm/porelo-" + V + "-1.aarch64.rpm");
        file("arm/porelo-arm64.cdx.json");
    }

    private Path file(final String name) throws IOException {
        return write(name, "bytes");
    }

    private Path write(final String name, final String text) throws IOException {
        Files.createDirectories(dir.resolve(name).getParent());
        return Files.writeString(dir.resolve(name), text);
    }

    @Test
    void takesPackagesOfBothArchitecturesInOneVersion() throws Exception {
        assertThat(run("publish_both x86 arm").exit()).isZero();
    }

    @Test
    void refusesAPackageThatOneArchitectureLacks() throws Exception {
        Files.delete(dir.resolve("arm/porelo-host_" + V + "_arm64.deb"));

        final Result run = run("publish_both x86 arm");

        assertThat(run.exit()).isNotZero();
        assertThat(run.output()).contains("the .deb packages differ", "porelo-host");
    }

    @Test
    void refusesAnotherVersionForOneArchitecture() throws Exception {
        Files.move(
                dir.resolve("arm/porelo-" + V + "-1.aarch64.rpm"),
                dir.resolve("arm/porelo-0.9.0-1.aarch64.rpm"));

        final Result run = run("publish_both x86 arm");

        assertThat(run.exit()).isNotZero();
        assertThat(run.output()).contains("the .rpm packages differ", "0.9.0");
    }

    @Test
    void refusesWhereNoPackageOfAFormatIsThere() throws Exception {
        assertThat(run("mkdir none; publish_both none").exit()).isNotZero();
    }

    @Test
    void findsEveryPackageInTheIndexOfItsArchitecture() throws Exception {
        index("amd64");
        index("arm64");
        rpms("porelo-" + V + "-1.x86_64.rpm", "porelo-" + V + "-1.aarch64.rpm");

        final Result run = run("publish_indexed snapshots x86 arm");

        assertThat(run.output()).contains("the Debian index for arm64 lists porelo_" + V);
        assertThat(run.exit()).as(run.output()).isZero();
    }

    @Test
    void anArm64PackageNoIndexOfItsOwnListsIsMissing() throws Exception {
        index("amd64");
        rpms("porelo-" + V + "-1.x86_64.rpm", "porelo-" + V + "-1.aarch64.rpm");

        final Result run = run("publish_indexed snapshots x86 arm");

        assertThat(run.exit()).isNotZero();
        assertThat(run.output())
                .contains("the Debian index for arm64 never listed porelo_" + V + "_arm64.deb");
    }

    @Test
    void anRpmThePrimaryMetadataDoesNotListIsMissing() throws Exception {
        index("amd64");
        index("arm64");
        rpms("porelo-" + V + "-1.x86_64.rpm", "porelo-0.9.0-1.aarch64.rpm");

        final Result run = run("publish_indexed snapshots x86 arm");

        assertThat(run.exit()).isNotZero();
        assertThat(run.output())
                .contains("the RPM index never listed porelo-" + V + "-1.aarch64.rpm");
    }

    @Test
    void aChannelThatDoesNotAnswerEndsTheWaitAtOnce() throws Exception {
        // Each read already tries for a quarter of an hour, so asking twenty times would take the
        // job's whole time.
        final Result run =
                run(
                        "art_read() { echo asked >>asked; return 1; }\n"
                                + "publish_indexed snapshots arm");

        assertThat(run.exit()).isNotZero();
        assertThat(run.output()).contains("the Debian index for arm64 could not be read");
        assertThat(Files.readAllLines(dir.resolve("asked"))).as("one per package").hasSize(3);
    }

    /** Writes a Debian index that holds the packages of one architecture. */
    private void index(final String architecture) throws IOException {
        final StringBuilder lines = new StringBuilder();
        for (final String name : List.of("porelo", "porelo-host")) {
            lines.append(
                    "Package: %s\nFilename: pool/main/p/%s/%s_%s_%s.deb\n\n"
                            .formatted(name, name, name, V, architecture));
        }
        write(
                "channel/porelo-dist-deb/dists/snapshots/main/binary-" + architecture + "/Packages",
                lines.toString());
    }

    /** Writes the RPM metadata as the channel's server does. */
    private void rpms(final String... names) throws Exception {
        final String data = "channel/porelo-dist-rpm/snapshots/repodata/";
        final StringBuilder primary = new StringBuilder("<metadata>\n");
        for (final String name : names) {
            primary.append("<package><location href=\"").append(name).append("\"/></package>\n");
        }
        write(data + "abc-primary.xml", primary + "</metadata>\n");
        write(
                data + "repomd.xml",
                """
                <repomd>
                  <data type="filelists"><location href="repodata/abc-filelists.xml.gz"/></data>
                  <data type="primary">
                    <checksum type="sha256">abc</checksum>
                    <location href="repodata/abc-primary.xml.gz"/>
                  </data>
                  <data type="other"><location href="repodata/abc-other.xml.gz"/></data>
                </repomd>
                """);
        assertThat(run("gzip " + data + "abc-primary.xml").exit()).isZero();
    }

    private record Result(int exit, String output) {}

    private Result run(final String script) throws IOException, InterruptedException {
        write("step.sh", CHANNEL + script + "\n");
        final Path out = dir.resolve("step.out");
        final ProcessBuilder builder =
                new ProcessBuilder("bash", "--noprofile", "--norc", "-eu", "step.sh")
                        .directory(dir.toFile())
                        .redirectErrorStream(true)
                        .redirectOutput(out.toFile());
        builder.environment().put("PATH", dir.resolve("bin") + ":" + System.getenv("PATH"));
        builder.environment().put("RUNNER_TEMP", dir.toString());
        final Process process = builder.start();
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as("the step ended").isTrue();
        return new Result(process.exitValue(), Files.readString(out));
    }
}
