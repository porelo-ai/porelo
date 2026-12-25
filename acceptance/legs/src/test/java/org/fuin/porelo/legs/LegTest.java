package org.fuin.porelo.legs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.machines.HostKey;
import org.fuin.porelo.machines.Machines;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for the guard that stops a leg reporting success on nothing. */
class LegTest {

    @Test
    void refusesARunThatProducedNoResultsAtAll(@TempDir Path reports) {
        // A suite that selects nothing passes, and a page with no acceptance section looks exactly
        // like one where the step was never added. This repository sat in that state for several
        // merges and nothing said so.
        assertThatThrownBy(() -> Leg.proved(reports))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("ran no scenarios");
    }

    @Test
    void refusesADirectoryThatIsNotThere(@TempDir Path parent) {
        assertThatThrownBy(() -> Leg.proved(parent.resolve("never-written")))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("ran no scenarios");
    }

    @Test
    void refusesReportsThatRanNothing(@TempDir Path reports) throws IOException {
        // A tag filter that excludes everything writes a report saying zero.
        Files.writeString(reports.resolve("TEST-a.xml"), "<testsuite tests=\"0\"/>");
        assertThatThrownBy(() -> Leg.proved(reports))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("ran no scenarios");
    }

    @Test
    void acceptsAsSoonAsSomethingActuallyRan(@TempDir Path reports) throws IOException {
        Files.writeString(reports.resolve("TEST-a.xml"), "<testsuite tests=\"0\"/>");
        Files.writeString(reports.resolve("TEST-b.xml"), "<testsuite tests=\"7\"/>");
        assertThatCode(() -> Leg.proved(reports)).doesNotThrowAnyException();
    }

    @Test
    void ignoresFilesThatAreNotReports(@TempDir Path reports) throws IOException {
        // failsafe leaves .txt summaries beside the XML; counting those would be counting twice.
        Files.writeString(reports.resolve("TEST-a.txt"), "not xml");
        Files.writeString(reports.resolve("something.xml"), "<testsuite tests=\"9\"/>");
        assertThatThrownBy(() -> Leg.proved(reports))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("ran no scenarios");
    }

    @Test
    void namesWhereItLooked(@TempDir Path reports) {
        assertThat(Leg.class).isNotNull();
        assertThatThrownBy(() -> Leg.proved(reports)).hasMessageContaining(reports.toString());
    }

    @Test
    void carriesTheRunNumberToTheMachineInCi() throws IOException {

        // The binaries are compiled there and packaged on the runner, and both decide the version.
        // Without this the package said 0.1.0~snapshot.129 and the binary inside it said
        // 0.1.0~snapshot.0+local.<stamp> - a local build shipped as a CI one.
        final String command = Leg.build("34593277007", "129");

        assertThat(command)
                .contains("GITHUB_RUN_ID=34593277007 ")
                .endsWith(Leg.BUILD_SCRIPT + " 129");
        assertThat(Files.readString(Path.of("../..", Leg.BUILD_SCRIPT)))
                .contains("${1:+-Dporelo.snapshot.run=$1}");
    }

    @Test
    void marksARemoteBuildLocalWhenItIsOne() {

        // A developer running a leg from their own machine is building locally, whatever it is
        // compiled on. Passing nothing lets the root pom's local-package profile say so.
        final String command = Leg.build(null, null);

        assertThat(command).doesNotContain("GITHUB_RUN_ID").doesNotContain("porelo.snapshot.run");
    }

    @Test
    void buildsWithTheSettingsOfTheCheckout() throws IOException {

        // The machine has no settings of its own, and the build tooling's snapshots are found only
        // through porelo's.
        assertThat(Files.readString(Path.of("../..", Leg.BUILD_SCRIPT)))
                .contains("./mvnw -B -s settings.xml ");
    }

    @Test
    void oneAccountIsTheBuildUserAsAlways() {
        assertThat(Leg.accounts(1)).containsExactly("build");
    }

    @Test
    void moreAccountsAreNamedSoNobodyTakesThemForSomebodys() {
        assertThat(Leg.accounts(4)).containsExactly("build", "accept2", "accept3", "accept4");
        assertThatThrownBy(() -> Leg.accounts(0)).hasMessageContaining("at least one account");
    }

    @Test
    void anExtraAccountIsPreparedAsTheBuildUserWas() {
        final String command = Leg.prepare("accept2");

        // Lingering, subordinate ranges for rootless podman, this run's key, and the build user's
        // install.
        assertThat(command)
                .contains("useradd -m -s /bin/bash accept2")
                .contains("grep -q '^accept2:' /etc/subuid")
                .contains("loginctl enable-linger accept2")
                .contains("/root/.ssh/authorized_keys /home/accept2/.ssh/authorized_keys")
                .contains("cp -r /home/build/.local/bin /home/accept2/.local/")
                .contains("/home/build/.local/share/porelo/providers")
                .endsWith("chown -R accept2:accept2 /home/accept2/.local");
    }

    @org.junit.jupiter.api.Test
    void aReportThatCannotBeReadAfterTheScenariosNeverFailsTheLeg() {

        // The first cache report ran on a session a restart had closed, and turned two green legs
        // red.
        org.assertj.core.api.Assertions.assertThat(
                        Leg.reported(
                                () -> {
                                    throw new java.io.IOException("Not connected");
                                }))
                .contains("could not be read")
                .contains("Not connected");
        org.assertj.core.api.Assertions.assertThat(
                        Leg.reported(() -> "  manifests answered by the cache: 4\n"))
                .contains("4");
    }

    @Test
    void theAcceptanceAccountsMayRestartTheMachineAndDoNothingElseAsRoot() {

        // 'systemd-run' and 'systemctl' with any arguments run anything as root, which the grant's
        // own comment said it did not allow: the suite asks for exactly a delayed reboot, and a
        // reboot when that fails.
        assertThat(Leg.restartGrant(List.of("build", "accept2")))
                .containsExactly(
                        "build ALL=(root) NOPASSWD: /usr/bin/systemd-run --on-active\\=1s /sbin/reboot, /sbin/reboot",
                        "accept2 ALL=(root) NOPASSWD: /usr/bin/systemd-run --on-active\\=1s /sbin/reboot, /sbin/reboot");
        assertThat(Leg.grantRestart(List.of("build")))
                .endsWith("visudo -c -f " + Leg.RESTART_GRANT);
    }

    // Harm: a rate limit at Maven Central for a release only a report compares with ends a leg.
    @Test
    void theSuitesMavenAsksForNoReleaseToCompareWith() {
        assertThat(Leg.suiteCommand("192.0.2.7", HostKey.any("a test"), List.of()))
                .contains("-Djapicmp.skip=true");
    }

    // Harm: named without the second switch, a module without such a test ends the leg; named for
    // failsafe too, the leg would run no scenario.
    @Test
    void theSuitesMavenRunsNoUnitTestsAgain() {
        assertThat(Leg.suiteCommand("192.0.2.7", HostKey.any("a test"), List.of()))
                .contains("-Dtest=" + Leg.NO_UNIT_TEST, "-Dsurefire.failIfNoSpecifiedTests=false")
                .noneMatch(argument -> argument.startsWith("-Dit.test"))
                .noneMatch(argument -> argument.startsWith("-DskipTests"));
    }

    @Test
    void theSuiteIsToldTheHostKeyTheMachineWasMadeWith() {
        final String line =
                "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAII3/bFHe8RDBtZ4jigNCAqf10R0vZ7xxOXQP0q2kuD7m";

        assertThat(Leg.suiteCommand("192.0.2.7", HostKey.pinned(line), List.of()))
                .contains(
                        "-Dporelo.acceptance.host=192.0.2.7",
                        "-Dporelo.acceptance.hostkey=" + line);
        assertThat(Leg.suiteCommand("192.0.2.7", HostKey.any("a test"), List.of()))
                .as("a machine nobody made a key for names none")
                .noneMatch(argument -> argument.startsWith("-Dporelo.acceptance.hostkey="));
    }

    @org.junit.jupiter.api.Test
    void anAccountBesideTheBuildUserGetsTheReadersTheBuildUserHas() {
        // Without its own copy, a feature run under that account found no plugin, or no provider
        // for the stub, and only the legs, which have several accounts, could show it.
        assertThat(Leg.prepare("accept2"))
                .contains("cp -r /home/build/.local/share/porelo/adapters ")
                .contains("/home/build/.local/share/porelo/providers ")
                .contains("/home/accept2/.local/share/porelo/");
    }

    // Harm: a leg that promises gVisor and runs the scenarios on the machine's own kernel.
    @Test
    void theRuntimeOptionTakesGvisorAndNothingElse() throws IOException {
        final List<String> said = new ArrayList<>();
        final String[] leg = {"leg", "--os", "ubuntu", "--repo", ".", "--runtime", "runsc"};

        assertThat(Main.run(leg, said::add, LegTest::nothingToRent)).isEqualTo(2);
        assertThat(said).containsExactly("--runtime takes gvisor, not runsc");

        leg[leg.length - 1] = "gvisor";
        assertThatThrownBy(() -> Main.run(leg, said::add, LegTest::nothingToRent))
                .as("the option is taken, and the leg goes on to rent")
                .hasMessage("nothing to rent");
    }

    @Test
    void underGvisorBothPassesRunOnlyTheTaggedScenariosWithTheKitsProperty() {
        assertThat(Leg.gvisorPasses(List.of("build", "accept2")))
                .containsExactly(
                        List.of(
                                "-Dporelo.acceptance.users=build,accept2",
                                "-Dporelo.acceptance.parallel=true",
                                "-Dporelo.acceptance.parallelism=2",
                                "-Dcucumber.filter.tags=@offline-task and not @standard-runtime"
                                        + " and not @restart and not @upgrade and not"
                                        + " @machine-package",
                                "-Dporelo.acceptance.runtime=gvisor",
                                Leg.FAIL_FAST),
                        List.of(
                                "-Dcucumber.filter.tags=@offline-task and not @standard-runtime"
                                        + " and @restart and not @machine-package",
                                "-Dporelo.acceptance.report=" + Leg.RESTART_REPORT,
                                "-Dporelo.acceptance.runtime=gvisor",
                                Leg.FAIL_FAST));
    }

    @Test
    void withoutTheOptionTheLegsTwoPassesAreAsTheyWere() {
        assertThat(Leg.suitePasses(List.of("build", "accept2")))
                .containsExactly(
                        List.of(
                                "-Dporelo.acceptance.users=build,accept2",
                                "-Dporelo.acceptance.parallel=true",
                                "-Dporelo.acceptance.parallelism=2",
                                "-Dcucumber.filter.tags=not @restart and not @upgrade"
                                        + " and not @machine-package",
                                Leg.FAIL_FAST),
                        List.of(
                                "-Dcucumber.filter.tags=@restart and not @machine-package",
                                "-Dporelo.acceptance.report=" + Leg.RESTART_REPORT,
                                Leg.FAIL_FAST));
    }

    private static Machines nothingToRent() {
        throw new IllegalStateException("nothing to rent");
    }
}
