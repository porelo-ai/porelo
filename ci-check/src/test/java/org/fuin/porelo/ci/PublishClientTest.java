package org.fuin.porelo.ci;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.yaml.snakeyaml.Yaml;

/**
 * Holds how porelo-client's archives are published. Harm guarded: a release whose archives go out
 * before its tests have passed, published bytes that change under a reader, a pointer to an archive
 * that is not there yet, and one that goes back to an older build.
 */
class PublishClientTest {

    private static final Path ROOT = Path.of("").toAbsolutePath().getParent();

    private static final String PLACE = "channel/porelo-files/porelo-client/";

    private static final String V = "0.5.2-snapshot.10";

    private static final List<String> WAITED_FOR =
            List.of(
                    "build",
                    "checks",
                    "build-arm64",
                    "packages-arm64",
                    "native-tests",
                    "legs",
                    "gvisor-legs",
                    "client-macos",
                    "client-windows");

    private static final List<String> SYSTEMS = List.of("macos-arm64", "windows-x64");

    /** The channel: reads come from the folder {@code channel}, puts are written to {@code put}. */
    private static final String CHANNEL =
            """
            . .github/scripts/publish-client.sh
            export JF_URL=https://channel.invalid
            art_put() {
                [ "$1" != "${BREAKS_AT:-}" ] || return 1
                echo "${1##*/} -> $2" >>put
                mkdir -p "channel/$2"
                cp "$1" "channel/$2"
            }
            art_read() {
                local file=channel/${1#https://channel.invalid/artifactory/}
                if [ -f "$file" ]; then cat "$file" >"$2"; echo 200; else echo 404; fi
            }
            """;

    @TempDir private Path dir;

    @BeforeEach
    void bothArchives() throws IOException {
        for (final String copied :
                List.of(
                        ".github/scripts/publish-client.sh",
                        ".github/scripts/artifactory.sh",
                        ".github/actions/porelo-fetch/pinned.sh")) {
            Files.createDirectories(dir.resolve(copied).getParent());
            Files.copy(ROOT.resolve(copied), dir.resolve(copied));
        }
        archives(V, "bytes");
        pom("0.5.2-SNAPSHOT");
    }

    private void archives(final String version, final String bytes) throws IOException {
        for (final String name : names(version)) {
            write("built/" + name, bytes + " of " + name);
        }
    }

    private static List<String> names(final String version) {
        return List.of(
                "porelo-client-" + version + "-macos-arm64.tar.gz",
                "porelo-client-" + version + "-windows-x64.zip");
    }

    private void write(final String name, final String text) throws IOException {
        Files.createDirectories(dir.resolve(name).getParent());
        Files.writeString(dir.resolve(name), text);
    }

    private Path pointer(final int system) {
        return dir.resolve(PLACE + "snapshots/" + SYSTEMS.get(system) + "/latest.json");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void thePointerIsWrittenLastAndNamesItsArchive(final int n) throws Exception {
        // The other system's archive is not there yet, and is not waited for.
        Files.delete(dir.resolve("built/" + names(V).get(1 - n)));

        final Result run = run(publish("snapshots", V, n));

        assertThat(run.exit()).as(run.output()).isZero();
        final String name = names(V).get(n);
        assertThat(Files.readAllLines(dir.resolve("put")))
                .containsExactly(
                        name + " -> porelo-files/porelo-client/" + V + "/",
                        name + ".sha256 -> porelo-files/porelo-client/" + V + "/",
                        "latest.json -> porelo-files/porelo-client/snapshots/"
                                + SYSTEMS.get(n)
                                + "/");
        final Map<String, Object> read = new Yaml().load(Files.readString(pointer(n)));
        assertThat(read)
                .containsOnlyKeys("version", "file", "sha256", "commit")
                .containsEntry("version", V)
                .containsEntry("file", "porelo-client/" + V + "/" + name)
                .containsEntry("commit", "c0ffee");
        assertThat(dir.resolve(PLACE + V + "/" + name + ".sha256"))
                .hasContent(read.get("sha256") + "  " + name + "\n");
        assertThat(pointer(1 - n)).doesNotExist();
    }

    @Test
    void anUploadThatBreaksOffLeavesThePointer() throws Exception {
        write(PLACE + "snapshots/macos-arm64/latest.json", "{\"version\":\"0.5.2-snapshot.9\"}");

        final Result run =
                run("BREAKS_AT=built/" + names(V).get(0) + ".sha256 " + publish("snapshots", V, 0));

        assertThat(run.exit()).isNotZero();
        assertThat(pointer(0)).content().contains("snapshot.9");
    }

    @Test
    void anArchiveThatDoesNotAnswerWithItsBytesMovesNoPointer() throws Exception {
        final Result run =
                run(
                        """
                        art_put() {
                            echo "${1##*/} -> $2" >>put
                            mkdir -p "channel/$2"
                            echo cut >"channel/$2/${1##*/}"
                        }
                        """
                                + publish("snapshots", V, 0));

        assertThat(run.exit()).isNotZero();
        assertThat(run.output()).contains("does not answer with the bytes that were uploaded");
        assertThat(dir.resolve("put")).content().doesNotContain("latest.json");
    }

    @Test
    void aRepeatedUploadWritesNoArchiveAgainAndMovesThePointer() throws Exception {
        run("BREAKS_AT=built/macos-arm64/latest.json " + publish("snapshots", V, 0));
        Files.delete(dir.resolve("put"));

        final Result run = run(publish("snapshots", V, 0));

        assertThat(run.exit()).as(run.output()).isZero();
        assertThat(Files.readAllLines(dir.resolve("put")))
                .singleElement()
                .asString()
                .startsWith("latest.json -> ");
    }

    @Test
    void publishedBytesAreNeverReplaced() throws Exception {
        run(publish("snapshots", V, 0));
        Files.delete(dir.resolve("put"));
        archives(V, "other bytes");

        final Result run = run(publish("snapshots", V, 0));

        assertThat(run.exit()).isNotZero();
        assertThat(run.output()).contains("published with other bytes");
        assertThat(dir.resolve("put")).doesNotExist();
    }

    @Test
    void anOlderBuildThatEndsLaterLeavesThePointer() throws Exception {
        run(publish("snapshots", V, 0));
        final String older = "0.5.2-snapshot.9";
        archives(older, "bytes");

        final Result run = run(publish("snapshots", older, 0));

        assertThat(run.exit()).as(run.output()).isZero();
        assertThat(dir.resolve(PLACE + older + "/" + names(older).get(0))).exists();
        assertThat(pointer(0)).content().contains(V);
    }

    private static String publish(final String channel, final String version, final int system) {
        return "client_publish %s %s c0ffee built %s"
                .formatted(channel, version, SYSTEMS.get(system));
    }

    // Harm: a release that skips the tests by the way a snapshot goes.
    @ParameterizedTest
    @CsvSource({
        "0.5.2-SNAPSHOT, snapshots, 0.5.2-snapshot.10, refs/heads/main, true",
        "0.5.2-SNAPSHOT, snapshots, 0.5.2-snapshot.10, refs/tags/v0.5.2, false",
        "0.5.2-SNAPSHOT, snapshots, 0.5.2, refs/heads/main, false",
        "0.5.2-SNAPSHOT, releases, 0.5.2-snapshot.10, refs/heads/main, false",
        "0.5.2-SNAPSHOT, releases, 0.5.2, refs/tags/v0.5.2, false",
        "0.5.2, snapshots, 0.5.2, refs/heads/main, false",
        "0.5.2, snapshots, 0.5.2, refs/tags/v0.5.2, false",
        "0.5.2-snapshot.preview, snapshots, 0.5.2-snapshot.preview, refs/heads/main, false",
        "0.5.2, releases, 0.5.2, refs/tags/v0.5.2, true",
        "0.5.2, releases, 0.5.2, refs/heads/main, false",
        "0.5.2, releases, 0.5.3, refs/tags/v0.5.3, false",
        "0.5.2, other, 0.5.2, refs/tags/v0.5.2, false",
    })
    void onlyASnapshotOfMainOrTheReleaseOfItsTagIsUploaded(
            final String pom,
            final String channel,
            final String version,
            final String ref,
            final boolean uploaded)
            throws Exception {
        pom(pom);
        archives(version, "bytes");

        final Result run = run("GITHUB_REF=" + ref + " " + publish(channel, version, 0));

        assertThat(run.exit() == 0).as(run.output()).isEqualTo(uploaded);
        assertThat(Files.exists(dir.resolve("put"))).as("uploaded").isEqualTo(uploaded);
    }

    @Test
    void theVersionOfASnapshotCarriesItsRunAndAReleaseNone() throws Exception {
        assertThat(run("client_version 10").output().strip()).isEqualTo(V);
        pom("0.5.2");
        assertThat(run("client_version 10").output().strip()).isEqualTo("0.5.2");
    }

    @ParameterizedTest
    @CsvSource({
        "0.5.2-rc.1, 0.5.2, 0.5.2",
        "0.5.2, 0.5.2-rc.1, 0.5.2",
        "0.5.2-rc.9, 0.5.2-rc.10, 0.5.2-rc.10",
        "0.5.9, 0.5.10, 0.5.10",
    })
    void aReleaseComesAfterItsOwnCandidates(
            final String first, final String then, final String named) throws Exception {
        for (final String each : List.of(first, then)) {
            pom(each);
            archives(each, "bytes");
            final Result run =
                    run("GITHUB_REF=refs/tags/v" + each + " " + publish("releases", each, 0));
            assertThat(run.exit()).as(run.output()).isZero();
        }

        final Map<String, Object> read =
                new Yaml()
                        .load(
                                Files.readString(
                                        dir.resolve(
                                                PLACE
                                                        + "releases/"
                                                        + SYSTEMS.get(0)
                                                        + "/latest.json")));
        assertThat(read).containsEntry("version", named);
    }

    private void pom(final String version) throws IOException {
        write("pom.xml", "<project>\n    <version>" + version + "</version>\n</project>\n");
    }

    @Test
    void aReleaseWaitsForEverything() throws Exception {
        final Map<String, String> passed = new TreeMap<>(Map.of("proven", "skipped"));
        WAITED_FOR.forEach(each -> passed.put(each, "success"));
        assertThat(release(passed, "").exit()).isZero();

        for (final String each : WAITED_FOR) {
            final Map<String, String> red = new TreeMap<>(passed);
            red.put(each, "failure");
            assertThat(release(red, "").exit()).as("with a red " + each).isNotZero();
            red.remove(each);
            assertThat(release(red, "").output()).contains(each + ", which is: not waited for");
        }

        final Map<String, String> proven = new TreeMap<>(passed);
        proven.put("legs", "skipped");
        proven.put("native", "success");
        assertThat(release(proven, "yes").exit()).isZero();
        assertThat(release(proven, "no").exit()).isNotZero();
    }

    private Result release(final Map<String, String> results, final String proven)
            throws IOException, InterruptedException {
        final String needs =
                results.entrySet().stream()
                        .map(
                                each ->
                                        "\"%s\":{\"result\":\"%s\",\"outputs\":{\"proven\":\"%s\"}}"
                                                .formatted(each.getKey(), each.getValue(), proven))
                        .collect(Collectors.joining(",", "{", "}"));
        return run("client_release '" + needs + "'");
    }

    private Result run(final String script) throws IOException, InterruptedException {
        write("step.sh", CHANNEL + script + "\n");
        final Path out = dir.resolve("step.out");
        final ProcessBuilder builder =
                new ProcessBuilder("bash", "--noprofile", "--norc", "-eu", "step.sh")
                        .directory(dir.toFile())
                        .redirectErrorStream(true)
                        .redirectOutput(out.toFile());
        builder.environment().put("RUNNER_TEMP", dir.toString());
        builder.environment().put("GITHUB_REF", "refs/heads/main");
        final Process process = builder.start();
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as("the step ended").isTrue();
        return new Result(process.exitValue(), Files.readString(out));
    }

    private record Result(int exit, String output) {}
}
