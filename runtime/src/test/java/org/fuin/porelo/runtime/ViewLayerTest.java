package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.core.project.View;
import org.fuin.porelo.runtime.container.ImagePart;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests the image layer of a project's view, its generated shell run with stand-in package
 * managers. Harm: every existing image rebuilt for a view nobody asked for, or an image that builds
 * and whose task then has no screen or no browser.
 */
class ViewLayerTest {

    private static final String UBUNTU_SOURCES =
            """
            Types: deb
            URIs: http://archive.ubuntu.com/ubuntu/
            Suites: noble noble-updates
            Components: main universe
            Signed-By: /usr/share/keyrings/ubuntu-archive-keyring.gpg
            """;

    /**
     * Each package manager: writes down its call, and installs the programs of the packages named,
     * but for the one in the file {@code lacking}. An update fails once Debian's archive is there
     * while the sources match the file {@code failing}, with the words of the file {@code saying}
     * and the code of the file {@code code}, 100 without it. With the file {@code snap} the
     * browser's package is Ubuntu's, which holds none. The browser's install copies Debian's source
     * and preference, as they are at that moment, into the directory itself.
     */
    private static final String PACKAGE_MANAGER =
            """
            #!/bin/sh
            echo "${0##*/} $*" >> calls.log
            case "$*" in
                update*)
                    if [ -e failing ] && [ -e etc/apt/sources.list.d/porelo-debian.list ] \\
                        && grep -qf failing etc/apt/sources.list.d/ubuntu.sources; then
                        [ ! -e saying ] || cat saying
                        [ ! -e code ] || exit "$(cat code)"
                        exit 100; fi
                    exit 0 ;;
                *--download-only*) exit 0 ;;
            esac
            for package in "$@"; do
                case "$package" in
                    tigervnc|tigervnc-standalone-server|tigervnc-server-minimal) program=Xvnc ;;
                    x11-xkb-utils) program=setxkbmap ;;
                    x11-utils) program=xdpyinfo ;;
                    imagemagick|ImageMagick) program=import ;;
                    openbox|setxkbmap|xdpyinfo|xdotool) program=$package ;;
                    chromium) program=chromium; [ "${0##*/}" != dnf ] && [ ! -e snap ] || program=chromium-browser
                        cp etc/apt/*/porelo-debian.* . 2>/dev/null || : ;;
                    *) continue ;;
                esac
                if [ -e lacking ] && [ "$(cat lacking)" = "$program" ]; then continue; fi
                printf '#!/bin/sh\\necho "the real one: $*"\\n' > "usr/bin/$program"
                chmod 0755 "usr/bin/$program"
            done
            """;

    private static Project project(final @Nullable View view) {
        return project(view, null);
    }

    private static Project project(
            final @Nullable View view, final @Nullable List<String> sources) {
        final Project.Builder builder =
                Project.builder()
                        .name("uc")
                        .description("")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("a-base:1")
                        .imageSnippet(null)
                        .view(view);
        return (sources == null ? builder : builder.packageSources(sources)).build();
    }

    /** The view's comment and instruction, or "" for none. */
    private static String layer(final String rendered) {
        final int start = rendered.indexOf("# The virtual screen this project asks for");
        return start < 0 ? "" : rendered.substring(start, rendered.indexOf("\n\n", start) + 1);
    }

    /** The layer's shell, as the build's shell is handed it. */
    private static String shell(final Project project) {
        final String layer = layer(Containerfile.render(project));
        assertThat(layer).as("the view's layer").isNotEmpty();
        return layer.substring(layer.indexOf("set -eux")).strip() + "\n";
    }

    private static String withoutRecipe(final String rendered) {
        return rendered.replaceAll("(?m)^LABEL org\\.fuin\\.porelo\\.recipe=.*$", "");
    }

    private record Run(int code, String output, List<String> calls) {}

    /** Runs a shell text in the directory, whose {@code usr/bin} holds all the programs it has. */
    private static Run run(final Path directory, final String... command) throws Exception {
        final ProcessBuilder builder =
                new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true);
        builder.environment().put("PATH", directory.resolve("usr/bin").toString());
        final Process process = builder.start();
        final String output =
                new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        final int code = process.waitFor();
        final Path calls = directory.resolve("calls.log");
        return new Run(code, output, Files.exists(calls) ? Files.readAllLines(calls) : List.of());
    }

    /** Lays out a base with one package manager, or none for "". */
    private static void base(final Path directory, final String manager, final String release)
            throws Exception {
        final Path bin = Files.createDirectories(directory.resolve("usr/bin"));
        Files.createDirectories(directory.resolve("usr/local/bin"));
        Files.createDirectories(directory.resolve("etc/apt/sources.list.d"));
        Files.createDirectories(directory.resolve("etc/apt/preferences.d"));
        Files.writeString(directory.resolve("etc/os-release"), release.replace(' ', '\n') + "\n");
        for (final String tool :
                List.of(
                        "cat", "chmod", "cksum", "cp", "date", "grep", "mkdir", "paste", "rm",
                        "sed", "sort", "timeout")) {
            Files.createSymbolicLink(bin.resolve(tool), Path.of("/usr/bin", tool));
        }
        if (!manager.isEmpty()) {
            Files.writeString(bin.resolve(manager), PACKAGE_MANAGER);
            assertThat(bin.resolve(manager).toFile().setExecutable(true)).isTrue();
        }
    }

    /** Runs the layer with every absolute path of the image taken inside the directory. */
    private static Run build(final Path directory, final Project project) throws Exception {
        Files.writeString(
                directory.resolve("layer.sh"),
                shell(project).replaceAll("(?<![\\w.}])/(etc|usr|var)/", "./$1/"));
        return run(directory, "/bin/sh", "layer.sh");
    }

    /** The packages of each real install, in order. */
    private static List<String> installs(final Run run) {
        return run.calls().stream()
                .filter(call -> call.contains(" install ") && !call.contains("--download-only"))
                .map(call -> call.replaceFirst(".*--no-install-recommends ", ""))
                .toList();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anImageWithoutAViewIsTheOneWithTheViewsLayerTakenOut(final boolean browser) {
        final String with = Containerfile.render(project(new View(browser)));
        final String without = Containerfile.render(project(null));

        assertThat(layer(with)).isNotEmpty();
        assertThat(layer(without)).as("nothing of a view where none is asked for").isEmpty();
        assertThat(withoutRecipe(with.replace(layer(with), ""))).isEqualTo(withoutRecipe(without));
    }

    @Test
    void askingForAViewOrItsBrowserMakesAnotherImage() {
        assertThat(
                        List.of(
                                Containerfile.fingerprint(project(null)),
                                Containerfile.fingerprint(project(new View(false))),
                                Containerfile.fingerprint(project(new View(true)))))
                .as("an image prepared before the switch must read as stale")
                .doesNotHaveDuplicates();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void theViewIsOneMoreStepOfPorelosPackages(final boolean browser) {
        final List<ImagePart> without = Containerfile.steps(project(null), ImageLayers.none());
        final List<ImagePart> with =
                Containerfile.steps(project(new View(browser)), ImageLayers.none());

        assertThat(with).hasSize(without.size() + 1);
        assertThat(Collections.frequency(with, ImagePart.PACKAGES))
                .isEqualTo(Collections.frequency(without, ImagePart.PACKAGES) + 1);
        final String rendered = Containerfile.render(project(new View(browser)));
        assertThat(rendered.indexOf(layer(rendered)))
                .as("after the packages of every image, before the agent's layers")
                .isBetween(rendered.indexOf("command -v python3"), rendered.indexOf("ARG PORELO_"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void theShellIsWellFormed(final boolean browser, @TempDir final Path directory)
            throws Exception {
        Files.writeString(directory.resolve("layer.sh"), shell(project(new View(browser))));

        final Run run = run(directory, "/bin/sh", "-n", "layer.sh");

        assertThat(run.code()).as(run.output()).isZero();
        assertThat(run.output()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
        "apt-get, ID=debian VERSION_ID=13",
        "apt-get, ID=ubuntu VERSION_ID=22.04",
        "apk, ID=alpine VERSION_ID=3.23",
        "dnf, ID=fedora VERSION_ID=44"
    })
    void theScreenComesWithoutABrowserOnEveryBase(
            final String manager, final String release, @TempDir final Path directory)
            throws Exception {
        base(directory, manager, release);

        final Run run = build(directory, project(new View(false)));

        assertThat(run.code()).as(run.output()).isZero();
        assertThat(run.calls()).noneMatch(call -> call.contains("chromium"));
        assertThat(directory.resolve("usr/local/bin/chromium")).doesNotExist();
    }

    @ParameterizedTest
    @CsvSource({
        "apt-get, ID=debian VERSION_ID=13",
        "apk, ID=alpine VERSION_ID=3.23",
        "dnf, ID=fedora VERSION_ID=44"
    })
    void theDistributionsOwnBrowserStartsUnderItsPlainName(
            final String manager, final String release, @TempDir final Path directory)
            throws Exception {
        base(directory, manager, release);

        final Run run = build(directory, project(new View(true)));

        assertThat(run.code()).as(run.output()).isZero();
        assertThat(directory.resolve("etc/apt/sources.list.d")).isEmptyDirectory();
        assertThat(run(directory, "./usr/local/bin/chromium", "a page", "b").output())
                .isEqualTo(
                        "the real one: --no-sandbox --test-type --disable-dev-shm-usage"
                                + " --no-first-run a page b\n");
    }

    @ParameterizedTest
    @CsvSource({
        "24.04, bookworm, chromium libgtk-3-0t64 libatk-bridge2.0-0t64 libcups2t64 libasound2t64",
        "26.04, trixie, chromium"
    })
    void anUbuntuBaseTakesTheBrowserOfItsDebianRelease(
            final String version,
            final String suite,
            final String second,
            @TempDir final Path directory)
            throws Exception {
        base(directory, "apt-get", "ID=ubuntu VERSION_ID=\"" + version + "\"");

        final Run run = build(directory, project(new View(true)));

        assertThat(run.code()).as(run.output()).isZero();
        assertThat(installs(run)).hasSize(2);
        assertThat(installs(run).getFirst())
                .as("the keyring is there before the archive it signs is asked")
                .contains("debian-archive-keyring")
                .doesNotContain("chromium");
        assertThat(installs(run).getLast()).isEqualTo(second);
        assertThat(debianList(directory)).containsExactlyElementsOf(debianLines(suite));
        assertThat(directory.resolve("porelo-debian.pref"))
                .hasContent(
                        """
                        Package: *
                        Pin: release o=Debian
                        Pin-Priority: 100

                        Package: chromium*
                        Pin: release o=Debian
                        Pin-Priority: 990
                        """);
        assertNothingOfDebianIsLeft(directory);
        assertThat(run(directory, "./usr/local/bin/chromium", "x").output()).endsWith(" x\n");
    }

    private static void assertNothingOfDebianIsLeft(final Path directory) {
        assertThat(directory.resolve("etc/apt/sources.list.d/porelo-debian.list")).doesNotExist();
        assertThat(directory.resolve("etc/apt/preferences.d/porelo-debian.pref")).doesNotExist();
    }

    /** Debian's source at the moment of the browser's install. */
    private static List<String> debianList(final Path directory) throws Exception {
        return Files.readAllLines(directory.resolve("porelo-debian.list")).stream()
                .map(line -> line.replace("./usr/", "/usr/"))
                .toList();
    }

    private static List<String> debianLines(final String suite) {
        final String key = "deb [signed-by=/usr/share/keyrings/debian-archive-keyring.gpg] ";
        return List.of(
                key + "http://deb.debian.org/debian " + suite + " main",
                key + "http://deb.debian.org/debian-security " + suite + "-security main");
    }

    @Test
    void anotherUbuntuReleaseIsRefusedBeforeAnythingIsFetched(@TempDir final Path directory)
            throws Exception {
        base(directory, "apt-get", "ID=ubuntu VERSION_ID=\"25.10\"");

        final Run run = build(directory, project(new View(true)));

        assertThat(run.code()).as(run.output()).isNotZero();
        assertThat(run.output()).contains("and Ubuntu 25.10 has none; 24.04 and 26.04 have one");
        assertThat(run.calls()).as("no Debian release is guessed").isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://mirror.example.test/ubuntu/", "http://cache.example.test:3142"})
    void debiansArchiveKeepsItsAddressWhenAMirrorGivesWay(
            final String source, @TempDir final Path directory) throws Exception {
        base(directory, "apt-get", "ID=ubuntu VERSION_ID=24.04");
        final Path ubuntu =
                Files.writeString(
                        directory.resolve("etc/apt/sources.list.d/ubuntu.sources"), UBUNTU_SOURCES);
        Files.writeString(directory.resolve("failing"), "archive.ubuntu.com\n");

        final Run run = build(directory, project(new View(true), List.of(source)));

        assertThat(run.code()).as(run.output()).isZero();
        assertThat(Files.readString(ubuntu))
                .as("the sources were pointed at the project's mirror: %s", run.output())
                .contains("URIs: " + source);
        assertThat(debianList(directory)).containsExactlyElementsOf(debianLines("bookworm"));
        assertNothingOfDebianIsLeft(directory);
    }

    /** What apt says beside a Debian archive that refuses, and beside one without the release. */
    private static java.util.stream.Stream<Arguments> debianFailures() {
        final String ubuntu = "Get:2 http://archive.ubuntu.com/ubuntu noble InRelease [256 kB]\n";
        return java.util.stream.Stream.of(
                Arguments.of(
                        "0",
                        """
                        Err:1 http://deb.debian.org/debian bookworm InRelease
                          Could not connect to deb.debian.org:80 (127.0.0.1). - connect (111: Connection refused)
                        """
                                + ubuntu
                                + """
                                Reading package lists...
                                W: Failed to fetch http://deb.debian.org/debian/dists/bookworm/InRelease  Could not connect to deb.debian.org:80 (127.0.0.1). - connect (111: Connection refused)
                                W: Some index files failed to download. They have been ignored, or old ones used instead.
                                """),
                Arguments.of(
                        "100",
                        """
                        Ign:1 http://deb.debian.org/debian bookworm InRelease
                        """
                                + ubuntu
                                + """
                                Err:3 http://deb.debian.org/debian bookworm Release
                                  404  Not Found [IP: 127.0.0.1 80]
                                Reading package lists...
                                E: The repository 'http://deb.debian.org/debian bookworm Release' does not have a Release file.
                                """));
    }

    @ParameterizedTest
    @MethodSource("debianFailures")
    void whereDebiansArchiveAloneFailsItAloneIsNamed(
            final String code, final String saying, @TempDir final Path directory)
            throws Exception {
        base(directory, "apt-get", "ID=ubuntu VERSION_ID=24.04");
        Files.writeString(
                directory.resolve("etc/apt/sources.list.d/ubuntu.sources"), UBUNTU_SOURCES);
        Files.writeString(directory.resolve("failing"), "URIs:\n");
        Files.writeString(directory.resolve("saying"), saying);
        Files.writeString(directory.resolve("code"), code);

        final Run run = build(directory, project(new View(true)));

        assertThat(run.output().lines())
                .as("the list of what failed: %s", run.output())
                .contains("porelo: package archives that failed: deb.debian.org");
        assertThat(run.output().lines().filter(line -> line.startsWith("porelo: apt-get update")))
                .as("each change of the mirror")
                .isNotEmpty()
                .allMatch(
                        line ->
                                line.startsWith(
                                        "porelo: apt-get update failed at deb.debian.org;"));
    }

    @Test
    void ubuntusOwnPackageWithoutABrowserFailsTheBuildAndNamesDebiansArchive(
            @TempDir final Path directory) throws Exception {
        base(directory, "apt-get", "ID=ubuntu VERSION_ID=24.04");
        Files.writeString(
                directory.resolve("etc/apt/sources.list.d/ubuntu.sources"), UBUNTU_SOURCES);
        Files.writeString(directory.resolve("snap"), "");

        final Run run = build(directory, project(new View(true)));

        assertThat(run.code()).as(run.output()).isNotZero();
        assertThat(run.output().lines())
                .anyMatch(
                        line ->
                                line.startsWith("porelo: no browser was installed")
                                        && line.contains("deb.debian.org"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Xvnc", "openbox", "setxkbmap", "xdpyinfo", "xdotool", "import"})
    void aProgramThePackagesDidNotBringFailsTheBuildByItsName(
            final String program, @TempDir final Path directory) throws Exception {
        base(directory, "apk", "ID=alpine");
        Files.writeString(directory.resolve("lacking"), program);

        final Run run = build(directory, project(new View(false)));

        assertThat(run.code()).as(run.output()).isNotZero();
        assertThat(run.output()).contains("the view's packages brought no " + program + " in ");
    }

    @Test
    void aBrowserThatIsNotThereFailsTheBuildRatherThanStartingItself(@TempDir final Path directory)
            throws Exception {
        base(directory, "apk", "ID=alpine");
        Files.writeString(directory.resolve("lacking"), "chromium");
        // What an earlier starter or a base's own leaves under both names.
        final Path starter =
                Files.writeString(directory.resolve("usr/local/bin/chromium"), "#!/bin/sh\n");
        assertThat(starter.toFile().setExecutable(true)).isTrue();
        Files.createSymbolicLink(directory.resolve("usr/bin/chromium"), starter);

        final Run run = build(directory, project(new View(true)));

        assertThat(run.code()).as(run.output()).isNotZero();
        assertThat(run.output()).contains("porelo: the browser installed in a-base:1 is neither");
        assertThat(starter).doesNotExist();
    }

    @Test
    void aLinkUnderTheStartersNameIsReplacedAndNotWrittenThrough(@TempDir final Path directory)
            throws Exception {
        base(directory, "apk", "ID=alpine");
        Files.createSymbolicLink(
                directory.resolve("usr/local/bin/chromium"),
                directory.resolve("usr/bin/chromium").toAbsolutePath());

        final Run run = build(directory, project(new View(true)));

        assertThat(run.code()).as(run.output()).isZero();
        assertThat(directory.resolve("usr/bin/chromium")).content().contains("the real one");
        assertThat(directory.resolve("usr/local/bin/chromium")).isRegularFile();
    }

    @Test
    void aBaseWithNoPackageManagerIsRefusedForAView(@TempDir final Path directory)
            throws Exception {
        base(directory, "", "ID=own");

        final Run run = build(directory, project(new View(false)));

        assertThat(run.code()).as(run.output()).isNotZero();
        assertThat(run.output()).contains("a-base:1 has none of apt-get, apk and dnf");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void theRecordNamesWhatTheViewAdds(final boolean browser, @TempDir final Path directory)
            throws Exception {
        base(directory, "apt-get", "ID=debian VERSION_ID=13");
        final Project project = project(new View(browser));
        final Run run = build(directory, project);

        final List<String> recorded =
                ImageSettings.of(project, "a", List.of(), "b", "", "").tools();

        assertThat(recorded).startsWith(Containerfile.TOOLS.toArray(String[]::new));
        assertThat(recorded.subList(Containerfile.TOOLS.size(), recorded.size()))
                .as("the list a person reads is what the layer installed")
                .containsExactly(installs(run).getFirst().split(" "));
        assertThat(ImageSettings.of(project(null), "a", List.of(), "b", "", "").tools())
                .isEqualTo(Containerfile.TOOLS);
    }
}
