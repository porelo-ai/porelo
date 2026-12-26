package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.identity.Probe;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The readiness report says whether git has its subtree command, which is a package of its own. */
class GitSubtreeTest {

    private static final String NAME = "git subtree";

    private static final String ASKED = "git subtree -h";

    // Harm: a machine that has the command is refused, since git exits 129 after printing a usage.
    @Test
    void aGitThatPrintsTheUsageHasTheCommand(@TempDir final Path dir) {
        assertThat(
                        probe(
                                dir,
                                new FakeCommandRunner()
                                        .failing(ASKED, 129, "usage: git subtree add", "")))
                .as("the finding on a git with the command")
                .isEqualTo(Probe.ok(NAME, "installed"));
    }

    // Harm: the same on git 2.56, which exits 0 after printing the usage it was asked for.
    @Test
    void aNewerGitThatEndsItsUsageWellHasTheCommand(@TempDir final Path dir) {
        assertThat(probe(dir, new FakeCommandRunner().answering(ASKED, "usage: git subtree add")))
                .isEqualTo(Probe.ok(NAME, "installed"));
    }

    // Harm: run inside a broken repository, doctor says the package is missing.
    @Test
    void gitIsAskedOutsideTheCallersFolder(@TempDir final Path dir) {
        final FakeCommandRunner runner = new FakeCommandRunner();
        probes(dir, runner);

        assertThat(runner.only(ASKED).workingDirectory())
                .as("where git is asked")
                .isEqualTo(Path.of("/"));
    }

    // Harm: the missing package shows only when the first subtree work fails at the gate.
    @Test
    void aGitWithoutTheCommandIsNotReadyAndNamesThePackage(@TempDir final Path dir) {
        final Probe probe =
                probe(
                        dir,
                        new FakeCommandRunner()
                                .failing(ASKED, 1, "git: 'subtree' is not a git command."));

        assertMissing(probe);
        assertThat(DoctorCommand.exit(List.of(probe), true))
                .as("doctor's exit code without the command")
                .isEqualTo(69);
    }

    // Harm: an installation git itself calls broken passes for one that works.
    @Test
    void anyOtherAnswerIsNoProofOfTheCommand(@TempDir final Path dir) {
        assertMissing(probe(dir, new FakeCommandRunner().failing(ASKED, 126, "broken")));
        assertMissing(probe(dir, new FakeCommandRunner().answering(ASKED, "")));
    }

    // Harm: a check that could not run counts as passed.
    @Test
    void aCheckThatCannotRunIsNotPassed(@TempDir final Path dir) {
        assertMissing(probe(dir, new FakeCommandRunner().missing("git")));
        assertMissing(probe(dir, new FakeCommandRunner().timingOut(ASKED)));
    }

    // Harm: a person reads about the subtree package before learning that git itself is absent.
    @Test
    void itIsReportedRightAfterGit(@TempDir final Path dir) {
        assertThat(probes(dir, new FakeCommandRunner()))
                .extracting(Probe::name)
                .as("the order of the findings")
                .containsSequence("git", NAME);
    }

    private static void assertMissing(final Probe probe) {
        assertThat(probe.state()).as("state of %s", probe).isEqualTo(Probe.State.MISSING);
        assertThat(probe.action()).as("the package to install").contains("git-subtree");
    }

    private static Probe probe(final Path dir, final FakeCommandRunner runner) {
        final List<Probe> found =
                probes(dir, runner).stream().filter(each -> NAME.equals(each.name())).toList();
        assertThat(found).as("the findings named '%s'", NAME).hasSize(1);
        return found.getFirst();
    }

    private static List<Probe> probes(final Path dir, final FakeCommandRunner runner) {
        final DoctorCommand doctor = new DoctorCommand();
        doctor.setContext(
                new PoreloContext(
                                runner,
                                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN));
        return doctor.probes();
    }
}
