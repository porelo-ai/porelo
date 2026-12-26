package org.fuin.porelo.ci;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs {@code publish-packages.sh} and {@code release-left.sh} against a stand-in channel: folders
 * that answer reads and a list of what was put. Harm guarded: a version published for one
 * architecture alone, an arm64 package filed under the other architecture's index, a release that
 * breaks off and leaves a file behind that no rerun moves, and an index that is waited for and does
 * not hold the package.
 */
class PublishPackagesTest {

    private static final Path ROOT = Path.of("").toAbsolutePath().getParent();

    /** The checksum of the primary metadata in the server's kept answer. */
    private static final String ANSWERED =
            "5d0ebd3553256eaefe28701bd4095ecfef0422cb9dc417ab6c86b358ddde12d0";

    private static final String REPODATA = "channel/porelo-dist-rpm/snapshots/repodata/";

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

    /** Reads the folder {@code channel} for a script that is started on its own. */
    private static final String CURL =
            """
            #!/bin/bash
            url=${!#} out=
            while [ $# -gt 1 ]; do [ "$1" != -o ] || out=$2; shift; done
            file=channel/${url#https://channel.invalid/artifactory/}
            if [ -f "$file" ]; then cat "$file" >"$out"; printf 200; else printf 404; fi
            """;

    /** The channel: reads come from the folder {@code channel}, puts are written to {@code put}. */
    private static final String CHANNEL =
            """
            . .github/scripts/publish-packages.sh
            export JF_URL=https://channel.invalid
            sleep() { :; }
            art_put() {
                [ "$1" != "${BREAKS_AT:-}" ] || return 1
                echo "$1 -> $2${3:+ [$3]}" >>put
            }
            art_read() {
                local file=channel/${1#https://channel.invalid/artifactory/}
                if [ -f "$file" ]; then cat "$file" >"$2"; echo 200; else echo 404; fi
            }
            """;

    @TempDir Path dir;

    @BeforeEach
    void bothFolders() throws IOException {
        final Path bin = Files.createDirectories(dir.resolve("bin"));
        program(bin.resolve("dpkg-deb"), DPKG_DEB);
        program(bin.resolve("curl"), CURL);
        for (final String copied :
                List.of(
                        ".github/scripts/publish-packages.sh",
                        ".github/scripts/release-left.sh",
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

    private static void program(final Path file, final String text) throws IOException {
        Files.setPosixFilePermissions(
                Files.writeString(file, text), PosixFilePermissions.fromString("rwx------"));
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
    void filesEachDebUnderItsOwnArchitecture() throws Exception {
        assertThat(upload("releases", versioned("releases")).exit()).isZero();

        assertThat(put())
                .contains(
                        "x86/porelo_"
                                + V
                                + "_amd64.deb -> porelo-dist-deb/pool/main/p/porelo/"
                                + " [deb.distribution=releases;deb.component=main;deb.architecture=amd64]",
                        "arm/porelo-host_"
                                + V
                                + "_arm64.deb -> porelo-dist-deb/pool/main/p/porelo-host/"
                                + " [deb.distribution=releases;deb.component=main;deb.architecture=arm64]",
                        "arm/porelo-" + V + "-1.aarch64.rpm -> porelo-dist-rpm/releases/",
                        "x86/porelo-setup.sh -> porelo-dist-deb/setup/porelo-setup-" + V + ".sh");
    }

    @Test
    void whatMovesWithEachReleaseIsUpBeforeTheLastVersionedFile() throws Exception {
        assertThat(upload("releases", versioned("releases")).exit()).isZero();

        final List<String> put = put();
        assertThat(put.getLast())
                .as("the last file is a versioned one, which a rerun finds missing until then")
                .endsWith("porelo-setup-" + V + ".sh");
        assertThat(put.subList(0, put.size() - 1))
                .contains(
                        "x86/porelo-setup.sh -> porelo-dist-deb/setup/porelo-setup-latest.sh",
                        "x86/porelo.cdx.json -> porelo-dist-deb/pool/main/p/porelo/",
                        "arm/porelo-arm64.cdx.json -> porelo-dist-rpm/releases/");
    }

    @Test
    void aRerunUploadsOnlyWhatIsLeftAndWhatMoves() throws Exception {
        final String left = "arm/porelo-" + V + "-1.aarch64.rpm";

        assertThat(upload("releases", left).exit()).isZero();

        assertThat(put().getLast()).isEqualTo(left + " -> porelo-dist-rpm/releases/");
        assertThat(put()).filteredOn(line -> line.contains(V)).hasSize(1);
        assertThat(put()).anyMatch(line -> line.endsWith("porelo-setup-latest.sh"));
    }

    @Test
    void anUploadThatFailsEndsThereAndLeavesTheLastFileMissing() throws Exception {
        assertThat(
                        run("publish_versioned releases x86 arm | cut -d' ' -f1 >left\n"
                                        + "BREAKS_AT=x86/porelo.cdx.json\n"
                                        + "publish_upload releases left x86 arm")
                                .exit())
                .isNotZero();

        assertThat(put()).noneMatch(line -> line.contains("porelo-setup-"));
    }

    @Test
    void aNameThatIsNoFileOfTheReleaseIsRefusedBeforeAnyUpload() throws Exception {
        final Result run =
                upload("releases", "x86/porelo_" + V + "_amd64.deb\nx86/other_1_amd64.deb");

        assertThat(run.exit()).isNotZero();
        assertThat(run.output()).contains("x86/other_1_amd64.deb");
        assertThat(dir.resolve("put")).doesNotExist();
    }

    @Test
    void nothingLeftUploadsNothing() throws Exception {
        final Result run = upload("releases", "");

        assertThat(run.exit()).as(run.output()).isZero();
        assertThat(dir.resolve("put")).doesNotExist();
    }

    @Test
    void aListThatIsNotThereIsRefused() throws Exception {
        assertThat(run("publish_upload releases left x86 arm").exit()).isNotZero();
        assertThat(dir.resolve("put")).doesNotExist();
    }

    @Test
    void anOlderReleaseFinishedAfterANewerOneLeavesWhatMovesAlone() throws Exception {
        index("releases", "amd64", V, "1.0.0");

        final Result run = upload("releases", versioned("releases"));

        assertThat(run.exit()).as(run.output()).isZero();
        assertThat(put())
                .hasSize(7)
                .allMatch(line -> line.contains(V))
                .noneMatch(line -> line.contains("latest") || line.contains("cdx.json"));
    }

    @Test
    void whatMovesFollowsAReleaseWhereOnlyOlderOnesArePublished() throws Exception {
        index("releases", "amd64", "0.9.9", "1.0.0~snapshot.6", V);

        assertThat(upload("releases", versioned("releases")).exit()).isZero();

        assertThat(put()).anyMatch(line -> line.endsWith("porelo-setup-latest.sh"));
    }

    @Test
    void aSnapshotLeavesTheReleasesSetupScriptAlone() throws Exception {
        file("channel/porelo-dist-deb/dists/releases/Release");

        assertThat(upload("snapshots", versioned("snapshots")).exit()).isZero();

        assertThat(put()).noneMatch(line -> line.contains("setup-latest"));
    }

    @Test
    void aSnapshotGivesTheSetupScriptWhileThereIsNoRelease() throws Exception {
        assertThat(upload("snapshots", versioned("snapshots")).exit()).isZero();

        assertThat(put()).anyMatch(line -> line.endsWith("porelo-setup-latest.sh"));
    }

    @Test
    void aSnapshotIsUploadedWholeWithoutAskingWhatIsLeft() throws Exception {
        mvnw("exit 9");

        final Result run = run("bash .github/scripts/release-left.sh snapshots left x86 arm");

        assertThat(run.exit()).as(run.output()).isZero();
        assertThat(String.join("\n", Files.readAllLines(dir.resolve("left"))))
                .isEqualTo(versioned("snapshots"));
    }

    @Test
    void aReleaseIsAskedForWithEveryVersionedFileAndNoneThatMoves() throws Exception {
        mvnw("printf '%s\\n' \"$*\" >asked; echo arm/last.deb");

        final Result run = run("bash .github/scripts/release-left.sh releases left x86 arm");

        assertThat(run.exit()).as(run.output()).isZero();
        assertThat(Files.readAllLines(dir.resolve("left"))).containsExactly("arm/last.deb");
        assertThat(Files.readString(dir.resolve("asked")))
                .contains(
                        "artifactory left ",
                        "x86/porelo_" + V + "_amd64.deb porelo-dist-deb/pool/main/p/porelo/",
                        "arm/porelo-" + V + "-1.aarch64.rpm porelo-dist-rpm/releases/",
                        "x86/porelo-setup.sh porelo-dist-deb/setup/porelo-setup-" + V + ".sh")
                .doesNotContain("latest", "cdx.json");
    }

    @Test
    void aRefusedReleaseEndsTheStepWithTheReason() throws Exception {
        mvnw("echo 'other bytes in arm/x.deb'; exit 1");

        final Result run = run("bash .github/scripts/release-left.sh releases left x86 arm");

        assertThat(run.exit()).isNotZero();
        assertThat(run.output()).contains("other bytes in arm/x.deb", "cannot be uploaded");
    }

    @Test
    void aWholeReleaseIsFinishedWithNothingLeft() throws Exception {
        // Harm: the last upload arrived and its answer did not, so the release is whole and its
        // run stays red for good.
        mvnw("exit 1");
        published();

        final Result run =
                run("bash .github/scripts/release-left.sh --finish releases left x86 arm");

        assertThat(run.exit()).as(run.output()).isZero();
        assertThat(dir.resolve("left")).isEmptyFile();
    }

    @Test
    void aReleaseWithOtherBytesIsNotFinished() throws Exception {
        mvnw("exit 1");
        published();
        write(
                "channel/porelo-dist-rpm/releases/porelo-" + V + "-1.aarch64.rpm",
                "bytes of another build");

        final Result run =
                run("bash .github/scripts/release-left.sh --finish releases left x86 arm");

        assertThat(run.exit()).isNotZero();
        assertThat(run.output()).contains("cannot be uploaded");
    }

    @Test
    void aReleaseThatIsPublishedIsRefusedToANewBuild() throws Exception {
        mvnw("exit 1");
        published();

        final Result run = run("bash .github/scripts/release-left.sh releases left x86 arm");

        assertThat(run.exit()).isNotZero();
        assertThat(run.output()).contains("cannot be uploaded");
    }

    @Test
    void anAnswerThatNamesNoFileIsNoRelease() throws Exception {
        mvnw("exit 0");

        assertThat(run("bash .github/scripts/release-left.sh releases left x86 arm").exit())
                .isNotZero();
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
    void rpmMetadataOtherThanItsChecksumIsNoIndex() throws Exception {
        // Harm: dnf refuses such metadata, so nothing installs while the wait ends green.
        index("amd64");
        index("arm64");
        rpms("porelo-" + V + "-1.x86_64.rpm", "porelo-" + V + "-1.aarch64.rpm");
        final Path repomd = dir.resolve(REPODATA + "repomd.xml");
        Files.writeString(
                repomd,
                Files.readString(repomd)
                        .replaceAll(
                                "(<checksum type=\"sha256\" pkgid=\"YES\">)[0-9a-f]{64}",
                                "$1" + "0".repeat(64)));

        final Result run = run("publish_indexed snapshots x86 arm");

        assertThat(run.exit()).isNotZero();
        assertThat(run.output())
                .contains(
                        "the RPM index never listed", "has another checksum than repomd.xml names");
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
        index("snapshots", architecture, V);
    }

    private void index(final String channel, final String architecture, final String... versions)
            throws IOException {
        final StringBuilder lines = new StringBuilder();
        for (final String version : versions) {
            for (final String name : List.of("porelo", "porelo-host")) {
                lines.append(
                        "Package: %s\nVersion: %s\nFilename: pool/main/p/%s/%s_%s_%s.deb\n\n"
                                .formatted(name, version, name, name, version, architecture));
            }
        }
        write(
                "channel/porelo-dist-deb/dists/"
                        + channel
                        + "/main/binary-"
                        + architecture
                        + "/Packages",
                lines.toString());
    }

    /** Puts every versioned file of the release into the channel, as built. */
    private void published() throws Exception {
        final Result run = run("publish_versioned releases x86 arm");
        assertThat(run.exit()).as(run.output()).isZero();
        for (final String line : run.output().lines().toList()) {
            final String[] pair = line.split(" ", 2);
            final String name = pair[0].substring(pair[0].indexOf('/') + 1);
            file("channel/" + pair[1] + (pair[1].endsWith("/") ? name : ""));
        }
    }

    /**
     * Writes the RPM metadata as the channel's server does: around the primary metadata stands one
     * of its own answers, unchanged but for the name and checksum of that file.
     */
    private void rpms(final String... names) throws Exception {
        final StringBuilder primary = new StringBuilder("<metadata>\n");
        for (final String name : names) {
            primary.append("<package><location href=\"").append(name).append("\"/></package>\n");
        }
        write(REPODATA + "primary.xml", primary + "</metadata>\n");
        assertThat(run("gzip " + REPODATA + "primary.xml").exit()).isZero();
        final Path packed = dir.resolve(REPODATA + "primary.xml.gz");
        final String checksum =
                HexFormat.of()
                        .formatHex(
                                MessageDigest.getInstance("SHA-256")
                                        .digest(Files.readAllBytes(packed)));
        Files.move(packed, packed.resolveSibling(checksum + "-primary.xml.gz"));
        final String answered;
        try (InputStream in =
                PublishPackagesTest.class.getResourceAsStream("artifactory-repomd.xml")) {
            answered = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertThat(answered).as("the server's answer").contains(ANSWERED + "-primary.xml.gz");
        write(REPODATA + "repomd.xml", answered.replace(ANSWERED, checksum));
    }

    /** Stands in for Maven, which runs porelo-release. */
    private void mvnw(final String body) throws IOException {
        program(dir.resolve("mvnw"), "#!/bin/bash\n" + body + "\n");
    }

    private String versioned(final String channel) throws Exception {
        final Result run = run("publish_versioned " + channel + " x86 arm");
        assertThat(run.exit()).as(run.output()).isZero();
        return String.join("\n", run.output().lines().map(line -> line.split(" ", 2)[0]).toList());
    }

    private Result upload(final String channel, final String left) throws Exception {
        write("left", left.isEmpty() ? "" : left + "\n");
        return run("publish_upload " + channel + " left x86 arm");
    }

    private List<String> put() throws IOException {
        return Files.readAllLines(dir.resolve("put"));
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
