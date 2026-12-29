package org.fuin.porelo.dist;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Holds the setup script to the channel the machine's Porelo came from.
 *
 * <p><strong>A second run must not move a machine to another channel.</strong> The script is
 * shipped inside the {@code porelo} package, so a host runs it again after Porelo is installed. It
 * used to default to {@code releases} whatever was there, so a snapshot machine prepared again was
 * switched to releases without anyone asking. The script runs here with {@code --show}, which runs
 * nothing, and with stand-ins for the two package queries it asks.
 */
class SetupScriptChannelTest {

    /** apt-get as the script calls it, waiting for its lock and asking a silent mirror again. */
    private static final String APT = "apt-get -o DPkg::Lock::Timeout=300 -o Acquire::Retries=5";

    private static final Path ROOT = Path.of("").toAbsolutePath().getParent().getParent();

    private static final String SNAPSHOTS = "distribution 'snapshots'";
    private static final String RELEASES = "distribution 'releases'";

    @TempDir Path dir;

    @Test
    void aSnapshotPoreloKeepsTheSnapshotChannel() throws Exception {
        assertThat(shown("ubuntu", "0.5.1~snapshot.312"))
                .contains(SNAPSHOTS)
                .doesNotContain(RELEASES);
    }

    @Test
    void aReleasedPoreloKeepsTheReleaseChannel() throws Exception {
        assertThat(shown("ubuntu", "0.5.1")).contains(RELEASES);
    }

    @Test
    void aMachineWithoutPoreloTakesReleases() throws Exception {
        assertThat(shown("ubuntu", null)).contains(RELEASES + ", since no porelo is installed");
    }

    @Test
    void aDistributionAskedForWinsOverWhatIsInstalled() throws Exception {
        assertThat(shown("ubuntu", "0.5.1~snapshot.312", "--distribution", "releases"))
                .contains(RELEASES + ", as asked")
                .doesNotContain(SNAPSHOTS);
    }

    @Test
    void fedoraKeepsTheSnapshotChannelToo() throws Exception {
        assertThat(shown("fedora", "0.5.1~snapshot.312"))
                .contains(SNAPSHOTS + ", as the installed porelo 0.5.1~snapshot.312")
                .doesNotContain(RELEASES);
    }

    @Test
    void aShownRunOnAPreparedMachineEndsSayingNothingWouldChange() throws Exception {
        final String said = prepared("ubuntu", true, false);

        assertThat(said).as("nothing to install, what it says").doesNotContain(APT + " install");
        assertThat(said.strip().lines().toList().getLast()).isEqualTo("nothing would change");
    }

    @Test
    void aShownRunNamesWhatWouldChange() throws Exception {
        final String said = prepared("ubuntu", false, false);

        assertThat(said)
                .contains(
                        APT + " install -y -qq ca-certificates curl",
                        APT + " install -y -qq porelo");
        assertThat(said.strip().lines().toList().getLast())
                .isEqualTo("would change: packages key source porelo filter account linger subids");
    }

    @Test
    void anInstalledPackageOlderThanOfferedIsSaidAndNotUpgraded() throws Exception {
        final String said = prepared("ubuntu", true, true);

        assertThat(said)
                .contains("porelo 1.0 is installed and the repository offers 2.0")
                .doesNotContain(APT + " install");
        assertThat(said.strip().lines().toList().getLast()).isEqualTo("nothing would change");
    }

    @Test
    void jsonAnswersWhatChangedAloneOnStandardOutput() throws Exception {
        prepared("ubuntu", true, false, "--json");
        assertThat(standardOutput).isEqualTo("{\"v\":1,\"changed\":false,\"parts\":[]}\n");

        prepared("ubuntu", false, false, "--json");
        assertThat(standardOutput)
                .isEqualTo(
                        "{\"v\":1,\"changed\":true,\"parts\":[\"packages\",\"key\",\"source\",\"porelo\","
                                + "\"filter\",\"account\",\"linger\",\"subids\"]}\n");
    }

    @Test
    void fedoraAsksRpmWhatIsThere() throws Exception {
        final String said = prepared("fedora", true, false);

        assertThat(said).doesNotContain("dnf install");
        assertThat(said.strip().lines().toList().getLast()).isEqualTo("nothing would change");
    }

    @Test
    void aHeldPackageIsInstalledAndOneToBeReinstalledIsNot() throws Exception {
        status = "hi ";
        assertThat(prepared("ubuntu", true, false)).doesNotContain(APT + " install");

        status = "iiR";
        assertThat(prepared("ubuntu", true, false)).contains(APT + " install");
    }

    @Test
    void aVirtualPackageAnotherProvidesIsThere() throws Exception {
        final String said = prepared("ubuntu", true, false, "--with", "mail-transport-agent");

        assertThat(said).doesNotContain(APT + " install");
        assertThat(said.strip().lines().toList().getLast()).isEqualTo("nothing would change");
    }

    @Test
    void aFedoraPackageNewerInTheRepositoryIsSaidAndAFailedQuestionToo() throws Exception {
        dnfExit = 100;
        assertThat(prepared("fedora", true, false))
                .contains("podman 1.0 is installed and the repository offers newer")
                .doesNotContain("curl 1.0 is installed and the repository offers newer");

        dnfExit = 1;
        assertThat(prepared("fedora", true, false))
                .contains("cannot tell whether")
                .doesNotContain("is installed and the repository offers newer");
    }

    @Test
    void takingTheSpoolBackShowsNoDropForASpoolThatWouldBeGone() throws Exception {
        Files.createDirectories(dir.resolve("machine/spool/drop"));

        final String said = prepared("ubuntu", true, false, "--between-users", "off");

        assertThat(said.strip().lines().toList().getLast())
                .isEqualTo("would change: between-users");
    }

    @Test
    void aPackageOfTheOldSpoolNamesItsPart() throws Exception {
        final String said = prepared("ubuntu", true, false, "--between-users", "retired-on");

        assertThat(said.strip().lines().toList().getLast())
                .isEqualTo("would change: between-users");
    }

    @Test
    void aFilterThatCameWithPoreloIsNamedToo() throws Exception {
        show = false;
        comesWithPorelo = true;

        final String said = prepared("ubuntu", true, false);

        assertThat(said.strip().lines().toList().getLast()).isEqualTo("changed: porelo filter");
    }

    @Test
    void aRealSecondRunSaysNothingChanged() throws Exception {
        show = false;

        final String said = prepared("ubuntu", true, false, "--json");

        assertThat(said.strip().lines().toList()).contains("nothing changed");
        assertThat(standardOutput).isEqualTo("{\"v\":1,\"changed\":false,\"parts\":[]}\n");
    }

    @Test
    void theFilterIsAFeatureEveryInstallationHasUnlessLeftOut() throws Exception {
        final String said = prepared("ubuntu", false, false);

        assertThat(said)
                .contains("the feature 'filter', the message filter")
                .contains(APT + " install -y -qq porelo-message-filter")
                .doesNotContain("unsafe");
    }

    @Test
    void leavingOutTheFilterWithNobodyToAskWarnsWhyAndKeepsIt() throws Exception {
        // No terminal on standard input, as for a playbook: nobody can confirm.
        final String said = prepared("ubuntu", false, false, "--without", "filter");

        assertThat(said)
                .contains("leaving out the message filter is unsafe")
                .contains("Without it nothing a task sends is")
                .contains("screened")
                .contains("the message filter stays selected")
                .contains(APT + " install -y -qq porelo-message-filter");
        // The warning goes to standard error; the last word is standard output's.
        assertThat(standardOutput.strip().lines().toList().getLast()).contains(" filter ");
    }

    @Test
    void leavingOutTheFilterConfirmedWarnsAndInstallsNoFilter() throws Exception {
        final String said =
                prepared("ubuntu", false, false, "--without", "filter", "--unsafe-confirmed");

        assertThat(said)
                .contains("leaving out the message filter is unsafe")
                .contains("left out, as --unsafe-confirmed says")
                .doesNotContain(APT + " install -y -qq porelo-message-filter")
                .contains("It cannot exchange messages between tasks");
        assertThat(standardOutput.strip().lines().toList().getLast())
                .isEqualTo("would change: packages key source porelo account linger subids");
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {"ubuntu|" + APT + " install -y -qq porelo", "fedora|dnf install -y -q porelo"})
    void porelosOwnInstallKeepsItsRecommendationsWithTheFilter(String id, String install)
            throws Exception {
        assertThat(prepared(id, false, false).lines().map(String::strip))
                .as("porelo installs as it always did, its recommendations with it")
                .contains("$ " + install);
        assertThat(prepared(id, false, false, "--without", "filter").lines().map(String::strip))
                .as("not confirmed: the filter stays, and so does the plain install")
                .contains("$ " + install);
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "ubuntu|"
                        + APT
                        + " install -y -qq --no-install-recommends porelo porelo-ecosystem-maven"
                        + " porelo-ecosystem-gradle porelo-ecosystem-npm porelo-ecosystem-pip"
                        + " porelo-ecosystem-flutter porelo-host-collection",
                "fedora|dnf install -y -q --setopt=install_weak_deps=False porelo"
                        + " porelo-ecosystem-maven porelo-ecosystem-gradle porelo-ecosystem-npm"
                        + " porelo-ecosystem-pip porelo-ecosystem-flutter"
            })
    void aConfirmedFilterLeftOutKeepsItOutOfPorelosRecommendationsAlone(String id, String install)
            throws Exception {
        final String said = prepared(id, false, false, "--without", "filter", "--unsafe-confirmed");

        assertThat(said.lines().map(String::strip))
                .as("porelo without its recommendations, the others it recommends named")
                .contains("$ " + install);
        assertThat(said).doesNotContain("porelo-message-filter\n");
        assertThat(standardOutput.strip().lines().toList().getLast()).doesNotContain("filter");
    }

    @Test
    void aChannelWithoutTheHostCollectionLeavesItOutAndGoesOn() throws Exception {
        lacking = List.of("porelo-host-collection");

        final String said =
                prepared("ubuntu", false, false, "--without", "filter", "--unsafe-confirmed");

        assertThat(said.lines().map(String::strip))
                .as("apt refuses a whole install that names a package the channel lacks")
                .contains(
                        "$ "
                                + APT
                                + " install -y -qq --no-install-recommends porelo"
                                + " porelo-ecosystem-maven porelo-ecosystem-gradle"
                                + " porelo-ecosystem-npm porelo-ecosystem-pip"
                                + " porelo-ecosystem-flutter");
        assertThat(said).doesNotContain("porelo-host-collection");
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "ubuntu|"
                        + APT
                        + " install -y -qq --no-install-recommends porelo"
                        + " porelo-ecosystem-gradle porelo-ecosystem-npm porelo-ecosystem-flutter"
                        + " porelo-host-collection",
                "fedora|dnf install -y -q --setopt=install_weak_deps=False porelo"
                        + " porelo-ecosystem-gradle porelo-ecosystem-npm porelo-ecosystem-flutter"
            })
    void aChannelWithoutAnEcosystemAdapterLeavesItOutAndGoesOn(String id, String install)
            throws Exception {
        // A real run on a machine that lacks Porelo alone: only a real run asks the channel.
        show = false;
        comesWithPorelo = true;
        lacking = List.of("porelo-ecosystem-maven", "porelo-ecosystem-pip");

        final String said = prepared(id, true, false, "--without", "filter", "--unsafe-confirmed");

        assertThat(said.lines().map(String::strip))
                .as("one name the channel lacks would refuse the whole install of porelo")
                .contains("$ " + install)
                .contains("porelo-ecosystem-pip is not offered here, so it is left out");
        assertThat(standardOutput.strip().lines().toList().getLast())
                .as("the script went on to its end")
                .isEqualTo("changed: porelo");
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "ubuntu|false|" + APT + " install -y -qq --no-install-recommends porelo",
                "ubuntu|true|" + APT + " install -y -qq --no-install-recommends porelo",
                "fedora|false|dnf install -y -q --setopt=install_weak_deps=False porelo",
                "fedora|true|dnf install -y -q --setopt=install_weak_deps=False porelo"
            })
    void aShownRunNamesEveryEcosystemAdapterARealRunWouldAskFor(
            String id, boolean there, String install) throws Exception {
        final String adapters =
                " porelo-ecosystem-maven porelo-ecosystem-gradle porelo-ecosystem-npm"
                        + " porelo-ecosystem-pip porelo-ecosystem-flutter";
        repositoryThere = there;
        // Package lists nobody refreshed know none of them.
        lacking = new ArrayList<>(List.of(adapters.strip().split(" ")));
        lacking.add("porelo-host-collection");

        final String said = prepared(id, false, false, "--without", "filter", "--unsafe-confirmed");

        assertThat(said.lines().map(String::strip))
                .as("whoever reads what would run is told of every ecosystem adapter it may bring")
                .contains("$ " + install + adapters)
                .contains("a real run names each ecosystem adapter only if the channel offers it");
        assertThat(said)
                .as("a shown run cannot say what the channel offers")
                .doesNotContain("is not offered here");
    }

    @Test
    void aFilterAlreadyInstalledIsSaidAndNotRemovedWhenLeftOut() throws Exception {
        final String said =
                prepared("ubuntu", true, false, "--without", "filter", "--unsafe-confirmed");

        assertThat(said)
                .contains("the message filter is already installed")
                .doesNotContain("apt-get remove", "apt-get purge", APT + " install");
    }

    @Test
    void theConfirmationAloneLeavesNothingOut() throws Exception {
        final String said = prepared("ubuntu", false, false, "--unsafe-confirmed");

        assertThat(said).doesNotContain("unsafe.").contains("porelo-message-filter");
    }

    @Test
    void anotherFeatureCannotBeLeftOutHere() throws Exception {
        expectedExit = 2;

        assertThat(prepared("ubuntu", false, false, "--without", "forge"))
                .contains("--without takes 'filter', 'account' or 'porelo', not 'forge'");
    }

    @Test
    void gvisorIsInstalledOnlyWhenAskedFor() throws Exception {
        show = false;
        final Path machine = Files.createDirectories(dir.resolve("machine"));
        standIn(
                machine.resolve("porelo-gvisor.sh"),
                "printf '{\"v\":1,\"changed\":true,\"release\":\"20261224.0\"}\\n'\n");
        assertThat(prepared("ubuntu", true, false)).doesNotContain("gVisor");
        assertThat(prepared("ubuntu", true, false, "--with-gvisor")).contains("changed: gvisor");

        standIn(machine.resolve("porelo-gvisor.sh"), "echo no lock >&2\nexit 75\n");
        expectedExit = 5;
        assertThat(prepared("ubuntu", true, false, "--with-gvisor")).contains("no lock");
        expectedExit = 3;
        assertThat(prepared("rhel", true, false, "--with-gvisor"))
                .contains("gVisor is not served")
                .doesNotContain("== ");

        expectedExit = 0;
        show = true;
        standIn(machine.resolve("porelo-gvisor.sh"), "echo \"shown: $*\"\n");
        assertThat(prepared("ubuntu", true, false, "--with-gvisor"))
                .contains("shown: install --show");
    }

    private String status = "ii ";

    private int dnfExit;

    private boolean show = true;

    private boolean comesWithPorelo;

    /** Whether the repository is set up on a machine not prepared otherwise. */
    private boolean repositoryThere;

    /** The packages the channel does not offer. */
    private List<String> lacking = List.of();

    private int expectedExit;

    private String standardOutput = "";

    /**
     * Runs a copy of the script with {@code --show} on a machine stood in for: its fixed paths
     * point here, in the copy alone, so root reads no variable that could move them.
     *
     * @param id The system.
     * @param ready Whether the machine is prepared.
     * @param older Whether the repository offers newer than what is installed.
     * @param more More arguments.
     * @return What it said, standard error after standard output.
     */
    private String prepared(
            final String id, final boolean ready, final boolean older, final String... more)
            throws IOException, InterruptedException {
        final Path root = Files.createDirectories(dir.resolve("machine"));
        // Whatever the umask here: a folder others can write is refused, as root's own would be.
        Files.setPosixFilePermissions(root, PosixFilePermissions.fromString("rwxr-xr-x"));
        final Path osRelease = root.resolve("os-release");
        Files.writeString(osRelease, "ID=" + id + "\nPRETTY_NAME=\"" + id + "\"\n");
        final Path keyring = root.resolve("porelo.gpg");
        final Path list = root.resolve("porelo.list");
        final Path repo = root.resolve("porelo.repo");
        final Path subuid = root.resolve("subuid");
        final Path subgid = root.resolve("subgid");
        Files.deleteIfExists(keyring);
        Files.deleteIfExists(list);
        Files.deleteIfExists(repo);
        Files.deleteIfExists(subuid);
        Files.deleteIfExists(subgid);
        if (ready || repositoryThere) {
            Files.writeString(keyring, "");
            Files.writeString(
                    list,
                    "deb [signed-by="
                            + keyring
                            + "] https://fuinorg.jfrog.io/artifactory/porelo-dist-deb releases"
                            + " main\n");
            Files.writeString(
                    repo,
                    "[porelo]\nname=Porelo\nbaseurl=https://fuinorg.jfrog.io/artifactory/"
                            + "porelo-dist-rpm/releases\nenabled=1\ngpgcheck=0\n");
        }
        if (ready) {
            Files.writeString(subuid, "x:100000:65536\n");
            Files.writeString(subgid, "x:100000:65536\n");
        }
        final Path copy = root.resolve("porelo-setup.sh");
        Files.writeString(
                copy,
                Files.readString(ROOT.resolve("dist/dist-setup/target/porelo-setup.sh"))
                        .replace("/usr/share/keyrings/porelo.gpg", keyring.toString())
                        .replace("/etc/apt/sources.list.d/porelo.list", list.toString())
                        .replace("/etc/yum.repos.d/porelo.repo", repo.toString())
                        // A build machine may have the package, whose script is the real one.
                        .replace(
                                "GVISOR_SCRIPT=/usr/share/porelo/setup/porelo-gvisor.sh",
                                "GVISOR_SCRIPT=" + root.resolve("absent-porelo-gvisor.sh"))
                        .replace("/etc/sub", root + "/sub")
                        .replace("/var/lib/porelo", root.resolve("record").toString())
                        .replace("RECORD_TOP=/", "RECORD_TOP=" + root)
                        .replace("RECORD_OWNER=0", "RECORD_OWNER=" + uid())
                        .replace("/run/systemd/system", root.toString())
                        .replace("/var/spool/porelo", root.resolve("spool").toString()));
        final Path stand = Files.createDirectories(dir.resolve("standing"));
        final Path installed = root.resolve("installed");
        Files.deleteIfExists(installed);
        standIn(stand.resolve("id"), ready ? "echo " + (show ? "1000" : "0") + "\n" : "exit 1\n");
        standIn(
                stand.resolve("apt-get"),
                "case \"$*\" in *' -s '*) echo 'Inst porelo (1.0 here [amd64])' ;;\n"
                        + "*install*) : > '"
                        + installed
                        + "' ;; esac\n");
        standIn(stand.resolve("porelo"), "echo porelo 1.0\n");
        standIn(stand.resolve("setfacl"), "exit 0\n");
        standIn(stand.resolve("getent"), "[ $# = 1 ]\n");
        standIn(stand.resolve("loginctl"), ready ? "echo Linger=yes\n" : "exit 1\n");
        final String came =
                comesWithPorelo
                        ? "*Status*porelo*) [ -e '"
                                + installed
                                + "' ] && printf '"
                                + status
                                + "' || exit 1 ;;\n"
                        : "";
        standIn(
                stand.resolve("dpkg-query"),
                ready
                        ? "case \"$*\" in\n*Provides*) echo 'ii |mail-transport-agent, other' ;;\n"
                                + "*mail-transport-agent*) exit 1 ;;\n"
                                + came
                                + "*Status*) printf '"
                                + status
                                + "' ;;\n*) printf '1.0' ;;\nesac\n"
                        : "exit 1\n");
        standIn(
                stand.resolve("apt-cache"),
                "case \"$*\" in *podman*) echo '  Candidate: 5.0' ;;\n"
                        // The message filter is offered as a package that provides its name; a
                        // package of its own name has no provider and is named by its candidate.
                        + "*showpkg*message-filter*) printf 'Package: x\\nReverse Provides: \\na-message-filter 1.0\\n' ;;\n"
                        + "*showpkg*) printf 'Package: x\\nReverse Provides: \\n' ;;\n"
                        + "*message-filter*) echo '  Candidate: (none)' ;;\n"
                        + answers(lacking, "echo '  Candidate: (none)'")
                        + "*) echo 'porelo-dist-deb'; echo '  Candidate: "
                        + (older ? "2.0" : "1.0")
                        + "' ;; esac\n");
        standIn(stand.resolve("dpkg"), older ? "exit 0\n" : "exit 1\n");
        standIn(
                stand.resolve("rpm"),
                ready
                        ? (comesWithPorelo
                                        ? "case \"$*\" in *porelo*) [ -e '"
                                                + installed
                                                + "' ] || exit 1 ;; esac\n"
                                        : "")
                                + "case \"$*\" in *ARCH*) for last; do :; done; echo \"$last.x86_64\" ;; *) printf '1.0' ;; esac\n"
                        : "exit 1\n");
        standIn(
                stand.resolve("dnf"),
                "case \"$*\" in\n"
                        + "*check-update*) echo 'podman.x86_64  5.5  updates'; exit "
                        + dnfExit
                        + " ;;\n"
                        + answers(lacking, "exit 0")
                        + "*podman*) echo 5.0; exit 0 ;;\n"
                        + "*--assumeno*) printf 'Installing:\\n porelo x86_64 1.0\\n'; exit 1 ;;\n"
                        + "install*) : > '"
                        + installed
                        + "' ;;\nesac\necho porelo-message-filter-provider\nexit "
                        + dnfExit
                        + "\n");

        final List<String> command = new ArrayList<>();
        command.add("sh");
        command.add(copy.toString());
        command.addAll(
                List.of(
                        "--os-release",
                        osRelease.toString(),
                        "--user",
                        "x",
                        "--distribution",
                        "releases"));
        if (show) {
            command.add("--show");
        }
        command.addAll(List.of(more));
        final ProcessBuilder builder = new ProcessBuilder(command);
        new ScriptEnvironment(root).give(builder, stand);
        final Path out = root.resolve("out");
        final Path err = root.resolve("err");
        builder.redirectOutput(out.toFile());
        builder.redirectError(err.toFile());
        final Process process = builder.start();
        assertThat(process.waitFor()).as(Files.readString(err)).isEqualTo(expectedExit);
        standardOutput = Files.readString(out);
        return standardOutput + Files.readString(err);
    }

    /**
     * Runs the script with {@code --show} on a system of the given id, where {@code porelo} is
     * installed at the given version, or not at all for {@code null}.
     */
    private String shown(final String id, final @Nullable String installed, final String... more)
            throws IOException, InterruptedException {
        final Path osRelease = dir.resolve("os-release");
        Files.writeString(osRelease, "ID=" + id + "\nPRETTY_NAME=\"" + id + "\"\n");
        final Path stand = Files.createDirectories(dir.resolve("bin"));
        // Both queries answer for porelo alone, as the real ones would on a machine holding only
        // it.
        final String answer =
                installed == null
                        ? "exit 1\n"
                        : "case \" $* \" in *\" porelo \"*) printf '%s' '"
                                + installed
                                + "' ;; *) exit 1 ;; esac\n";
        standIn(stand.resolve("dpkg-query"), answer);
        standIn(stand.resolve("rpm"), answer);

        final List<String> command = new ArrayList<>();
        command.add("sh");
        command.add(ROOT.resolve("dist/dist-setup/target/porelo-setup.sh").toString());
        command.addAll(List.of("--show", "--os-release", osRelease.toString(), "--user", "x"));
        command.addAll(List.of(more));
        final ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        new ScriptEnvironment(dir).give(builder, stand);
        final Process process = builder.start();
        final String out =
                new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as("the script ended").isTrue();
        assertThat(process.exitValue()).as("the script's exit, after:%n%s", out).isZero();
        return out;
    }

    /** The uid the tests run as, who owns the folder that stands for the machine's root. */
    private Object uid() throws IOException {
        return Files.getAttribute(dir, "unix:uid");
    }

    /** The branches of a stand-in's {@code case} that answer so for each of the packages. */
    private static String answers(final List<String> packages, final String answer) {
        return packages.stream()
                .map(name -> "*" + name + "*) " + answer + " ;;\n")
                .collect(Collectors.joining());
    }

    private static void standIn(final Path file, final String body) throws IOException {
        Files.writeString(file, "#!/bin/sh\n" + body);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
    }
}
