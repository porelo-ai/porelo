package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.core.project.TaskVariables;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Golden-file test for {@link Containerfile}.
 *
 * <p>The fixture is compared byte for byte. When Containerfile generation moves to a template
 * engine, this test is what decides whether the generated image is still the same image.
 */
class ContainerfileTest {

    @Test
    void buildThreadHintReachesSnippetsAndAgentLayersWithoutRebuildingPackages() {
        final Project project =
                Project.builder()
                        .name("uc")
                        .description("")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("ubuntu:24.04")
                        .imageSnippet("RUN nproc")
                        .build();
        final ImageLayers layers =
                new ImageLayers(List.of("RUN echo root-tooling"), List.of("RUN echo user-tooling"))
                        .and(project.imageSnippetLines(), List.of());

        final String rendered = Containerfile.render(project, layers);

        assertThat(rendered.lines().toList())
                .as("RUN worker pools need the hint after packages, before every contributed layer")
                .containsSubsequence(
                        "RUN set -eux; \\",
                        "ARG OMP_NUM_THREADS",
                        "ARG PORELO_LAYER_EPOCH=0",
                        "RUN echo root-tooling",
                        "RUN nproc",
                        "USER agent",
                        "RUN echo user-tooling");
        assertThat(rendered.indexOf("ARG OMP_NUM_THREADS"))
                .as("changing the hint must keep all package installation cached")
                .isGreaterThan(rendered.indexOf("dnf install -y $missing"));
        assertThat(rendered).doesNotContain("ENV OMP_NUM_THREADS");
    }

    @Test
    void rendersTheExpectedFile() throws IOException {

        final Project project =
                Project.builder()
                        .name("uc")
                        .description("Ultimate Container")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("ubuntu:24.04")
                        .imageSnippet(null)
                        .build();

        // The mirror lines are MirrorListsTest's, so a changed shared list changes no golden file.
        assertThat(Containerfile.render(project).replaceAll("(?m)^ {12}'https?://.*\\n", ""))
                .isEqualTo(golden("Containerfile.uc"));
    }

    @Test
    void theImageSetsTheFixedValuesItsRefusalPromises() {

        final Project project =
                Project.builder()
                        .name("uc")
                        .description("")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("ubuntu:24.04")
                        .imageSnippet(null)
                        .build();
        final List<String> environment =
                Containerfile.render(project)
                        .lines()
                        .filter(line -> line.startsWith("ENV "))
                        .toList();

        for (final String name : List.of("PATH", "LANG")) {
            assertThat(environment.stream().filter(line -> line.startsWith("ENV " + name + "=")))
                    .as("removing %s must leave the task with the value its refusal promises", name)
                    .containsExactly("ENV " + name + "=" + TaskVariables.value(name));
        }
    }

    @Test
    void aBinaryTheAgentLeavesInItsOwnBinFolderNeverShadowsARootOwnedOne() {

        // The agent owns ~/.local/bin: a 'pi' it drops there was found before the root-owned
        // wrapper in /usr/local/bin, and was what the next start ran. It stays on PATH, last, for
        // what the agent installs for its own use.
        final Project project =
                Project.builder()
                        .name("uc")
                        .description("")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("ubuntu:24.04")
                        .imageSnippet(null)
                        .build();
        final String path =
                Containerfile.render(project)
                        .lines()
                        .filter(line -> line.startsWith("ENV PATH="))
                        .findFirst()
                        .orElseThrow()
                        .substring("ENV PATH=".length());

        assertThat(List.of(path.split(":")))
                .containsExactly("/usr/local/bin", "/usr/bin", "/bin", "/home/agent/.local/bin");
    }

    @Test
    void everyTaskImageGetsTheOptionalToolsWhereItCanAndNoImageFailsForWantOfThem() {

        // An agent that evaluates Python warned at every start in 'default': its image had no
        // Python, and a person cannot change 'default'.
        final String rendered =
                Containerfile.render(
                        Project.builder()
                                .name("default")
                                .description("")
                                .securityClass(SecurityClass.GUARDED)
                                .baseImage("ubuntu:24.04")
                                .imageSnippet(null)
                                .build());

        assertThat(rendered)
                .contains("command -v python3 >/dev/null 2>&1 || missing=\"$missing python3\";")
                .contains("command -v less >/dev/null 2>&1 || missing=\"$missing less\";")
                .contains("command -v unzip >/dev/null 2>&1 || missing=\"$missing unzip\";")
                .contains("if command -v xz >/dev/null 2>&1; then :;")
                .contains("apt-get install -y --no-install-recommends $missing")
                .contains("apk add --no-cache $missing")
                .contains("dnf install -y $missing");
        final String step = rendered.substring(rendered.indexOf("command -v python3"));
        assertThat(step.substring(0, step.indexOf("    fi")))
                .as("an image with no package manager still builds")
                .doesNotContain("exit 1");
    }

    @Test
    void aBaseThatBringsPython3AndTheUnpackersButNoLessGetsLessAlone(@TempDir Path directory)
            throws Exception {
        final Run run = runOptionalToolsStep(directory, "python3", "unzip", "xz", "apt-get");

        assertThat(run.code()).as("the build goes on: %s", run.output()).isZero();
        assertThat(run.log())
                .as("the base's own python3 is not joined by the distribution's")
                .contains("install -y --no-install-recommends less")
                .doesNotContain("python3", "unzip", "xz");
    }

    @ParameterizedTest
    @CsvSource({
        "apt-get,install -y --no-install-recommends unzip xz-utils",
        "apk,add --no-cache unzip xz",
        "dnf,install -y unzip xz"
    })
    void aBaseWithoutUnzipAndXzGetsThemByTheNamesOfItsPackageManager(
            final String manager, final String asked, @TempDir final Path directory)
            throws Exception {
        final Run run = runOptionalToolsStep(directory, "python3", "less", manager);

        assertThat(run.code()).as("the build goes on: %s", run.output()).isZero();
        assertThat(run.log().lines().map(String::strip)).contains(asked);
    }

    @Test
    void aBaseWithEveryOptionalToolAsksNoPackageManager(@TempDir Path directory) throws Exception {
        final Run run =
                runOptionalToolsStep(directory, "python3", "less", "unzip", "xz", "apt-get");

        assertThat(run.code()).as("the build goes on: %s", run.output()).isZero();
        assertThat(run.log()).isEmpty();
    }

    @Test
    void aBaseWithNoPackageManagerBuildsAndSaysWhichToolIsMissing(@TempDir Path directory)
            throws Exception {
        final Run run = runOptionalToolsStep(directory, "python3");

        assertThat(run.code()).as("the build goes on: %s", run.output()).isZero();
        assertThat(run.output())
                .contains("no less unzip xz in ubuntu:24.04 and no package manager to add it");
    }

    /** Runs the optional tools' step where only the named programs are there, each a stand-in. */
    private static Run runOptionalToolsStep(Path directory, String... present) throws Exception {
        final String rendered =
                Containerfile.render(
                        Project.builder()
                                .name("uc")
                                .description("")
                                .securityClass(SecurityClass.GUARDED)
                                .baseImage("ubuntu:24.04")
                                .imageSnippet(null)
                                .build());
        final int start = rendered.lastIndexOf('\n', rendered.indexOf("command -v python3")) + 1;
        final String step = rendered.substring(start, rendered.indexOf("\n\n", start));
        final Path bin = Files.createDirectories(directory.resolve("bin"));
        for (final String tool :
                List.of(
                        "cat", "cksum", "cp", "date", "grep", "mkdir", "paste", "rm", "sed", "sort",
                        "timeout")) {
            Files.createSymbolicLink(bin.resolve(tool), Path.of("/usr/bin", tool));
        }
        for (final String tool : present) {
            Files.writeString(bin.resolve(tool), "#!/bin/sh\necho \"$*\" >> \"$PWD/apt.log\"\n");
            bin.resolve(tool).toFile().setExecutable(true);
        }
        final Path script =
                Files.writeString(
                        directory.resolve("step.sh"),
                        "set -eux; missing=; \\\n"
                                + step.replace("/etc/apt/sources.list.d/", "./")
                                        .replace("/var/", "./var/")
                                + "\n");
        final ProcessBuilder builder =
                new ProcessBuilder("/bin/sh", script.toAbsolutePath().toString())
                        .directory(directory.toFile())
                        .redirectErrorStream(true);
        builder.environment().put("PATH", bin.toString());
        final Process process = builder.start();
        final String output =
                new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        final int code = process.waitFor();
        final Path log = directory.resolve("apt.log");
        return new Run(code, output, Files.exists(log) ? Files.readString(log) : "", List.of());
    }

    @Test
    void anAlpineTaskImageGetsTheGnuSplitItsSessionRecordingNeeds() {

        // The session's recording is written by GNU split, which names its files from a number
        // and so goes on after its pipe ended. Busybox's refuses that, and an Alpine task's
        // recording stayed empty: an image whose split is not GNU's gets coreutils.
        final String rendered =
                Containerfile.render(
                        Project.builder()
                                .name("uc")
                                .description("")
                                .securityClass(SecurityClass.GUARDED)
                                .baseImage("alpine:3.20")
                                .imageSnippet(null)
                                .build());
        final String step = rendered.substring(rendered.indexOf("if command -v curl"));
        final String tools = step.substring(0, step.indexOf("    fi"));

        assertThat(tools)
                .as("an image that has the other tools but busybox's split is still prepared")
                .contains("&& split --version >/dev/null 2>&1 \\")
                .contains(
                        "apk add --no-cache curl ca-certificates git openssh-client tmux setpriv"
                                + " coreutils bind-tools socat bash;");
    }

    @Test
    void theAgentsUserIsMadeWithWhatTheBaseHas(@TempDir Path directory) throws Exception {
        final String rendered =
                Containerfile.render(
                        Project.builder()
                                .name("uc")
                                .description("")
                                .securityClass(SecurityClass.GUARDED)
                                .baseImage("alpine:3.22")
                                .imageSnippet(null)
                                .build());
        final int start = rendered.indexOf("RUN id -u agent") + "RUN ".length();
        final String step = rendered.substring(start, rendered.indexOf("\n\n", start));

        assertThat(madeWith(Files.createDirectories(directory.resolve("alpine")), step, "adduser"))
                .isEqualTo("adduser -D -s /bin/bash agent\n");
        // Debian's adduser is another program, which knows none of these options.
        assertThat(
                        madeWith(
                                Files.createDirectories(directory.resolve("debian")),
                                step,
                                "adduser",
                                "useradd"))
                .isEqualTo("useradd --create-home --shell /bin/bash agent\n");
    }

    /** Runs the user's step on a base without the user, where only the named programs are there. */
    private static String madeWith(final Path directory, final String step, final String... present)
            throws Exception {
        final Path called = directory.resolve("called");
        for (final String tool : present) {
            Files.writeString(
                    directory.resolve(tool),
                    "#!/bin/sh\necho \"" + tool + " $*\" >> '" + called + "'\n");
            directory.resolve(tool).toFile().setExecutable(true);
        }
        final ProcessBuilder builder =
                new ProcessBuilder("/bin/sh", "-c", step).redirectErrorStream(true);
        builder.environment().put("PATH", directory.toString());
        final Process process = builder.start();
        final String output =
                new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor()).as(output).isZero();
        return Files.readString(called);
    }

    @Test
    void everyPackageManagerInstallsTheLookupToolTheNetworkProbeRunsByItsPath() {

        // The start's probe asks names inside the task with dig, by its absolute path and as the
        // agent's user. An image that had the other tools but no dig skipped the step and left
        // every start unable to show its block holding.
        final String rendered =
                Containerfile.render(
                        Project.builder()
                                .name("uc")
                                .description("")
                                .securityClass(SecurityClass.GUARDED)
                                .baseImage("ubuntu:24.04")
                                .imageSnippet(null)
                                .build());
        final String step = rendered.substring(rendered.indexOf("if command -v curl"));
        final String tools = step.substring(0, step.indexOf("    fi"));

        assertThat(tools)
                .as("the step is skipped only where the probe's dig is at its path")
                .contains("&& [ -x " + ProbeDns.DIG + " ] ")
                .contains(
                        "apt-get install -y --no-install-recommends curl ca-certificates git"
                                + " openssh-client tmux util-linux bind9-dnsutils")
                .contains("tmux setpriv coreutils bind-tools ")
                .contains("tmux util-linux bind-utils ");
    }

    @Test
    void everyPackageManagerInstallsTheForwarderByItsPathAndAnImageWithoutItIsRefusedByItsName() {

        final String rendered =
                Containerfile.render(
                        Project.builder()
                                .name("uc")
                                .description("")
                                .securityClass(SecurityClass.GUARDED)
                                .baseImage("ubuntu:24.04")
                                .imageSnippet(null)
                                .build());
        final String step = rendered.substring(rendered.indexOf("if command -v curl"));
        final String tools = step.substring(0, step.indexOf("    fi"));

        assertThat(tools)
                .as("without it a task reaches neither its resolver nor its proxy")
                .contains("&& [ -x /usr/bin/socat ]; then :;")
                .contains("tmux util-linux bind9-dnsutils socat \\")
                .contains("tmux setpriv coreutils bind-tools socat bash;")
                .contains("tmux util-linux bind-utils socat && dnf clean all;")
                .contains("echo 'no curl/git/ssh/tmux/setpriv/dig/socat and no known package");
    }

    @Test
    void leavesADebianStanzaAloneUnderTheDefaultUbuntuMirror(@TempDir Path directory)
            throws Exception {

        // A default Ubuntu mirror must not make Debian package installation fail.
        final Project project =
                Project.builder()
                        .name("uc")
                        .description("")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("python:3.13-slim")
                        .imageSnippet(null)
                        .build();
        final Path debian = Files.writeString(directory.resolve("debian.sources"), debianSources());
        final Path ubuntu = Files.writeString(directory.resolve("ubuntu.sources"), ubuntuSources());

        rewriteSources(project, directory);

        assertThat(Files.readString(debian))
                .as("Debian keeps its release and security archives under the Ubuntu default")
                .isEqualTo(debianSources());
        assertThat(Files.readString(ubuntu))
                .as("both Ubuntu stanzas use the default mirror without changing suites or keys")
                .isEqualTo(
                        ubuntuSources()
                                .replace(
                                        "http://archive.ubuntu.com/ubuntu/",
                                        Project.DEFAULT_PACKAGE_SOURCES.getFirst())
                                .replace(
                                        "http://security.ubuntu.com/ubuntu/",
                                        Project.DEFAULT_PACKAGE_SOURCES.getFirst()));
    }

    @Test
    void rewritesTheDebianStanzaButNotTheSecurityOneForADebianMirror(@TempDir Path directory)
            throws Exception {

        // The main archive does not serve security suites, even on the same host.
        final Project project = projectWithSources(List.of("http://deb.debian.org/debian/"));
        final Path debian = Files.writeString(directory.resolve("debian.sources"), debianSources());
        final Path ubuntu = Files.writeString(directory.resolve("ubuntu.sources"), ubuntuSources());

        rewriteSources(project, directory);

        assertThat(Files.readString(debian))
                .as("only the main Debian archive changes; the security stanza stays usable")
                .isEqualTo(
                        debianSources()
                                .replace(
                                        "http://deb.debian.org/debian\n",
                                        "http://deb.debian.org/debian/\n"));
        assertThat(Files.readString(ubuntu))
                .as("a Debian mirror does not serve Ubuntu suites")
                .isEqualTo(ubuntuSources());
    }

    @Test
    void aCacheWithoutAnArchivePathReplacesEveryStanza(@TempDir Path directory) throws Exception {

        // A cache can serve multiple archives and must still receive every package request.
        final Project project = projectWithSources(List.of("http://cache.example.test:3142/"));
        final Path debian = Files.writeString(directory.resolve("debian.sources"), debianSources());
        final Path ubuntu = Files.writeString(directory.resolve("ubuntu.sources"), ubuntuSources());

        rewriteSources(project, directory);

        assertThat(Files.readString(debian))
                .as("the cache replaces both Debian archives and preserves all other fields")
                .isEqualTo(
                        debianSources()
                                .replaceAll(
                                        "(?m)^URIs:.*", "URIs: http://cache.example.test:3142/"));
        assertThat(Files.readString(ubuntu))
                .as("the cache also replaces both Ubuntu archives")
                .isEqualTo(
                        ubuntuSources()
                                .replaceAll(
                                        "(?m)^URIs:.*", "URIs: http://cache.example.test:3142/"));
    }

    @Test
    void aProjectsSourcesGiveEachStanzaOneMirrorAndKeepTheRestInReserve(@TempDir Path directory)
            throws Exception {

        // apt spreads its requests over every URI of a line, so a second one beside the first is a
        // tax on every update; it waits for the first to fail instead.
        final Project project =
                projectWithSources(
                        List.of(
                                "http://first.example.test/ubuntu/",
                                "http://second.example.test/ubuntu/"));
        final Path ubuntu = Files.writeString(directory.resolve("ubuntu.sources"), ubuntuSources());

        rewriteSources(project, directory);

        assertThat(Files.readString(ubuntu))
                .isEqualTo(
                        ubuntuSources()
                                .replace(
                                        "http://archive.ubuntu.com/ubuntu/",
                                        "http://first.example.test/ubuntu/")
                                .replace(
                                        "http://security.ubuntu.com/ubuntu/",
                                        "http://first.example.test/ubuntu/"));
    }

    @Test
    void aMirrorThatFailsGivesWayToTheNextOneAtATime(@TempDir Path directory) throws Exception {

        // A host's task image build ended when azure's mirror failed (2026-11-11): one mirror is
        // the default on purpose, but one that fails outright must not end the build.
        final Project project = projectWithSources(List.of("http://127.0.0.1:9/ubuntu/"));
        Files.writeString(directory.resolve("ubuntu.sources"), ubuntuSources());
        rewriteSources(project, directory);

        final Run run = runAptStep(project, directory, "127.0.0.1:9", false);

        assertThat(run.code()).as("the build goes on: %s", run.output()).isZero();
        assertThat(run.updates())
                .as("one mirror per update, the project's first, then the defaults in order")
                .containsExactly(
                        "http://127.0.0.1:9/ubuntu/", Project.DEFAULT_PACKAGE_SOURCES.getFirst());
        assertThat(run.output())
                .as("each switch is said in the build's output")
                .contains(
                        "porelo: apt-get update failed at 127.0.0.1:9; trying the next mirror, "
                                + Project.DEFAULT_PACKAGE_SOURCES.getFirst());
        assertThat(run.log()).contains("install -y --no-install-recommends curl");
    }

    @Test
    void theBuildFailsOnlyWhenEveryMirrorHasFailed(@TempDir Path directory) throws Exception {
        final Project project =
                Project.builder()
                        .name("uc")
                        .description("")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("ubuntu:24.04")
                        .imageSnippet(null)
                        .build();
        Files.writeString(directory.resolve("ubuntu.sources"), ubuntuSources());
        rewriteSources(project, directory);

        final Run run = runAptStep(project, directory, "http", true);

        assertThat(run.code()).as("every mirror failed: %s", run.output()).isNotZero();
        assertThat(run.updates())
                .containsExactly(
                        Project.DEFAULT_PACKAGE_SOURCES.getFirst(),
                        "http://archive.ubuntu.com/ubuntu/",
                        "http://mirrors.edge.kernel.org/ubuntu/",
                        "http://ftp.fau.de/ubuntu/");
        assertThat(run.output().lines())
                .contains(
                        "porelo: apt-get update failed at ftp.fau.de; no mirror is left",
                        "porelo: package archives that failed: archive.ubuntu.com,"
                                + "azure.archive.ubuntu.com,ftp.fau.de,mirrors.edge.kernel.org");
        assertThat(run.log()).doesNotContain("install");
    }

    @Test
    void whenEveryMirrorOnlyWarnsTheInstallRunsOnTheFirstOnesLists(@TempDir Path directory)
            throws Exception {

        // A warning still moves on to the next mirror, but a mirror that answered with some lists
        // is not a reason to stop: the old recipe installed from them, and the install's own error
        // is the honest answer when they are not enough.
        final Project project =
                Project.builder()
                        .name("uc")
                        .description("")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("ubuntu:24.04")
                        .imageSnippet(null)
                        .build();
        final Path ubuntu = Files.writeString(directory.resolve("ubuntu.sources"), ubuntuSources());
        rewriteSources(project, directory);
        final String first = Files.readString(ubuntu);

        final Run run = runAptStep(project, directory, "http", false);

        assertThat(run.code()).as("the step goes on: %s", run.output()).isZero();
        assertThat(run.updates())
                .as("each mirror once, then the first that warned again for its lists")
                .containsExactly(
                        Project.DEFAULT_PACKAGE_SOURCES.getFirst(),
                        "http://archive.ubuntu.com/ubuntu/",
                        "http://mirrors.edge.kernel.org/ubuntu/",
                        "http://ftp.fau.de/ubuntu/",
                        Project.DEFAULT_PACKAGE_SOURCES.getFirst());
        assertThat(Files.readString(ubuntu))
                .as("the first mirror's sources are back")
                .isEqualTo(first);
        assertThat(run.output()).doesNotContain("no mirror is left");
        assertThat(run.log()).contains("install -y --no-install-recommends curl");
        assertThat(directory.resolve("var/tmp")).as("nothing is left behind").isEmptyDirectory();
    }

    @Test
    void aMirrorThatWouldChangeNothingIsNotTriedAgain(@TempDir Path directory) throws Exception {

        // A Debian base under the Ubuntu defaults: no Ubuntu mirror serves it, and deb.debian.org
        // is the one it already has, so a failed update is not repeated against the same host.
        // Debian's other mirrors follow.
        final Project project =
                Project.builder()
                        .name("uc")
                        .description("")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("python:3.13-slim")
                        .imageSnippet(null)
                        .build();
        Files.writeString(directory.resolve("debian.sources"), debianSources());
        rewriteSources(project, directory);

        final Run run = runAptStep(project, directory, "http", true);

        assertThat(run.code()).isNotZero();
        assertThat(run.updates())
                .containsExactly(
                        "http://deb.debian.org/debian",
                        "http://cloudfront.debian.net/debian/",
                        "http://mirrors.edge.kernel.org/debian/",
                        "http://ftp.fau.de/debian/");
    }

    @Test
    void aDebianMirrorFallsBackToDebiansOwn(@TempDir Path directory) throws Exception {
        final Project project = projectWithSources(List.of("http://127.0.0.1:9/debian/"));
        Files.writeString(directory.resolve("debian.sources"), debianSources());
        rewriteSources(project, directory);

        final Run run = runAptStep(project, directory, "127.0.0.1:9", false);

        assertThat(run.code()).as(run.output()).isZero();
        assertThat(run.updates())
                .containsExactly("http://127.0.0.1:9/debian/", "http://deb.debian.org/debian/");
    }

    @Test
    void aDebianMirrorIsLeftTogetherWithItsSecurityMirror(@TempDir Path directory)
            throws Exception {

        // Left behind, the security stanza would fail or stall the next mirror's attempt too.
        final Project project =
                Project.builder()
                        .name("uc")
                        .description("")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("python:3.13-slim")
                        .imageSnippet(null)
                        .build();
        Files.writeString(directory.resolve("debian.sources"), debianSources());

        final Run run = runAptStep(project, directory, "http://deb.debian.org", false);

        assertThat(run.code()).as(run.output()).isZero();
        assertThat(Files.readString(directory.resolve("debian.sources")))
                .contains("URIs: http://cloudfront.debian.net/debian/")
                .contains("URIs: http://cloudfront.debian.net/debian-security/")
                .doesNotContain("deb.debian.org");
    }

    @Test
    void downloadedPackagesStayInABuildCacheAndTheListsDoNot() {

        // A rebuild fetches only what changed; the lists are fetched each time, so an image
        // installs against today's archive.
        final String rendered =
                Containerfile.render(
                        Project.builder()
                                .name("uc")
                                .description("")
                                .securityClass(SecurityClass.GUARDED)
                                .baseImage("ubuntu:24.04")
                                .imageSnippet(null)
                                .build());
        final String mount =
                "RUN --mount=type=cache,id=porelo-apt-ubuntu-24.04,"
                        + "target=/var/cache/apt/archives,sharing=locked set -eux; \\";
        assertThat(rendered.lines().filter(mount::equals)).as("both apt steps").hasSize(2);
        assertThat(rendered)
                .contains("'Binary::apt::APT::Keep-Downloaded-Packages \"true\";'")
                .contains("rm -f /etc/apt/apt.conf.d/docker-clean;")
                .doesNotContain("target=/var/lib/apt/lists");
        assertThat(rendered.lines().filter(line -> line.contains("rm -rf /var/lib/apt/lists/*")))
                .hasSize(2);
        assertThat(rendered.lines().filter(line -> line.strip().equals("porelo_fetch \\")))
                .as("both apt steps go on to the next mirror")
                .hasSize(2);
    }

    @Test
    void aMirrorThatTricklesIsLeftWithinTheBoundAndNamed(@TempDir Path directory) throws Exception {
        final Project project = projectWithSources(List.of("http://slow.example.test/ubuntu/"));
        Files.writeString(directory.resolve("ubuntu.sources"), ubuntuSources());
        rewriteSources(project, directory);

        final Run run = runSlowStep(project, directory, "update", "slow.example.test", "tmux");

        assertThat(run.code()).as("the build goes on: %s", run.output()).isZero();
        assertThat(run.updates())
                .as("the project's own source first, then the next")
                .containsExactly(
                        "http://slow.example.test/ubuntu/",
                        Project.DEFAULT_PACKAGE_SOURCES.getFirst());
        assertThat(run.output())
                .contains(
                        "porelo: slow.example.test stalled in apt-get update after 1 s;"
                                + " trying the next mirror, "
                                + Project.DEFAULT_PACKAGE_SOURCES.getFirst());
    }

    @Test
    void aMirrorThatTricklesInThePackageDownloadIsLeftToo(@TempDir Path directory)
            throws Exception {
        final Project project = projectWithSources(List.of("http://slow.example.test/ubuntu/"));
        Files.writeString(directory.resolve("ubuntu.sources"), ubuntuSources());
        rewriteSources(project, directory);

        final Run run = runSlowStep(project, directory, "install", "slow.example.test", "tmux");

        assertThat(run.code()).as("the build goes on: %s", run.output()).isZero();
        assertThat(run.output())
                .contains("porelo: slow.example.test stalled in the package download after 1 s;");
        assertThat(run.log()).contains("--download-only");
    }

    @Test
    void theOnlyMirrorLeftIsNotCut(@TempDir Path directory) throws Exception {

        // A cache without an archive path replaces every URIs line, so no other entry would change
        // a stanza, and cutting it would end a build that only is slow.
        final Project project = projectWithSources(List.of("http://cache.example.test:3142/"));
        Files.writeString(directory.resolve("ubuntu.sources"), ubuntuSources());
        rewriteSources(project, directory);

        final Run run = runSlowStep(project, directory, "update", "cache.example.test", "tmux");

        assertThat(run.code()).as("the slow build passes: %s", run.output()).isZero();
        assertThat(run.output()).doesNotContain(" stalled in ");
    }

    @Test
    void afterAStallTheNextStepStaysOnTheMirrorThatWorkedAndIsNotCut(@TempDir Path directory)
            throws Exception {
        final Project project = projectWithSources(List.of("http://slow.example.test/ubuntu/"));
        Files.writeString(directory.resolve("ubuntu.sources"), ubuntuSources());
        rewriteSources(project, directory);
        runSlowStep(project, directory, "update", "slow.example.test", "tmux");
        Files.delete(directory.resolve("updates.log"));

        final Run run = runSlowStep(project, directory, "update", "example.test|azure", "python3");

        assertThat(run.code()).as("a slow settled mirror passes: %s", run.output()).isZero();
        assertThat(run.updates())
                .as("the stalled mirror is not asked again")
                .containsExactly(Project.DEFAULT_PACKAGE_SOURCES.getFirst());
        assertThat(directory.resolve("var/tmp")).as("nothing is left behind").isEmptyDirectory();
    }

    @Test
    void aMirrorWhoseDownloadFailsGivesWayToo(@TempDir Path directory) throws Exception {
        final Project project = projectWithSources(List.of("http://slow.example.test/ubuntu/"));
        Files.writeString(directory.resolve("ubuntu.sources"), ubuntuSources());
        rewriteSources(project, directory);

        final Run run = runSlowStep(project, directory, "fails", "slow.example.test", "tmux");

        assertThat(run.code()).as("the build goes on: %s", run.output()).isZero();
        assertThat(run.output())
                .contains(
                        "porelo: the package download failed at slow.example.test;"
                                + " trying the next mirror, ");
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "update | slow.example.test | deb.debian.org stalled in apt-get update",
                "update | none | deb.debian.org,slow.example.test stalled in apt-get update",
                "update | slow.example.test deb.debian.org"
                        + " | one of deb.debian.org,slow.example.test stalled in apt-get update",
                "--download-only | slow.example.test"
                        + " | one of deb.debian.org,slow.example.test stalled in the package download"
            })
    void aStallNamesTheArchivesWithoutAnAnswerElseSaysItIsOneOfThem(
            String part, String answered, String named, @TempDir Path directory) throws Exception {
        final Project project = projectWithSources(List.of("http://slow.example.test/ubuntu/"));
        Files.writeString(directory.resolve("ubuntu.sources"), ubuntuSources());
        rewriteSources(project, directory);
        Files.writeString(
                directory.resolve("porelo-debian.list"),
                "deb [signed-by=/a.gpg] http://deb.debian.org/debian bookworm main\n");

        final Run run =
                runStep(
                        project,
                        directory,
                        "tmux",
                        """
                        #!/bin/sh
                        case "$*" in *%s*) ;; *) exit 0 ;; esac
                        grep -q slow.example.test ubuntu.sources || exit 0
                        for host in %s; do
                            [ $host = none ] || echo "Get:1 http://$host/ubuntu noble InRelease [256 kB]"
                        done
                        sleep 3
                        """
                                .formatted(part, answered));

        assertThat(run.code()).as("the build goes on: %s", run.output()).isZero();
        assertThat(run.output().lines())
                .anyMatch(line -> line.startsWith("porelo: " + named + " after 1 s; trying "));
    }

    @Test
    void anArchiveThatFailedBeforeAnotherStalledIsNamedToo(@TempDir Path directory)
            throws Exception {
        final Project project = projectWithSources(List.of("http://slow.example.test/ubuntu/"));
        Files.writeString(directory.resolve("ubuntu.sources"), ubuntuSources());
        rewriteSources(project, directory);
        Files.writeString(
                directory.resolve("porelo-debian.list"),
                "deb [signed-by=/a.gpg] http://deb.debian.org/debian bookworm main\n");

        final Run run =
                runStep(
                        project,
                        directory,
                        "tmux",
                        """
                        #!/bin/sh
                        case "$*" in *update*) ;; *) exit 0 ;; esac
                        grep -q slow.example.test ubuntu.sources || exit 0
                        echo "Err:1 http://deb.debian.org/debian bookworm InRelease"
                        sleep 3
                        """);

        assertThat(run.output().lines())
                .as("the one that stalled and the one that failed: %s", run.output())
                .anyMatch(
                        line ->
                                line.startsWith(
                                        "porelo: slow.example.test stalled in apt-get update after 1 s,"
                                                + " deb.debian.org failed; trying "));
    }

    @Test
    void theUserAndPasswordOfAnAddressAreNotInTheMessages(@TempDir Path directory)
            throws Exception {
        final Project project =
                projectWithSources(
                        List.of(
                                "http://me:sec@ret@slow.example.test/ubuntu/",
                                "http://me:sec@ret@next.example.test/ubuntu/"));
        Files.writeString(directory.resolve("ubuntu.sources"), ubuntuSources());
        rewriteSources(project, directory);

        final Run run = runSlowStep(project, directory, "update", "slow.example.test", "tmux");

        assertThat(run.output().lines().filter(line -> line.startsWith("porelo: ")))
                .containsExactly(
                        "porelo: slow.example.test stalled in apt-get update after 1 s;"
                                + " trying the next mirror, http://next.example.test/ubuntu/");
    }

    /**
     * Runs an apt step with a stand-in apt-get that takes three seconds, or fails, in one of its
     * two parts while a URIs line matches the pattern; the bound is cut to one second.
     */
    private static Run runSlowStep(
            Project project, Path directory, String part, String slow, String step)
            throws Exception {
        final String act =
                part.equals("fails")
                        ? "echo 'E: Failed to fetch http://slow.example.test/ubuntu/pool/main/l/less/less_590_amd64.deb"
                                + "  Unable to connect to slow.example.test:80:'; exit 100"
                        : "sleep 3";
        return runStep(
                project,
                directory,
                step,
                """
                #!/bin/sh
                echo "$*" >> "$PWD/apt.log"
                case "$*" in update*) part=update ;; *--download-only*) part=install ;; *) exit 0 ;; esac
                [ $part = update ] && sed -n 's/^URIs: //p' ./*.sources | head -1 >> "$PWD/updates.log"
                if [ $part = %s ] && grep -Eq '^URIs:.*(%s)' ./*.sources; then %s; fi
                exit 0
                """
                        .formatted(part.equals("fails") ? "install" : part, slow, act));
    }

    private record Run(int code, String output, String log, List<String> updates) {}

    /**
     * Runs the image's first apt step against the sources in the directory, with a stand-in apt-get
     * whose update fails while a URIs line contains the given text: with apt's warning and exit 0,
     * as apt answers a refusing mirror, and with exit 100 too where it refuses.
     */
    private static Run runAptStep(Project project, Path directory, String failing, boolean refuses)
            throws Exception {
        return runStep(
                project,
                directory,
                "tmux",
                """
                #!/bin/sh
                echo "$*" >> "$PWD/apt.log"
                if [ "$1" = update ]; then
                    sed -n 's/^URIs: //p' ./*.sources | head -1 >> "$PWD/updates.log"
                    if grep -q '^URIs:.*%1$s' ./*.sources; then
                        # What apt does for a mirror that refuses: a warning, and success.
                        sed -n -E 's#^URIs: (.*%1$s.*[^/])/*$#W: Failed to fetch \\1/dists/noble/InRelease  Could not connect#p' ./*.sources
                        echo 'W: Some index files failed to download. They have been ignored, or old ones used instead.'
                        %2$s
                    fi
                fi
                exit 0
                """
                        .formatted(failing, refuses ? "exit 100" : ":"));
    }

    /** Runs the apt step whose first line looks for the tool, with a stand-in apt-get. */
    private static Run runStep(Project project, Path directory, String tool, String aptGet)
            throws Exception {
        final String rendered = Containerfile.render(project);
        final int run = rendered.indexOf("command -v " + tool + " >/dev/null 2>&1");
        final int start = rendered.indexOf("    elif command -v apt-get", run);
        final String step =
                rendered.substring(start, rendered.indexOf("    elif command -v apk", start));
        final int end = rendered.indexOf("\n    fi", start);
        final String after = rendered.substring(end + 1, rendered.indexOf("\n\n", end));
        final Path bin = Files.createDirectories(directory.resolve("bin"));
        Files.writeString(bin.resolve("apt-get"), aptGet);
        bin.resolve("apt-get").toFile().setExecutable(true);
        final Path script =
                Files.writeString(
                        directory.resolve("step.sh"),
                        "set -eux; missing="
                                + tool
                                + ";\nif false; then :; \\\n"
                                + step.replace("/etc/apt/sources.list.d/", "./")
                                        .replace("/var/", "./var/")
                                        .replace("/etc/apt/sources.list", "./sources.list")
                                        .replace("porelo_bound=180", "porelo_bound=1")
                                + after.strip().replace("/var/", "./var/")
                                + "\n");
        final ProcessBuilder builder =
                new ProcessBuilder("/bin/sh", script.toAbsolutePath().toString())
                        .directory(directory.toFile())
                        .redirectErrorStream(true);
        builder.environment().put("PATH", bin + ":" + System.getenv("PATH"));
        final Process process = builder.start();
        final String output =
                new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        final int code = process.waitFor();
        final Path log = directory.resolve("apt.log");
        final Path updates = directory.resolve("updates.log");
        return new Run(
                code,
                output,
                Files.exists(log) ? Files.readString(log) : "",
                Files.exists(updates) ? Files.readAllLines(updates) : List.of());
    }

    private static final Pattern URIS = Pattern.compile("(?m)^URIs: (.*)$");

    @Test
    void neverTwoMirrorsSideBySide(@TempDir Path directory) throws Exception {
        final Project project =
                projectWithSources(
                        List.of("http://a.example.test/ubuntu/", "http://b.example.test/ubuntu/"));
        final Path ubuntu = Files.writeString(directory.resolve("ubuntu.sources"), ubuntuSources());
        rewriteSources(project, directory);
        final Matcher matcher = URIS.matcher(Files.readString(ubuntu));
        while (matcher.find()) {
            assertThat(matcher.group(1)).as("one URI per line").doesNotContain(" ");
        }
    }

    private static Project projectWithSources(List<String> sources) {
        return Project.builder()
                .name("uc")
                .description("")
                .securityClass(SecurityClass.GUARDED)
                .baseImage("python:3.13-slim")
                .imageSnippet(null)
                .packageSources(sources)
                .build();
    }

    private static void rewriteSources(Project project, Path directory) throws Exception {
        final String rendered = Containerfile.render(project);
        final int start = rendered.indexOf("        for f in ");
        final String loop =
                rendered.substring(
                        start, rendered.indexOf("        done;", start) + "        done;".length());
        final Path script =
                Files.writeString(
                        directory.resolve("rewrite.sh"),
                        "set -eu;\n"
                                + loop.replace("/etc/apt/sources.list.d/", "./")
                                        .replace("\\\n", "\n"));
        final Process process =
                new ProcessBuilder("/bin/sh", script.toAbsolutePath().toString())
                        .directory(directory.toFile())
                        .redirectErrorStream(true)
                        .start();
        final String output =
                new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor()).as("the generated rewrite succeeds: %s", output).isZero();
    }

    private static String debianSources() {
        return """
                Types: deb
                URIs: http://deb.debian.org/debian
                Suites: trixie trixie-updates
                Components: main
                Signed-By: /usr/share/keyrings/debian-archive-keyring.gpg

                Types: deb
                URIs: http://deb.debian.org/debian-security
                Suites: trixie-security
                Components: main
                Signed-By: /usr/share/keyrings/debian-archive-keyring.gpg
                """;
    }

    private static String ubuntuSources() {
        return """
                Types: deb
                URIs: http://archive.ubuntu.com/ubuntu/
                Suites: noble noble-updates noble-backports
                Components: main universe restricted multiverse
                Signed-By: /usr/share/keyrings/ubuntu-archive-keyring.gpg

                Types: deb
                URIs: http://security.ubuntu.com/ubuntu/
                Suites: noble-security
                Components: main universe restricted multiverse
                Signed-By: /usr/share/keyrings/ubuntu-archive-keyring.gpg
                """;
    }

    @Test
    void writesTheSourcesAProjectNames() {

        // The point of the key: a machine behind a corporate mirror, or one where Canonical's own
        // is the only thing reachable, says so once in the project file.
        final Project project =
                Project.builder()
                        .name("uc")
                        .description("")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("ubuntu:24.04")
                        .imageSnippet(null)
                        .packageSources(List.of("http://mirror.example.test/ubuntu/"))
                        .build();

        // The URIs line itself, not the whole file: the comment above it names the default's hosts
        // as measurements, and a naive doesNotContain trips over its own documentation.
        // The fallbacks, which the apt steps hold, come after it.
        final String rendered = Containerfile.render(project);
        assertThat(rendered.substring(0, rendered.indexOf("RUN --mount")))
                .contains("URIs: http://mirror.example.test/ubuntu/|")
                .doesNotContain("URIs: http://azure.archive.ubuntu.com");
    }

    @Test
    void refusesNamedSourcesOnABaseWithNoApt() {

        // Said rather than ignored. Somebody who names sources under an image that cannot use them
        // has an expectation nothing will meet, and a silent no-op reads as configured.
        final Project named =
                Project.builder()
                        .name("uc")
                        .description("")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("fedora:41")
                        .imageSnippet(null)
                        .packageSources(List.of("http://mirror.example.test/f/"))
                        .build();
        assertThat(Containerfile.render(named)).contains("elif true; then");

        // And a project that named nothing must still build on the same base.
        final Project silent =
                Project.builder()
                        .name("uc")
                        .description("")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("fedora:41")
                        .imageSnippet(null)
                        .build();
        assertThat(Containerfile.render(silent)).contains("elif false; then");
    }

    @Test
    void putsContributedLayersOnTheRightSideOfTheUserSwitch() {

        // An agent's download must run as the agent, or the binary lands in root's home and the
        // agent cannot execute it. Root fragments must run before the switch, or they cannot
        // install packages. Getting this backwards produces an image that builds and then fails at
        // run time.
        final Project project =
                Project.builder()
                        .name("uc")
                        .description("")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("ubuntu:24.04")
                        .imageSnippet(null)
                        .build();
        final String rendered =
                Containerfile.render(
                        project,
                        new ImageLayers(
                                List.of("RUN apt-get install -y jq"),
                                List.of(
                                        "RUN curl -o /home/agent/.local/bin/x https://example.com/x")));

        final int root = rendered.indexOf("apt-get install -y jq");
        final int switchUser = rendered.indexOf("USER agent");
        final int agent = rendered.indexOf("/home/agent/.local/bin/x");

        assertThat(root).isGreaterThan(-1).isLessThan(switchUser);
        assertThat(agent).isGreaterThan(switchUser);
    }

    @Test
    void theProjectsOwnLinesGoIntoTheImage() {

        // This is how additional tooling gets into a box.
        final Project project =
                Project.builder()
                        .name("uc")
                        .description("")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("ubuntu:24.04")
                        .imageSnippet("RUN apt-get update && apt-get install -y ripgrep\n")
                        .build();

        assertThat(project.imageSnippetLines())
                .containsExactly("RUN apt-get update && apt-get install -y ripgrep");
    }

    @Test
    void everyImageCanFetchAndVerifyADownload() {

        // Every pinned agent install needs curl, cloning the workspace needs git, and an online
        // project pushes over ssh; a base image cannot be assumed to have any of them. Without this
        // the failure is a confusing "not found" inside someone else's layer.
        assertThat(
                        Containerfile.render(
                                Project.builder()
                                        .name("uc")
                                        .description("")
                                        .securityClass(SecurityClass.GUARDED)
                                        .baseImage("ubuntu:24.04")
                                        .imageSnippet(null)
                                        .build()))
                .contains("command -v curl")
                .contains("command -v git")
                .contains("command -v ssh")
                .contains("ca-certificates");
    }

    @Test
    void saysWhichBaseImageCannotBePreparedRatherThanFailingObscurely() {

        assertThat(
                        Containerfile.render(
                                Project.builder()
                                        .name("uc")
                                        .description("")
                                        .securityClass(SecurityClass.GUARDED)
                                        .baseImage("scratch")
                                        .imageSnippet(null)
                                        .build()))
                .contains(
                        "no curl/git/ssh/tmux/setpriv/dig/socat and no known package manager in scratch");
    }

    @Test
    void carriesTheSecurityClassAsALabel() {

        final Project project =
                Project.builder()
                        .name("uc")
                        .description("")
                        .securityClass(SecurityClass.OFFLINE)
                        .baseImage("ubuntu:24.04")
                        .imageSnippet(null)
                        .build();

        assertThat(Containerfile.render(project))
                .contains("org.fuin.porelo.security-class=\"offline\"");
    }

    private String golden(String name) throws IOException {
        try (InputStream in = getClass().getResourceAsStream("/golden/" + name)) {
            assertThat(in).as("fixture /golden/" + name).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void refusesABaseImageWithPorelosRootAndMakesTheHandInDirectoriesBeforeAnythingElseCan() {

        // Checked before the project's own image lines run, which could create /porelo themselves:
        // what is refused is the base image, and what comes after is Porelo's.
        final Project project =
                Project.builder()
                        .name("uc")
                        .description("Ultimate Container")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("ubuntu:24.04")
                        .imageSnippet(null)
                        .build();
        final String rendered = Containerfile.render(project);

        assertThat(rendered)
                .contains("if [ -e /porelo ]; then")
                .contains("the base image ubuntu:24.04 already has /porelo")
                .contains("mkdir -p /porelo/files /porelo/.incoming")
                .contains("chmod 0700 /porelo/.incoming");
        assertThat(rendered.indexOf("if [ -e /porelo ]"))
                .as("the check before the agent's layers")
                .isLessThan(rendered.indexOf("ARG PORELO_LAYER_EPOCH"));
    }

    @Test
    void pinsHowMuchASessionRemembers() {

        // The figure 'porelo task attach' claims on returning. Inherited rather than pinned, it
        // would be whatever the base image or a dotfile happened to say, and an interface would
        // have nothing true to put on the screen.
        final Project project =
                Project.builder()
                        .name("uc")
                        .description("Ultimate Container")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("ubuntu:24.04")
                        .imageSnippet(null)
                        .build();

        assertThat(Containerfile.render(project))
                .contains("history-limit " + Containerfile.SCROLLBACK)
                .contains("/etc/porelo/tmux.conf");
    }

    @Test
    void aSessionFeelsLikeTheTerminalOutside() {

        // Measured 2026-10-09 with tmux 3.4 behind 'podman exec -it', against the same path without
        // tmux: Esc arrived 501 ms late, Shift+Enter and focus events not at all, and truecolour,
        // the clipboard (OSC 52), links and the title were dropped on the way out. The wheel
        // reached an agent in the alternate screen as nothing it asked for.
        final Project project =
                Project.builder()
                        .name("uc")
                        .description("")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("ubuntu:24.04")
                        .imageSnippet(null)
                        .build();

        assertThat(Containerfile.render(project))
                .contains("set -sg escape-time 10")
                .contains("set -gq extended-keys always")
                .contains("set -g focus-events on")
                .contains("set -g set-clipboard on")
                .contains("set -gq allow-passthrough on")
                .contains(
                        "set -asq terminal-features \"xterm*:RGB:clipboard:hyperlinks:focus:title:extkeys\"")
                .contains("set -g set-titles on")
                .contains("set -g mouse on")
                // PageUp alone reached an agent that writes into the history and did nothing there.
                .contains(
                        "bind -n PPage if -F \"#{alternate_on}\" \"send-keys PPage\" \"copy-mode -eu\"")
                .contains(
                        "bind -n S-PPage if -F \"#{alternate_on}\" \"send-keys S-PPage\" \"copy-mode -eu\"")
                // Scrolled back with Shift+PageUp, Shift+PageDown did nothing: it was bound neither
                // outside copy mode nor in it, so the way back down was a key a plain terminal does
                // not need.
                .contains(
                        "bind -n S-NPage if -F \"#{pane_in_mode}\" \"send-keys -X page-down\" \"send-keys S-NPage\"");
    }

    @Test
    void theTerminalTakesTheSizeOfTheViewLastUsedUnlessAPersonChoosesOtherwise() {

        // The smallest client sized the agent's screen: a person's large window showed a small
        // terminal.
        final Project project =
                Project.builder()
                        .name("uc")
                        .description("")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("ubuntu:24.04")
                        .imageSnippet(null)
                        .build();
        final String rendered = Containerfile.render(project);

        assertThat(rendered)
                .contains("set -g window-size latest")
                .doesNotContain("window-size smallest");
        assertThat(rendered.indexOf("set -g window-size latest"))
                .as("the account's file may choose a different window size")
                .isLessThan(rendered.indexOf("source-file -q " + Containerfile.ACCOUNT_TMUX_CONF));
    }

    @Test
    void aPersonsOwnSettingsComeAfterPorelosAndWhatPoreloDependsOnAfterThem() {

        // A person's file may change any key, the mouse or the colours, and nothing Porelo states
        // about a session: how much it remembers, and the terminal the agent is told it has.
        final String rendered =
                Containerfile.render(
                        Project.builder()
                                .name("uc")
                                .description("")
                                .securityClass(SecurityClass.GUARDED)
                                .baseImage("ubuntu:24.04")
                                .imageSnippet(null)
                                .build());

        final int own = rendered.indexOf("source-file -q " + Containerfile.ACCOUNT_TMUX_CONF);
        final int porelos = rendered.indexOf("source-file " + Containerfile.REQUIRED_TMUX_CONF);
        assertThat(own).as("the account's file is read").isPositive();
        assertThat(porelos).as("after it, what Porelo depends on").isGreaterThan(own);
        assertThat(rendered.indexOf("history-limit " + Containerfile.SCROLLBACK))
                .isGreaterThan(porelos);
        assertThat(rendered.substring(porelos)).contains("default-terminal");
    }

    @Test
    void theStatusLineAlwaysSaysHowToLeaveWithoutEndingTheTask() {

        // Harm: a person who forgets the keys presses Ctrl+z and fg instead, and the task is left
        // stopped in a terminal. Set after the person's own file, so no file turns it off, takes it
        // away or names a key that does not detach.
        final String rendered =
                Containerfile.render(
                        Project.builder()
                                .name("uc")
                                .description("")
                                .securityClass(SecurityClass.GUARDED)
                                .baseImage("ubuntu:24.04")
                                .imageSnippet(null)
                                .build());
        final String required =
                rendered.substring(
                        rendered.indexOf("source-file " + Containerfile.REQUIRED_TMUX_CONF));

        assertThat(required)
                .as("set again after the person's file")
                .contains("'set -g status on'")
                .contains("'bind d detach-client'")
                .contains(
                        "'set -ga status-right \" #{s/C-/Ctrl+/:prefix} d: leave, the task goes on\"'");
    }

    @Test
    void everyImageCarriesAUtf8Locale() {

        // Measured on the Ubuntu VM, 2026-09-12, and reported before that: the base image sets no
        // LANG and 'podman exec' passes none, so LC_CTYPE was POSIX and an agent's terminal
        // interface arrived with every non-ASCII character replaced - its banner, its prompt
        // markers and its spinner all underscores. In the same container the shell echoed typed
        // characters as octal escapes.
        //
        // LANG, not LC_ALL: LANG is what every LC_* category falls back to, so this sets a default
        // without taking away the ability to override one category.
        final Project project =
                Project.builder()
                        .name("uc")
                        .description("")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("ubuntu:24.04")
                        .imageSnippet(null)
                        .build();

        assertThat(Containerfile.render(project))
                .contains("ENV LANG=C.UTF-8")
                .doesNotContain("ENV LC_ALL");
    }

    @Test
    void changingWhatPoreloPutsInEveryImageMakesExistingOnesStale() {

        // The defect this pins: the fingerprint covered the project's answers and not Porelo's own
        // half of the recipe, so a release that changed what every image contains produced no drift
        // anywhere. Adding a UTF-8 locale fixed nothing on a machine that already had an image
        // built - the label said the recipe was unchanged, and it was not.
        //
        // Asserted through a property rather than a literal digest: a test that named the hash
        // would have to be edited by whoever broke it, which is the one person it has to survive.
        final Project project =
                Project.builder()
                        .name("uc")
                        .description("")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("ubuntu:24.04")
                        .imageSnippet(null)
                        .build();
        final String rendered = Containerfile.render(project);
        final String recipe =
                rendered.lines()
                        .filter(line -> line.startsWith("LABEL org.fuin.porelo.recipe="))
                        .findFirst()
                        .orElseThrow();

        assertThat(recipe).contains(Containerfile.fingerprint(project));
        assertThat(rendered).contains("ENV LANG=C.UTF-8");

        // The body is in the digest: a project whose base image and snippet are identical but whose
        // rendered recipe differs must not share a fingerprint.
        final Project other =
                Project.builder()
                        .name("uc")
                        .description("")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("ubuntu:24.04")
                        .imageSnippet("RUN echo different")
                        .build();
        assertThat(Containerfile.fingerprint(other))
                .as("a different recipe is a different fingerprint")
                .isNotEqualTo(Containerfile.fingerprint(project));
    }

    private static final ImageSettings RECORDED =
            new ImageSettings(
                    "ubuntu:24.04",
                    "project.yml",
                    List.of(),
                    List.of(
                            new ImageSettings.Sourced(
                                    "RUN echo \"$HOME \\\"quoted\\\"\"", "project.yml")),
                    List.of("git"),
                    "an-agent",
                    "1.2.3",
                    "guarded",
                    "project.yml");

    private static String settingsLabel(final String rendered) {
        return rendered.lines()
                .filter(line -> line.startsWith("LABEL " + ImageSettings.LABEL + "="))
                .findFirst()
                .orElse("");
    }

    @Test
    void recordingTheSettingsKeepsEveryLayerAboveItCached() {
        // Anything above the new label that moved would rebuild every image on the next start.
        final Project project =
                Project.builder()
                        .name("uc")
                        .description("")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("ubuntu:24.04")
                        .imageSnippet(null)
                        .build();
        final ImageLayers layers = new ImageLayers(List.of("RUN one"), List.of("RUN two"));
        final String without = Containerfile.render(project, layers);

        final String with = Containerfile.render(project, layers.recording(RECORDED));

        assertThat(with)
                .as("only the last line differs")
                .startsWith(without.substring(0, without.indexOf(settingsLabel(without))));
        assertThat(with.lines().count()).isEqualTo(without.lines().count());
        assertThat(with.stripTrailing().lines().toList().getLast()).isEqualTo(settingsLabel(with));
        assertThat(with).contains("org.fuin.porelo.recipe=\"" + Containerfile.fingerprint(project));
    }

    @Test
    void theRecordIsKeptWhenMoreLayersAreAdded() {
        // The start adds the project's lines after the agent's; a record lost there says nothing.
        final Project project =
                Project.builder()
                        .name("uc")
                        .description("")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("ubuntu:24.04")
                        .imageSnippet(null)
                        .build();

        final ImageLayers layers =
                ImageLayers.none().recording(RECORDED).and(List.of("RUN one"), List.of());

        assertThat(settingsLabel(Containerfile.render(project, layers))).isNotEmpty();
    }

    @Test
    void theLabelHidesNothingFromTheBuildsOwnExpansion() {
        // podman expands $VAR in a LABEL and strips a backslash: unescaped, the record would be
        // what the build's environment made of it, and a quote would end the value.
        final Project project =
                Project.builder()
                        .name("uc")
                        .description("")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("ubuntu:24.04")
                        .imageSnippet(null)
                        .build();

        final String label =
                settingsLabel(
                        Containerfile.render(project, ImageLayers.none().recording(RECORDED)));

        assertThat(label).startsWith("LABEL " + ImageSettings.LABEL + "=\"{").endsWith("}\"");
        final String value =
                label.substring(label.indexOf('"') + 1, label.length() - 1)
                        .replaceAll("\\\\(.)", "$1");
        assertThat(ImageSettings.parse(value))
                .as("what podman leaves of the value, measured with podman 5.7")
                .contains(RECORDED);
        assertThat(label).as("not left for the build to expand").contains("\\$HOME");
    }

    @Test
    void theToolsAnImageRecordsAreTheOnesItsPackageStepsInstall() {
        // The list is written twice, here and in the steps; a person trusts the list.
        final String apt =
                Containerfile.render(
                                Project.builder()
                                        .name("uc")
                                        .description("")
                                        .securityClass(SecurityClass.GUARDED)
                                        .baseImage("ubuntu:24.04")
                                        .imageSnippet(null)
                                        .build())
                        .lines()
                        .filter(
                                line ->
                                        line.contains("apt-get install")
                                                || line.contains("missing=\"$missing "))
                        .map(line -> line.replaceFirst(".*(--no-install-|missing=)", ""))
                        .collect(java.util.stream.Collectors.joining(" "));

        assertThat(List.of(apt.split("[\\s\";&]+")))
                .as("what apt-get is asked for: %s", apt)
                .containsAll(Containerfile.TOOLS);
    }

    @Test
    void aBuildThatRecordsNothingCoversALabelItsBaseImageCarries() {
        // A label comes through FROM (measured, podman 5.7): left alone, a base image's false claim
        // would answer as this image's record. podman reads an empty one back as empty.
        final Project project =
                Project.builder()
                        .name("uc")
                        .description("")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("ubuntu:24.04")
                        .imageSnippet(null)
                        .build();

        assertThat(settingsLabel(Containerfile.render(project)))
                .isEqualTo("LABEL " + ImageSettings.LABEL + "=\"\"");
        assertThat(ImageSettings.parse("")).as("which answers known false").isEmpty();
    }

    @Test
    void theAgentsLayersAreStillNotInTheFingerprint() {

        // Unchanged rule, restated as a test because the fingerprint now hashes a rendering and it
        // would be easy to hash the wrong one: which agent runs is chosen per task, so an image is
        // not stale because somebody picked a different agent.
        final Project project =
                Project.builder()
                        .name("uc")
                        .description("")
                        .securityClass(SecurityClass.GUARDED)
                        .baseImage("ubuntu:24.04")
                        .imageSnippet(null)
                        .build();
        final String withoutLayers = Containerfile.fingerprint(project);

        assertThat(Containerfile.render(project, ImageLayers.none())).contains(withoutLayers);
    }
}
