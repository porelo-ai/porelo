package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandRunner;
import org.junit.jupiter.api.Test;

/** Backing up the mirror and restoring it from a bundle. */
class MirrorBackupTest extends GitGateFixture {

    @Test
    void backsUpAndRestoresTheMirror() throws IOException {

        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushAs("task-1");

        final Path bundle = root.resolve("backup/mirror.bundle");
        gate.backup(bundle);

        assertThat(bundle).exists();
        assertThat(gate.verifyBackup(bundle)).isTrue();

        final Path elsewhere = root.resolve("restored.git");
        final GitGate restored = new GitGate(runner, elsewhere, GateMode.GATEKEEPING, null);
        restored.restore(bundle);

        // The pending push has to survive: it is exactly the work an operator restoring a backup is
        // least able to reconstruct.
        assertThat(restored.pending()).containsExactly("task-1");
    }

    @Test
    void aRestoredBundleKeepsMainAsItsDefaultBranch() throws IOException {
        git(root, "init", "--initial-branch=main", work.toString());
        makeCommit("porelo.yml", "image: ubuntu:24.04\n");
        final Path bundle = root.resolve("carried.bundle");
        git(work, "bundle", "create", bundle.toString(), "HEAD", "main");
        final GitGate gate = new GitGate(runner, mirror, GateMode.OFFLINE, null);

        gate.restore(bundle);

        assertThat(
                        git(root, "--git-dir", mirror.toString(), "symbolic-ref", "HEAD")
                                .standardOutput()
                                .strip())
                .as(
                        "a carried project or restored backup must have a default branch to start tasks")
                .isEqualTo("refs/heads/main");
    }

    @Test
    void aRestoredBundleKeepsTheTaskBranchesOfTheProjectsSchemeFromTheTasks() throws IOException {

        // An offline project's mirror is never refreshed: what a restore leaves is what every task
        // fetches.
        git(root, "init", "--initial-branch=main", work.toString());
        makeCommit("porelo.yml", "image: ubuntu:24.04\n");
        git(work, "branch", "bugfix/porelo/other");
        final Path bundle = root.resolve("carried.bundle");
        git(work, "bundle", "create", bundle.toString(), "--all");
        final GitGate gate =
                new GitGate(runner, mirror, GateMode.OFFLINE, null)
                        .taskBranches(
                                new org.fuin.porelo.core.project.BranchScheme(
                                        "bugfix/porelo/{task}", "^bugfix/porelo/.+$"));

        gate.restore(bundle);

        assertThat(gate.branches()).containsOnlyKeys("main");
    }

    @Test
    void aRestoredBundleUsesTheBranchAtItsHeadCommit() throws IOException {
        git(root, "init", "--initial-branch=main", work.toString());
        makeCommit("base.txt", "base\n");
        git(work, "checkout", "-b", "develop");
        makeCommit("porelo.yml", "image: ubuntu:24.04\n");
        final Path bundle = root.resolve("carried.bundle");
        git(work, "bundle", "create", bundle.toString(), "HEAD", "develop", "main");
        final GitGate gate = new GitGate(runner, mirror, GateMode.OFFLINE, null);

        gate.restore(bundle);

        assertThat(
                        git(root, "--git-dir", mirror.toString(), "symbolic-ref", "HEAD")
                                .standardOutput()
                                .strip())
                .as(
                        "tasks must start from the bundle's default branch and read its project configuration")
                .isEqualTo("refs/heads/develop");
    }

    @Test
    void aRestoredBundleWithoutHeadUsesItsOnlyBranch() throws IOException {
        git(root, "init", "--initial-branch=main", work.toString());
        makeCommit("porelo.yml", "image: ubuntu:24.04\n");
        final Path bundle = root.resolve("carried.bundle");
        git(work, "bundle", "create", bundle.toString(), "main");
        final GitGate gate = new GitGate(runner, mirror, GateMode.OFFLINE, null);

        gate.restore(bundle);

        assertThat(
                        git(root, "--git-dir", mirror.toString(), "symbolic-ref", "HEAD")
                                .standardOutput()
                                .strip())
                .as(
                        "a single-branch bundle must remain usable even when it does not advertise HEAD")
                .isEqualTo("refs/heads/main");
    }

    @Test
    void refusesToRestoreOverAnExistingMirror() throws IOException {

        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushAs("task-1");
        final Path bundle = root.resolve("mirror.bundle");
        gate.backup(bundle);

        // Restoring in place would silently discard whatever has been pushed since the backup.
        assertThatThrownBy(() -> gate.restore(bundle))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("Move it aside first");
    }

    @Test
    void refusesToRestoreSomethingThatIsNotABundle() throws IOException {

        final Path notABundle = root.resolve("junk.bundle");
        Files.writeString(notABundle, "definitely not a git bundle");

        final Path fresh = root.resolve("fresh.git");
        final GitGate gate = new GitGate(runner, fresh, GateMode.GATEKEEPING, null);

        assertThatThrownBy(() -> gate.restore(notABundle))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("not a usable git bundle");

        // The half-made repository must not survive, or the next restore reports that a mirror
        // already exists when what exists is the wreckage of this attempt.
        assertThat(fresh.resolve("objects")).doesNotExist();
    }

    @Test
    void aRestoreWhoseFetchFailsLeavesNoMirrorBehind() throws IOException {
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushAs("task-1");
        final Path bundle = root.resolve("mirror.bundle");
        gate.backup(bundle);
        final Path gates = Files.createDirectories(root.resolve("gates"));
        final var fetched = new java.util.concurrent.atomic.AtomicBoolean();
        final CommandRunner fetchFails =
                command -> {
                    if (!command.arguments().contains("fetch")) return runner.run(command);
                    fetched.set(true);
                    return runner.run(Command.of("false"));
                };
        final GitGate restored =
                new GitGate(fetchFails, gates.resolve("restored.git"), GateMode.GATEKEEPING, null);

        assertThatThrownBy(() -> restored.restore(bundle))
                .as("the bundle's refs never arrive")
                .isInstanceOf(GateException.class);
        assertThat(fetched).as("the failure came from the fetch").isTrue();
        // A mirror there reads as the project's, and every later start serves from it: one that
        // holds nothing would be served as if it held the backup.
        assertThat(entries(gates)).as("what the failed restore left").isEmpty();
    }

    @Test
    void aRestoreOntoAnEmptyDirectoryPutsTheMirrorThere() throws IOException {
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushAs("task-1");
        final Path bundle = root.resolve("mirror.bundle");
        gate.backup(bundle);
        final Path gates = Files.createDirectories(root.resolve("gates"));
        final Path empty = Files.createDirectories(gates.resolve("restored.git"));
        final GitGate restored = new GitGate(runner, empty, GateMode.GATEKEEPING, null);

        restored.restore(bundle);

        assertThat(restored.pending()).containsExactly("task-1");
        assertThat(entries(gates)).as("only the mirror").containsExactly("restored.git");
    }

    @Test
    void verifyingWithoutARepositoryIsRefusedRatherThanAnsweredWrongly() throws IOException {

        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushAs("task-1");
        final Path bundle = root.resolve("mirror.bundle");
        gate.backup(bundle);

        // git needs a repository to check a bundle's prerequisites against, so answering this from
        // nowhere would be a guess. Whether the surrounding directory happens to be a git
        // repository must not change the result.
        final GitGate nowhere =
                new GitGate(runner, root.resolve("absent.git"), GateMode.GATEKEEPING, null);

        assertThatThrownBy(() -> nowhere.verifyBackup(bundle))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("without a repository");
    }

    @Test
    void saysSoRatherThanFailingWhenThereIsNothingToBackUp() {

        final GitGate gate = gate(GateMode.GATEKEEPING, null);

        assertThatThrownBy(() -> gate.backup(root.resolve("empty.bundle")))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("nothing to back up");
    }

    @Test
    void aRestoreAsksNoLendingForACredentialAndALaterOneStillDoes() throws IOException {
        final GitGate gate = gate(GateMode.GATEKEEPING, null);
        pushAs("task-1");
        final Path bundle = root.resolve("mirror.bundle");
        gate.backup(bundle);
        final var leases = new java.util.concurrent.atomic.AtomicInteger();
        final GitCredentials counting =
                url -> {
                    leases.incrementAndGet();
                    return GitCredentials.Lease.EMPTY;
                };
        final GitGate restored =
                new GitGate(runner, root.resolve("restored.git"), GateMode.GATEKEEPING, null)
                        .using(counting);

        restored.restore(bundle);

        assertThat(leases.get()).as("a restore reaches no remote").isZero();
        assertThat(restored.pending()).containsExactly("task-1");
    }

    @Test
    void aRestoreOfSomethingThatIsNoBundleLeavesNoSiblingBesideTheMirror() throws IOException {
        final Path gates = Files.createDirectories(root.resolve("gates"));
        final Path notABundle = Files.writeString(root.resolve("not-a.bundle"), "text");
        final GitGate restored =
                new GitGate(runner, gates.resolve("restored.git"), GateMode.GATEKEEPING, null);

        assertThatThrownBy(() -> restored.restore(notABundle)).isInstanceOf(GateException.class);

        assertThat(entries(gates)).as("what the failed restore left").isEmpty();
    }
}
