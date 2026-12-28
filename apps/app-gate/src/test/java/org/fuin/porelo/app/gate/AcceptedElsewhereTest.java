package org.fuin.porelo.app.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.GateMode;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.gate.GitHttpServer;
import org.fuin.porelo.gate.SignedArrivals;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests whose commits a task's gate does not ask that task's own signature of. */
class AcceptedElsewhereTest {

    private static final String B = GitGate.INCOMING + "b";

    @TempDir Path dir;

    private final CommandRunner runner = new ProcessCommandRunner();

    private Path mirror;

    private GitGate gate;

    private String first;

    private String second;

    @BeforeEach
    void twoCommitsInAMirror() {
        mirror = dir.resolve("mirror.git");
        runner.runOrFail(Command.of("git", "init", "-q", "--bare", mirror.toString()));
        first = commit("first");
        second = commit("second", "-p", first);
        gate = new GitGate(runner, mirror, GateMode.GATEKEEPING, null);
    }

    @Test
    void onlyTheTasksOwnBaseAndTheWorkItReadsAreLeftOutAndOnlyOnceAccepted() {
        // Harm: an unsigned commit passes a certified task's check without anybody having read it.
        gate.keepBase("b", first);
        gate.recordLanded("a", "main", second);
        assertThat(GateServeCommand.acceptedElsewhere(gate, B, List.of("a")))
                .as("nobody accepted either")
                .isEmpty();

        gate.recordAccepted(first);
        assertThat(GateServeCommand.acceptedElsewhere(gate, B, List.of("a")))
                .as("what landed after the accepted commit is the task's to answer for")
                .containsExactly(first);

        gate.recordAccepted(second);
        assertThat(GateServeCommand.acceptedElsewhere(gate, B, List.of("a")))
                .containsExactly(first, second);
        assertThat(GateServeCommand.acceptedElsewhere(gate, GitGate.INCOMING + "c", List.of()))
                .as("another task has neither")
                .isEmpty();
        assertThat(
                        GateServeCommand.acceptedElsewhere(
                                gate, GitGate.INCOMING + "c", List.of("", "../incoming/c", "a/..")))
                .as("a name that is no task's is left out, and does not end the gate")
                .isEmpty();
    }

    // Harm: no push is taken of a task started where the person added commits of their own.
    @Test
    void theCheckoutsBranchATaskStartedFromIsNotAskedItsSignature() throws Exception {
        gate.keepBase("b", first);
        new TaskBase("porelo/earlier", "CHECKOUT").writeForGate(mirror, "b");

        assertThat(GateServeCommand.acceptedElsewhere(gate, B, List.of())).containsExactly(first);

        // Harm: another task leaves the person's commits out as if somebody had accepted them.
        assertThat(
                        GateServeCommand.accepting(gate, "b", (old, commit) -> null)
                                .judge(SignedArrivals.ZERO, second))
                .isNull();
        assertThat(gate.accepted(second)).isFalse();

        gate.recordAccepted(first);
        GateServeCommand.accepting(gate, "b", (old, commit) -> null)
                .judge(SignedArrivals.ZERO, second);
        assertThat(gate.accepted(second)).as("on work somebody accepted").isTrue();
    }

    @Test
    void workOnTheMainBranchIsEverybodysBase() {
        gate.recordLanded("a", "main", first);
        git("update-ref", "refs/heads/main", second);
        git("symbolic-ref", "HEAD", "refs/heads/main");

        assertThat(GateServeCommand.acceptedElsewhere(gate, B, List.of("a")))
                .containsExactly(first);
    }

    @Test
    void aPushNothingJudgedNeitherMarksItsCommitNorTakesAnEarlierMarkAway() {
        // Harm: a task without a certificate vouches for a commit, or taints another task's work.
        GatePassing.of(gate, GitGate.INCOMING + "a", "main").passOn(first);
        assertThat(gate.accepted(first)).isFalse();

        gate.recordAccepted(first);
        GatePassing.of(gate, GitGate.INCOMING + "a", "main").passOn(first);
        assertThat(gate.accepted(first)).isTrue();
    }

    @Test
    void theSignatureJudgeMarksOnlyThePushItAccepted() throws Exception {
        assertThat(
                        GateServeCommand.accepting(gate, "b", (old, commit) -> "unsigned")
                                .judge(SignedArrivals.ZERO, first))
                .isEqualTo("unsigned");
        assertThat(gate.accepted(first)).isFalse();

        assertThat(
                        GateServeCommand.accepting(gate, "b", (old, commit) -> null)
                                .judge(SignedArrivals.ZERO, second))
                .isNull();
        assertThat(gate.accepted(second)).isTrue();
        assertThat(gate.accepted(first)).as("nothing is inferred for what is below it").isFalse();
    }

    @Test
    void whatTheRefHeldBeforeIsLeftOutOnlyOnceAccepted() throws Exception {
        // Harm: a gate killed while it judged leaves an unsigned commit the next push vouches for.
        final List<String> asked = new java.util.ArrayList<>();
        final GitHttpServer.Arrivals judge =
                GateServeCommand.accepting(
                        gate,
                        "b",
                        (old, commit) -> {
                            asked.add(old);
                            return "unsigned";
                        });

        judge.judge(first, second);
        gate.recordAccepted(first);
        judge.judge(first, second);

        assertThat(asked).containsExactly(SignedArrivals.ZERO, first);
    }

    @Test
    void onlyTheStartingHeadOfAPullRequestIsLeftOutUnacceptedAndStaysUnaccepted() throws Exception {
        // Harm: a later task on this one's work passes commits nobody accepted.
        git("update-ref", "refs/heads/old", first);
        final GitGate goingOn = new GitGate(runner, mirror, GateMode.ONLINE, mirror.toString());
        goingOn.goOnIn("b", "old", first);
        goingOn.recordLanded("a", "main", second);

        assertThat(GateServeCommand.acceptedElsewhere(goingOn, B, List.of("a")))
                .as("the starting head by its id, and not the work it reads")
                .containsExactly(first);
        GateServeCommand.accepting(goingOn, "b", (old, commit) -> null).judge("", second);
        assertThat(goingOn.accepted(first)).isFalse();
        assertThat(goingOn.accepted(second)).isFalse();

        goingOn.recordLanded("b", "old", second);
        goingOn.keepBase("c", second);
        assertThat(
                        GateServeCommand.acceptedElsewhere(
                                goingOn, GitGate.INCOMING + "c", List.of("b")))
                .as("a later task on its landed work")
                .isEmpty();
    }

    @Test
    void aLookupThatFailsIsAFailureAndLeavesNothingOut() {
        gate.recordLanded("a", "main", first);
        final GitGate failing =
                new GitGate(
                        command ->
                                command.arguments().contains("for-each-ref")
                                        ? new CommandResult(command, 128, "", "fatal")
                                        : runner.run(command),
                        mirror,
                        GateMode.GATEKEEPING,
                        null);

        assertThatThrownBy(() -> GateServeCommand.acceptedElsewhere(failing, B, List.of("a")))
                .isInstanceOf(GateException.class);
    }

    private String commit(final String message, final String... parents) {
        final List<String> all =
                new java.util.ArrayList<>(
                        List.of(
                                "-c",
                                "user.name=T",
                                "-c",
                                "user.email=t@example.com",
                                "commit-tree",
                                git("hash-object", "-w", "-t", "tree", "/dev/null"),
                                "-m",
                                message));
        all.addAll(List.of(parents));
        return git(all.toArray(String[]::new));
    }

    private String git(final String... arguments) {
        final List<String> all = new java.util.ArrayList<>(List.of("git", "-C", mirror.toString()));
        all.addAll(List.of(arguments));
        return runner.runOrFail(Command.of(all)).standardOutput().strip();
    }
}
