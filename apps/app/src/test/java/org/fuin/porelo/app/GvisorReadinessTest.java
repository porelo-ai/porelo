package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.account.ProjectRegistry;
import org.fuin.porelo.app.base.GvisorInstallation.Found;
import org.fuin.porelo.app.base.GvisorInstallation.State;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.identity.Probe;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests doctor's line on gVisor: a machine that cannot run a gVisor task is a fault only where a
 * project of the account asks for one, and the line names what helps.
 */
class GvisorReadinessTest {

    private static final Found ABSENT = new Found(State.ABSENT, null, List.of(), null);

    private static Probe probe(final Found found, final String fault, final String... asking) {
        return new GvisorReadiness(found, Optional.ofNullable(fault), List.of(asking)).probe();
    }

    // Harm: every machine without gVisor reads as broken, or one a project needs it on as ready.
    @Test
    void missingIsAFaultOnlyWhereAProjectAsksForIt() {
        assertThat(probe(ABSENT, "gVisor is not installed").state()).isEqualTo(Probe.State.OK);

        final Probe asked = probe(ABSENT, "gVisor is not installed", "app", "web");

        assertThat(asked.state()).isEqualTo(Probe.State.MISSING);
        assertThat(asked.detail()).contains("not installed").contains("app, web");
        assertThat(asked.action())
                .isEqualTo("sudo /usr/share/porelo/setup/porelo-gvisor.sh install");
    }

    @Test
    void filesThatAreNotRootsAreSaidWhoeverAsks() {
        final Found found = new Found(State.UNREAD, null, List.of(), "runsc is not root's");
        final String fault = "gVisor's files cannot be trusted (runsc is not root's)";

        assertThat(probe(found, fault).detail()).contains("runsc is not root's");
        assertThat(probe(found, fault, "app").state()).isEqualTo(Probe.State.MISSING);
    }

    @Test
    void anOlderAcceptedReleaseIsNoFaultAndBothReleasesAreNamed() {
        final Probe older =
                probe(new Found(State.INSTALLED, "20251201.0", List.of(), null), null, "app");

        assertThat(older.state()).isEqualTo(Probe.State.OK);
        assertThat(older.detail())
                .contains("20251201.0", "20261224.0", "porelo-gvisor.sh install")
                .contains("lacks security_label");
    }

    @Test
    void anAccountWithoutAUserManagerIsToldWhatStartsOne() {
        final Found found = new Found(State.INSTALLED, "20261224.0", List.of(), null);

        assertThat(probe(found, "no systemd user manager", "app").action())
                .isEqualTo("loginctl enable-linger");
        assertThat(
                        new GvisorReadiness(found, Optional.of("no manager"), List.of("app"))
                                .rootCommand())
                .as("root has nothing to do")
                .isEmpty();
    }

    @Test
    void setupNamesTheRootCommandOnlyWhereAProjectAsks() {
        assertThat(new GvisorReadiness(ABSENT, Optional.of("x"), List.of()).rootCommand())
                .isEmpty();
        assertThat(new GvisorReadiness(ABSENT, Optional.of("x"), List.of("app")).rootCommand())
                .contains("sudo /usr/share/porelo/setup/porelo-gvisor.sh install");
    }

    @Test
    void aBlockThatDoesNotHoldUnderGvisorIsWhatDoctorSays() {
        final Probe standard = Probe.ok("network block", "held in a throwaway task from i");

        assertThat(
                        MachineReadiness.underGvisorToo(
                                        standard,
                                        Probe.missing("network block", "reached x", "act"))
                                .state())
                .isEqualTo(Probe.State.MISSING);
        assertThat(MachineReadiness.underGvisorToo(standard, standard).detail())
                .isEqualTo("held in a throwaway task from i, and under gVisor");
    }

    // Harm: doctor calls a machine ready, and the project's next start is refused.
    @Test
    void aProjectAsksWhereverThisAccountHasItFrom(@TempDir final Path dir) throws IOException {
        final PoreloContext context =
                new PoreloContext(
                        command -> {
                            throw new AssertionError("no command runs here");
                        },
                        new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                        arguments -> 0);
        final var places = context.paths().projects();
        write(places.defaultProjectFile("written"), "written", "gvisor");
        write(places.defaultProjectFile("ordinary"), "ordinary", "standard");
        final Path elsewhere = dir.resolve("checkout/porelo.yml");
        write(elsewhere, "recorded", "gvisor");
        new ProjectRegistry(places.projectRegistry()).remember("recorded", elsewhere);
        write(places.organizationClone("placed").resolve("project.yml"), "placed", "gvisor");
        OrganizationProjects.of(context)
                .write(
                        new OrganizationProjects.Placed(
                                "placed",
                                "0123456789012345678901234567890123456789",
                                "https://git.example.com/acme/porelo.git",
                                null,
                                List.of(),
                                null,
                                List.of(),
                                null));

        assertThat(GvisorReadiness.asking(context))
                .containsExactly("placed", "recorded", "written");
        assertThat(places.defaultProjectFile("default"))
                .as("doctor writes no project of its own accord")
                .doesNotExist();
    }

    private static void write(final Path file, final String project, final String runtime)
            throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(
                file,
                "project:\n  name: \""
                        + project
                        + "\"\n  security_class: \"offline\"\n  runtime: \""
                        + runtime
                        + "\"\nimage:\n  from: \"ubuntu:24.04\"\n");
    }
}
