package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.identity.Probe;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Scope;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Holds the lowest systemd Porelo works with: below it Porelo says which it found and which it
 * needs, and a version it cannot read refuses nothing.
 */
class SystemdFloorTest {

    private static FakeCommandRunner saying(final String banner) {
        return new FakeCommandRunner()
                .answering("systemd-run --version", banner + "\n+PAM +AUDIT +SELINUX -APPARMOR\n");
    }

    @Test
    void aVersionAtOrAboveTheFloorIsEnough() {
        for (final String banner :
                List.of(
                        "systemd 254 (254.5-1.fc39)",
                        "systemd 257 (257.9-1~deb13u1)",
                        "systemd 257 (257-9.el10)",
                        "systemd 258 (258.2-1.fc43)",
                        "systemd 259 (259-1ubuntu1)",
                        "systemd 1000")) {
            assertThat(SystemdFloor.ask(saying(banner)))
                    .as(banner)
                    .isInstanceOf(SystemdFloor.Enough.class);
        }
    }

    @Test
    void aVersionBelowTheFloorIsTooOld() {
        for (final String banner :
                List.of(
                        "systemd 253 (253.7-1.fc38)",
                        "systemd 252 (252.39-1~deb12u1)",
                        "systemd 252 (252-51.el9)",
                        "systemd 249 (249.11-0ubuntu3.12)")) {
            assertThat(SystemdFloor.ask(saying(banner)))
                    .as(banner)
                    .isInstanceOf(SystemdFloor.TooOld.class);
        }
    }

    @Test
    void theDoctorNamesAVersionBelowTheFloorAsUnsupported() {
        assertThat(SystemdFloor.ask(saying("systemd 252 (252-51.el9)")))
                .isInstanceOfSatisfying(
                        SystemdFloor.TooOld.class,
                        old ->
                                assertThat(old.refusal())
                                        .contains("systemd 252 is not supported")
                                        .contains("systemd 254 or newer"));
    }

    @Test
    void whatCannotBeReadIsUnreadRatherThanTooOld() {
        for (final String banner :
                List.of(
                        "",
                        "systemd-run: unrecognized option '--version'",
                        "systemd unknown",
                        "systemd 99999999999999999999",
                        "my systemd 252")) {
            assertThat(SystemdFloor.ask(saying(banner)))
                    .as(banner)
                    .isInstanceOf(SystemdFloor.Unread.class);
        }
    }

    @Test
    void aSystemdRunThatFailsOrIsMissingIsUnreadAndNotItsWords() {
        assertThat(
                        SystemdFloor.ask(
                                new FakeCommandRunner()
                                        .failing("systemd-run --version", 1, "systemd 252")))
                .isInstanceOfSatisfying(
                        SystemdFloor.Unread.class,
                        unread ->
                                assertThat(unread.sentence())
                                        .contains("exited 1")
                                        .doesNotContain("252")
                                        .contains("a start is not refused"));
        assertThat(SystemdFloor.ask(new FakeCommandRunner().missing(Scope.launcher())))
                .isInstanceOf(SystemdFloor.Unread.class);
    }

    @Test
    void theProgramAskedIsTheOneATaskScopeIsStartedWith() {
        final FakeCommandRunner runner = saying("systemd 259 (259-1ubuntu1)");

        SystemdFloor.ask(runner);

        assertThat(runner.invocations())
                .singleElement()
                .extracting(command -> command.describe())
                .isEqualTo(Scope.launcher() + " --version");
    }

    @Test
    void theDoctorCallsAMachineWithSystemd252MissingAndExits69(@TempDir final Path dir) {
        final FakeCommandRunner runner = saying("systemd 252 (252-51.el9)");

        final Probe probe = probe(dir, runner);

        assertThat(probe.state()).isEqualTo(Probe.State.MISSING);
        assertThat(probe.detail()).contains("systemd 252 is not supported");
        assertThat(DoctorCommand.exit(List.of(probe), true))
                .as("a missing systemd fails the doctor")
                .isEqualTo(69);
    }

    @Test
    void anUnreadableBannerIsUnknownAndLeavesTheDoctorsExitCodeAsItWas(@TempDir final Path dir) {
        final Probe unread = probe(dir, saying("Sun_systemd 1"));
        final Probe enough = probe(dir, saying("systemd 259 (259-1ubuntu1)"));

        assertThat(unread.state()).isEqualTo(Probe.State.UNKNOWN);
        assertThat(DoctorCommand.exit(List.of(unread), true))
                .as("unknown is no failure")
                .isEqualTo(DoctorCommand.exit(List.of(enough), true))
                .isZero();
    }

    private static Probe probe(final Path dir, final FakeCommandRunner runner) {
        final DoctorCommand doctor = new DoctorCommand();
        doctor.setContext(
                new PoreloContext(
                                runner,
                                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN));
        return doctor.probes().stream()
                .filter(found -> SystemdFloor.NAME.equals(found.name()))
                .findFirst()
                .orElseThrow();
    }
}
