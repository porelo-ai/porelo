package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A mirror seeded from the person's checkout, in a project with no upstream, follows the checkout
 * when a task starts from it: fast-forward only, never back over what the mirror holds beyond it.
 */
class GateFollowsCheckoutTest {

    @TempDir Path dir;

    private final CommandRunner runner = new ProcessCommandRunner();

    private Path checkout;

    private Path mirror;

    private GitGate gate;

    @BeforeEach
    void seeded() {
        checkout = dir.resolve("checkout");
        mirror = dir.resolve("mirror.git");
        git(dir, "init", "-q", "-b", "main", checkout.toString());
        git(checkout, "config", "user.email", "t@example.com");
        git(checkout, "config", "user.name", "T");
        git(checkout, "commit", "-q", "--allow-empty", "-m", "initial");
        gate = new GitGate(runner, mirror, GateMode.GATEKEEPING, null, checkout.toString());
        gate.initialize();
    }

    private String head(final Path repository, final String ref) {
        return git(repository, "rev-parse", ref).strip();
    }

    @Test
    void aCommitMadeInTheCheckoutSinceTheSeedReachesTheMirror() {
        git(checkout, "commit", "-q", "--allow-empty", "-m", "a key");

        final String said = gate.followCheckout(checkout, "main");

        assertThat(said).isEmpty();
        assertThat(head(mirror, "refs/heads/main")).isEqualTo(head(checkout, "HEAD"));
    }

    @Test
    void aBranchOnlyTheCheckoutHoldsReachesTheMirror() {
        git(checkout, "checkout", "-q", "-b", "topic");
        git(checkout, "commit", "-q", "--allow-empty", "-m", "topic work");

        assertThat(gate.followCheckout(checkout, "topic")).isEmpty();
        assertThat(head(mirror, "refs/heads/topic")).isEqualTo(head(checkout, "HEAD"));
    }

    @Test
    void aMirrorAheadOfTheCheckoutIsNeverMovedBackAndTheStartIsTold() {
        git(checkout, "commit", "-q", "--allow-empty", "-m", "approved");
        assertThat(gate.followCheckout(checkout, "main")).isEmpty();
        final String ahead = head(mirror, "refs/heads/main");
        git(checkout, "reset", "-q", "--hard", "HEAD~1");

        final String said = gate.followCheckout(checkout, "main");

        assertThat(head(mirror, "refs/heads/main")).isEqualTo(ahead);
        assertThat(said)
                .contains(ahead.substring(0, 12))
                .contains(head(checkout, "HEAD").substring(0, 12))
                .contains("starts from the mirror's");
    }

    @Test
    void aMirrorThatHasDivergedIsKeptAndTheStartIsTold() {
        git(checkout, "commit", "-q", "--allow-empty", "-m", "one");
        assertThat(gate.followCheckout(checkout, "main")).isEmpty();
        final String mirrored = head(mirror, "refs/heads/main");
        git(checkout, "reset", "-q", "--hard", "HEAD~1");
        git(checkout, "commit", "-q", "--allow-empty", "-m", "other");

        final String said = gate.followCheckout(checkout, "main");

        assertThat(head(mirror, "refs/heads/main")).isEqualTo(mirrored);
        assertThat(said).contains(mirrored.substring(0, 12)).contains("starts from the mirror's");
    }

    @Test
    void aTaskBranchCheckedOutHereNeverReachesTheMirror() {
        // The gate keeps a task's branch out of the mirror every task fetches from.
        git(checkout, "checkout", "-q", "-b", "porelo/fix-1");
        git(checkout, "commit", "-q", "--allow-empty", "-m", "a task's work");

        final String said = gate.followCheckout(checkout, "porelo/fix-1");

        assertThat(gate.resolves("refs/heads/porelo/fix-1")).isFalse();
        assertThat(said).contains("porelo/fix-1").contains("--from");
    }

    // Harm: a checkout's branch replaces what the gate holds of a task, or a later move of it
    // changes
    // what a running task is reviewed against.
    @Test
    void aTaskBranchIsKeptAsTheNewTasksBaseAloneHoweverItMovesLater() {
        final String first = head(checkout, "HEAD");
        git(checkout, "switch", "-q", "-c", "porelo/fix-1");
        git(checkout, "commit", "-q", "--allow-empty", "-m", "approved work");
        final String standsOn = head(checkout, "HEAD");
        final List<String> ofTheTask =
                List.of(
                        GitGate.INCOMING + "fix-1",
                        GitGate.BASE + "fix-1",
                        GitGate.LANDED + "fix-1/porelo/fix-1");
        ofTheTask.forEach(ref -> git(mirror, "update-ref", ref, first));

        assertThat(gate.keepCheckoutsBase("next", checkout, "porelo/fix-1")).isEqualTo(standsOn);

        git(checkout, "commit", "-q", "--allow-empty", "-m", "a later commit");
        assertThat(gate.keepCheckoutsBase("other", checkout, "porelo/fix-1"))
                .as("another start, after the branch moved")
                .isEqualTo(head(checkout, "HEAD"));
        git(checkout, "switch", "-q", "main");
        git(checkout, "branch", "-q", "-D", "porelo/fix-1");
        assertThat(head(mirror, GitGate.BASE + "next")).isEqualTo(standsOn);
        assertThat(ofTheTask).allMatch(ref -> first.equals(head(mirror, ref)));
        assertThat(gate.branches()).containsOnlyKeys("main");
    }

    @Test
    void aBaseATaskHasIsNeverReplacedFromACheckout() {
        final String first = head(checkout, "HEAD");
        gate.keepBase("next", first);
        git(checkout, "switch", "-q", "-c", "porelo/fix-1");
        git(checkout, "commit", "-q", "--allow-empty", "-m", "ahead of the base");

        assertThatThrownBy(() -> gate.keepCheckoutsBase("next", checkout, "porelo/fix-1"))
                .isInstanceOf(GateException.class);

        assertThat(head(mirror, GitGate.BASE + "next")).isEqualTo(first);
    }

    // Harm: git exits 0 without the commit, and the task starts from none or from another.
    @Test
    void aBranchThatCannotBeTakenWholeIsRefusedAndLeavesNoBase() {
        git(checkout, "commit", "-q", "--allow-empty", "-m", "second");
        final Path cut = dir.resolve("cut");
        git(dir, "clone", "-q", "--depth", "1", "file://" + checkout, cut.toString());
        git(cut, "switch", "-q", "-c", "porelo/fix-1");
        final GitGate empty =
                new GitGate(runner, dir.resolve("empty.git"), GateMode.GATEKEEPING, null);
        empty.initialize();

        assertThatThrownBy(() -> empty.keepCheckoutsBase("next", cut, "porelo/fix-1"))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("--unshallow");
        assertThatThrownBy(() -> empty.keepCheckoutsBase("next", cut, "porelo/gone"))
                .isInstanceOf(GateException.class);

        assertThat(empty.resolves(GitGate.BASE + "next")).isFalse();
    }

    @Test
    void aFetchThatFailsForAnotherReasonSaysThatReason() {
        git(checkout, "commit", "-q", "--allow-empty", "-m", "later");
        // A repository that holds no such branch: the fetch fails, and not for a divergence.
        final Path broken = dir.resolve("not-a-repository");
        git(dir, "init", "-q", "-b", "main", broken.toString());

        final String said = gate.followCheckout(broken, "main");

        assertThat(said)
                .doesNotContain("is not your checkout's")
                .contains("could not be brought")
                .as("git's own reason, not a guess")
                .contains("refs/heads/main");
    }

    @Test
    void aGateThatForwardsToAnUpstreamLeavesItToTheRefresh() {
        final GitGate forwarding =
                new GitGate(
                        runner,
                        dir.resolve("other.git"),
                        GateMode.GATEKEEPING,
                        checkout.toString(),
                        checkout.toString());
        forwarding.initialize();
        git(checkout, "commit", "-q", "--allow-empty", "-m", "later");

        assertThat(forwarding.followCheckout(checkout, "main")).isEmpty();
        assertThat(head(dir.resolve("other.git"), "refs/heads/main"))
                .isNotEqualTo(head(checkout, "HEAD"));
    }

    @ParameterizedTest(name = "approved work goes back into the checkout: {0}")
    @ValueSource(booleans = {false, true})
    void aShallowCheckoutSeedsNoMirrorUntilItIsWhole(final boolean back) {
        git(checkout, "commit", "-q", "--allow-empty", "-m", "second");
        final Path shallow = dir.resolve("shallow");
        git(dir, "clone", "-q", "--depth", "1", "file://" + checkout, shallow.toString());
        final Path fresh = dir.resolve("fresh.git");
        final GitGate seeded =
                new GitGate(
                        runner,
                        fresh,
                        GateMode.GATEKEEPING,
                        back ? shallow.toString() : null,
                        shallow.toString());

        assertThatThrownBy(seeded::initialize)
                .isInstanceOf(GateException.ShallowSeed.class)
                .hasMessageContaining("shallow clone")
                .hasMessageContaining(shallow + " is a shallow clone")
                .hasMessageContaining("run 'git fetch --unshallow' in it and start again");
        assertThat(dir.toFile().list())
                .as("neither the mirror nor what it was made in is left")
                .noneMatch(name -> name.contains("fresh.git"));

        git(shallow, "fetch", "-q", "--unshallow");
        seeded.initialize();

        final Path work = dir.resolve("work");
        git(dir, "init", "-q", work.toString());
        git(work, "fetch", "-q", fresh.toString(), "refs/heads/main:refs/heads/taken");
        assertThat(head(work, "refs/heads/taken")).isEqualTo(head(checkout, "HEAD"));
    }

    private String git(final Path in, final String... args) {
        final List<String> all = new ArrayList<>(List.of("git", "-C", in.toString()));
        all.addAll(List.of(args));
        return runner.runOrFail(Command.of(all)).standardOutput();
    }
}
