package org.fuin.porelo.packagecheck;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * An install takes the package lists of the last update that worked when its mirror fails, and
 * keeps the newest lists and packages for the next check (two Publish runs on 2026-11-11 failed on
 * an Ubuntu mirror during apt-get update, and no snapshot came out).
 */
class InstallCacheTest {

    private static final String ARCHIVE = "http://archive.test/ubuntu/";

    @TempDir Path dir;

    /** apt as the check meets it: an update that fails when asked to, and installs that fetch. */
    private static final String APT =
            """
            #!/bin/sh
            case "$1" in
                update)
                    case "$*" in
                        *"SourceList=$SOURCES/porelo.list"*SourceParts=-*) alone=yes ;;
                        *) alone="" ;;
                    esac
                    # A mirror asked with a list as new as now sends none, and apt then judges that list.
                    if [ -z "$alone" ] && [ -n "$(find "$LISTS" -name kept_InRelease -newermt 2001-01-01)" ]; then
                        echo "E: Release file for http://archive.test/ubuntu/dists/resolute/InRelease is expired (the kept one)"
                        exit 100
                    fi
                    if [ -n "$alone" ] && [ -n "$(find "$LISTS" -name "$CHANNEL_LIST" -newermt 2001-01-01)" ]; then
                        exit 0
                    fi
                    if [ -n "$FAIL_MIRROR" ] && [ -z "$alone" ]; then
                        echo "E: Release file for http://archive.test/ubuntu/dists/resolute/InRelease is expired"
                        exit 100
                    fi
                    if [ -n "$FAIL_UPDATE" ] || { [ -n "$FAIL_CHANNEL" ] && [ -f "$SOURCES/porelo.list" ]; }; then
                        echo "E: Failed to fetch http://archive.test/ubuntu/dists/resolute/InRelease"
                        exit 100
                    fi
                    mkdir -p "$LISTS/partial"
                    [ -n "$alone" ] || echo fresh > "$LISTS/fresh_InRelease"
                    if [ -f "$SOURCES/porelo.list" ]; then
                        echo fresh > "$LISTS/$CHANNEL_LIST"
                    fi
                    ;;
                install)
                    echo dependency > "$ARCHIVES/dependency_1.0_amd64.deb"
                    ;;
                autoclean)
                    rm -f "$ARCHIVES/"old_*.deb
                    ;;
            esac
            exit 0
            """;

    /** The name apt gives the package list of porelo's channel, as it keeps it. */
    private static final String CHANNEL_LIST =
            "fuinorg.jfrog.io_artifactory_porelo-dist-deb_dists_snapshots_main_binary-amd64_Packages";

    /** Every update works. */
    private static final String NONE = "NONE";

    /** Every update fails, as when the distribution's mirror fails. */
    private static final String EVERY_UPDATE = "FAIL_UPDATE";

    /** Every update that asks the distribution's mirror fails; porelo's channel answers. */
    private static final String MIRROR_ONLY = "FAIL_MIRROR";

    /** Only the update that adds porelo's channel fails. */
    private static final String CHANNEL_UPDATE = "FAIL_CHANNEL";

    /** Runs the Ubuntu script's apt part here, its paths moved under the test's directory. */
    private Commands.Result aptPart(final String failing) throws IOException {
        final Path bin = Files.createDirectories(dir.resolve("bin"));
        final Path apt = Files.writeString(bin.resolve("apt-get"), APT);
        apt.toFile().setExecutable(true);
        final Path lists = Files.createDirectories(dir.resolve("lists"));
        final Path archives = Files.createDirectories(dir.resolve("archives"));
        final Path sources = Files.createDirectories(dir.resolve("sources"));
        Files.createDirectories(dir.resolve("conf"));
        final String script =
                new Install(
                                Path.of("/d/porelo.deb"),
                                Path.of("/r/porelo.rpm"),
                                Path.of("/a/s.deb"),
                                Path.of("/c/c.deb"),
                                Lists.SAMPLE)
                        .ubuntu(ARCHIVE);
        final String steps =
                script.substring(0, script.indexOf("echo \"STEP: porelo --version\""))
                        .replace("/tmp/step.", dir.resolve("step.").toString())
                        .replace("cache=/cache", "cache=" + dir.resolve("cache"))
                        .replace("lists=/var/lib/apt/lists", "lists=" + lists)
                        .replace("archives=/var/cache/apt/archives", "archives=" + archives)
                        .replace("/etc/apt/apt.conf.d/", dir.resolve("conf") + "/")
                        .replace("/etc/apt/sources.list.d/", sources + "/")
                        .replace("/etc/apt/keyrings/", dir.resolve("keyrings") + "/");
        final List<String> command =
                new ArrayList<>(
                        List.of(
                                "env",
                                "PATH=" + bin + ":/usr/bin:/bin",
                                "LISTS=" + lists,
                                "ARCHIVES=" + archives,
                                "SOURCES=" + sources,
                                "CHANNEL_LIST=" + CHANNEL_LIST,
                                failing + "=1"));
        command.addAll(List.of("sh", "-c", steps));
        return Commands.runMerged(command);
    }

    private static List<String> names(final Path directory) throws IOException {
        try (Stream<Path> each = Files.list(directory)) {
            return each.map(path -> path.getFileName().toString()).sorted().toList();
        }
    }

    /** Keeps a set of lists as an earlier check left it. */
    private void kept(final String... names) throws IOException {
        final Path lists = Files.createDirectories(dir.resolve("cache").resolve("lists"));
        for (final String name : names) {
            Files.writeString(lists.resolve(name), "kept\n");
        }
    }

    @Test
    void aFailedUpdateInstallsFromTheListsOfTheLastUpdateThatWorked() throws IOException {
        kept("kept_InRelease", CHANNEL_LIST);

        final Commands.Result result = aptPart(EVERY_UPDATE);

        assertThat(result.output())
                .as("the install goes on, and says from what and why")
                .contains("CACHED: apt-get update failed")
                .contains("CACHED:   ")
                .contains("E: Failed to fetch http://archive.test/ubuntu/dists/resolute/InRelease")
                .contains("CACHED: porelo's channel could not be read either")
                .contains("AGENT-OK")
                .doesNotContain("FAILED: apt-get update");
        assertThat(names(dir.resolve("lists")))
                .as("apt installs from the kept lists")
                .containsExactlyInAnyOrder(CHANNEL_LIST, "kept_InRelease");
        assertThat(names(dir.resolve("cache").resolve("lists")))
                .as("a failed update keeps nothing in their place")
                .containsExactlyInAnyOrder(CHANNEL_LIST, "kept_InRelease");
    }

    @Test
    void keptListsNeverEnterAnUpdateThatWorks() throws IOException {
        kept("kept_InRelease", CHANNEL_LIST);

        final Commands.Result result = aptPart(NONE);

        assertThat(result.output())
                .as("a kept list past its date is not what the update is judged by")
                .contains("AGENT-OK")
                .doesNotContain("CACHED:", "FAILED:", "expired");
        assertThat(names(dir.resolve("cache").resolve("lists")))
                .as("this update's lists replace the kept ones")
                .containsExactlyInAnyOrder(CHANNEL_LIST, "fresh_InRelease");
    }

    @Test
    void aFailedMirrorStillLeavesPorelosChannelReadAnew() throws IOException {
        kept("kept_InRelease", CHANNEL_LIST);

        final Commands.Result result = aptPart(MIRROR_ONLY);

        assertThat(result.output())
                .contains("CACHED: apt-get update failed", "AGENT-OK")
                .doesNotContain("could not be read either");
        assertThat(dir.resolve("lists").resolve(CHANNEL_LIST))
                .as("a kept list of the channel names snapshots it no longer holds")
                .hasContent("fresh");
        assertThat(dir.resolve("lists").resolve("kept_InRelease"))
                .as("the distribution's kept lists stand in")
                .hasContent("kept");
    }

    @Test
    void keptListsWithoutPorelosChannelNeverStandInForAFailedUpdate() throws IOException {
        // As a cache kept before porelo's channel was added: porelo-providers is not in it.
        kept("kept_InRelease");

        final Commands.Result result = aptPart(EVERY_UPDATE);

        assertThat(result.output())
                .as("the update fails as the mirror's, so the next mirror is tried")
                .contains("FAILED: apt-get update")
                .doesNotContain("CACHED:");
    }

    @Test
    void anUpdateWithoutPorelosChannelIsNeverKept() throws IOException {
        kept("kept_InRelease", CHANNEL_LIST);

        final Commands.Result result = aptPart(CHANNEL_UPDATE);

        assertThat(result.output())
                .as("the channel's update failed, and the whole kept set stands in")
                .contains("CACHED: apt-get update failed")
                .contains("AGENT-OK");
        assertThat(names(dir.resolve("cache").resolve("lists")))
                .as("the distribution's fresh lists alone never replace a set with the channel")
                .containsExactlyInAnyOrder(CHANNEL_LIST, "kept_InRelease");
        assertThat(names(dir.resolve("lists")))
                .as("apt installs from the set that holds the channel")
                .contains(CHANNEL_LIST);
    }

    @Test
    void anUpdateThatWorkedIsKeptAndOnlyTheNewestPackages() throws IOException {
        final Path cache = Files.createDirectories(dir.resolve("cache"));
        Files.createDirectories(cache.resolve("archives"));
        Files.writeString(cache.resolve("archives").resolve("old_0.9_amd64.deb"), "old\n");

        final Commands.Result result = aptPart(NONE);

        assertThat(result.output()).contains("AGENT-OK").doesNotContain("FAILED:", "CACHED:");
        assertThat(names(cache.resolve("lists")))
                .as("the lists of this update with porelo's channel, without apt's own work files")
                .containsExactlyInAnyOrder(CHANNEL_LIST, "fresh_InRelease");
        assertThat(names(cache.resolve("archives")))
                .as("only what this install could fetch now; an older version is dropped")
                .containsExactly("dependency_1.0_amd64.deb");
    }

    @Test
    void withNoCacheAFailedUpdateFailsAsBefore() throws IOException {
        final Commands.Result result = aptPart(EVERY_UPDATE);

        assertThat(result.output())
                .as("nothing to fall back on")
                .contains("FAILED: apt-get update")
                .doesNotContain("CACHED:");
        assertThat(dir.resolve("cache")).doesNotExist();
    }

    @Test
    void eachImageAndMirrorHasACacheOfItsOwnMountedWhereTheScriptReadsIt() {
        final List<List<String>> commands = new ArrayList<>();
        final Path cache = dir.resolve("kept");
        final Install install =
                new Install(
                        Path.of("/d/porelo.deb"),
                        Path.of("/r/porelo.rpm"),
                        Path.of("/a/stub.deb"),
                        Path.of("/c/porelo-client.deb"),
                        Lists.SAMPLE,
                        (command, limit) -> {
                            commands.add(command);
                            return new Commands.Result(0, "");
                        },
                        cache);

        install.checkUbuntu("Ubuntu 26.04", "1", new Reports().report);
        install.checkDebian("Debian 13", "1", new Reports().report);

        assertThat(commands.get(0))
                .containsSequence("-v", cache.resolve("ubuntu-26.04-azure.test") + ":/cache:Z");
        assertThat(commands.get(1))
                .containsSequence("-v", cache.resolve("debian-13-first.test") + ":/cache:Z");
        assertThat(cache.resolve("debian-13-first.test")).isDirectory();
        assertThat(
                        new Install(
                                        Path.of("/d/porelo.deb"),
                                        Path.of("/r/porelo.rpm"),
                                        Path.of("/a/stub.deb"),
                                        Path.of("/c/porelo-client.deb"),
                                        Lists.SAMPLE,
                                        (command, limit) -> {
                                            commands.add(command);
                                            return new Commands.Result(0, "");
                                        })
                                .cache())
                .as("a check with no cache named mounts none")
                .isNull();
        assertThat(Install.cacheFrom(Map.<String, String>of().get(Install.CACHE_VARIABLE)))
                .isNull();
    }

    @Test
    void dnfInstallsFromWhatItKeptWhenOnlineFailsAndKeepsOnlyWhatIsInstalled() throws IOException {
        final Path bin = Files.createDirectories(dir.resolve("bin"));
        // Online it fails; from its cache alone it installs.
        final Path dnf =
                Files.writeString(
                        bin.resolve("dnf"),
                        "#!/bin/sh\nfor a; do [ \"$a\" = -C ] && exit 0; done\n"
                                + "echo 'Curl error (28): Timeout was reached'\nexit 1\n");
        dnf.toFile().setExecutable(true);
        final Path rpm =
                Files.writeString(
                        bin.resolve("rpm"), "#!/bin/sh\necho dependency-1.0-1.fc44.x86_64.rpm\n");
        rpm.toFile().setExecutable(true);
        final Path kept =
                Files.createDirectories(dir.resolve("cache").resolve("dnf").resolve("pkgs"));
        Files.writeString(kept.resolve("dependency-1.0-1.fc44.x86_64.rpm"), "now\n");
        Files.writeString(kept.resolve("dependency-0.9-1.fc44.x86_64.rpm"), "old\n");
        final String script =
                new Install(
                                Path.of("/d/porelo.deb"),
                                Path.of("/r/porelo.rpm"),
                                Path.of("/a/s.deb"),
                                Path.of("/c/c.deb"),
                                Lists.SAMPLE)
                        .fedora();
        final String steps =
                script.substring(0, script.indexOf("echo \"STEP: porelo --version\""))
                        .replace("/tmp/step.", dir.resolve("step.").toString())
                        .replace("/tmp/installed.", dir.resolve("installed.").toString())
                        .replace("cache=/cache", "cache=" + dir.resolve("cache"))
                        .replace("${dnf_conf:-/etc/dnf/libdnf5.conf.d}", dir.toString());

        final Commands.Result result =
                Commands.runMerged(
                        List.of("env", "PATH=" + bin + ":/usr/bin:/bin", "sh", "-c", steps));

        assertThat(result.output())
                .contains("CACHED: dnf could not install online")
                .contains("AGENT-OK")
                .doesNotContain("FAILED:");
        assertThat(names(kept))
                .as("an older package than the one installed is dropped")
                .containsExactly("dependency-1.0-1.fc44.x86_64.rpm");
    }
}
