package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What a task's work may do on a branch its upstream already holds, with real repositories. */
class GateBranchMovedTest {

    private static final String FEATURE = "feature";

    private final CommandRunner runner = new ProcessCommandRunner();

    /** Every push a gate ran, to say with which options. */
    private final List<List<String>> pushes = new ArrayList<>();

    @TempDir Path dir;

    private Path upstream;

    private Path work;

    private Path mirror;

    private String base;

    /** The task's work on the branch, and the same rewritten. */
    private String mine;

    private String rewritten;

    @BeforeEach
    void aBranchThatIsThereBeforeTheTask() {
        upstream = dir.resolve("upstream.git");
        work = dir.resolve("work");
        mirror = dir.resolve("mirror.git");
        git(dir, "init", "--bare", "-q", "-b", "main", upstream.toString());
        git(dir, "clone", "-q", upstream.toString(), work.toString());
        git(work, "config", "user.name", "Developer");
        git(work, "config", "user.email", "developer@example.org");
        base = commit("base");
        git(work, "push", "-q", "origin", "HEAD:refs/heads/main", "HEAD:refs/heads/" + FEATURE);
        gate(GateMode.ONLINE).initialize();
        mine = commit("the task's work");
        git(work, "commit", "--amend", "--allow-empty", "-q", "-m", "the task's work, rewritten");
        rewritten = git(work, "rev-parse", "HEAD");
    }

    // Harm: a branch other people work on is forced, and their commits are gone.
    @Test
    void onABranchThatWasThereWorkOnlyAddsAndNoPushCarriesAForceOption() {
        arrived(mine);
        assertThat(online().passOn("fix", FEATURE, mine)).as("grown from it").isNull();
        assertThat(at(FEATURE)).isEqualTo(mine);

        arrived(rewritten);
        assertThat(online().passOn("fix", FEATURE, rewritten))
                .as("not even over what this gate sent there")
                .contains("moved at the upstream")
                .contains("nothing was replaced");
        assertThatThrownBy(() -> guarded().approve("fix", FEATURE, rewritten))
                .isInstanceOf(GateException.BranchMoved.class);

        assertThat(at(FEATURE)).isEqualTo(mine);
        assertThat(pushes)
                .isNotEmpty()
                .allSatisfy(push -> assertThat(push).noneMatch(word -> word.contains("force")));
    }

    @Test
    void anApprovalOntoABranchThatMovedIsRefusedByNameAndTheMergedWorkLands() {
        arrived(mine);
        final String theirs = anotherPersonPushes(FEATURE);

        final GateException.BranchMoved moved =
                catchThrowableOfType(
                        GateException.BranchMoved.class,
                        () -> guarded().approve("fix", FEATURE, mine));

        assertThat(moved.branch()).isEqualTo(FEATURE);
        assertThat(moved.now()).isEqualTo(theirs);
        assertThat(at(FEATURE)).isEqualTo(theirs);
        assertThat(guarded().pending()).as("the work still waits").contains("fix");

        final String merged = mergedInTheTask(mine);
        arrived(merged);
        guarded().approve("fix", FEATURE, merged);
        assertThat(at(FEATURE)).isEqualTo(merged);
    }

    // Harm: an agent is told to bring its work up to date and has no way to see with what.
    @Test
    void aRefusedPushShowsTheMovedCommitToItsTaskAloneUntilItsWorkLands() {
        arrived(mine);
        final String theirs = anotherPersonPushes(FEATURE);

        assertThat(online().passOn("fix", FEATURE, mine))
                .contains(theirs)
                .contains("git fetch porelo " + GitGate.MOVED + "fix");

        assertThat(shownTo("fix")).contains(theirs + "\t" + GitGate.MOVED + "fix");
        assertThat(shownTo("fix-2")).doesNotContain(GitGate.MOVED);
        final String merged = mergedInTheTask(mine);
        arrived(merged);
        assertThat(online().passOn("fix", FEATURE, merged)).isNull();
        assertThat(at(FEATURE)).isEqualTo(merged);
        assertThat(shownTo("fix")).doesNotContain(GitGate.MOVED);
    }

    // Harm: a commit of somebody else came in with the task's push, and its next rewrite drops it.
    @Test
    void aRewriteThatLeavesOutWhatSomebodyElseAddedIsRefusedThoughThisGateSentTheHead() {
        arrived(mine);
        assertThat(online().passOn("fix", "porelo/fix", mine)).isNull();
        arrived(rewritten);
        assertThat(online().passOn("fix", "porelo/fix", rewritten)).as("its own").isNull();
        final String theirs = anotherPersonPushes("porelo/fix");
        // git merges what only adds by moving to it: the work is then their very commit.
        final String merged = mergedOver(rewritten, theirs, "--ff-only");
        arrived(merged);
        assertThat(online().passOn("fix", "porelo/fix", merged)).as("on top of theirs").isNull();

        arrived(mine);
        assertThat(online().passOn("fix", "porelo/fix", mine)).contains("nothing was replaced");
        assertThatThrownBy(() -> guarded().approve("fix", "porelo/fix", mine))
                .as("the task's own name: another one is offered")
                .isInstanceOf(GateException.BranchExists.class);
        assertThat(at("porelo/fix")).isEqualTo(merged);

        git(work, "checkout", "-q", "--detach", theirs);
        final String kept = commit("the task's work anew, on top of theirs");
        arrived(kept);
        assertThat(online().passOn("fix", "porelo/fix", kept)).as("theirs is in it").isNull();
        assertThat(at("porelo/fix")).isEqualTo(kept);
    }

    // Harm: a push that stalled and landed later leaves no word of whose commit it went on top of.
    @Test
    void aStalledPushThatLandsLaterStillKeepsWhatSomebodyElseAdded() {
        arrived(mine);
        assertThat(online().passOn("fix", "porelo/fix", mine)).isNull();
        final String theirs = anotherPersonPushes("porelo/fix");
        final String merged = mergedOver(mine, theirs, "--no-ff");
        arrived(merged);
        final CommandRunner stalling =
                command -> {
                    if (command.arguments().contains("push")) {
                        throw CommandException.timedOut(command, Duration.ofSeconds(1), "");
                    }
                    return runner.run(command);
                };
        assertThat(gate(GateMode.ONLINE, stalling).passOn("fix", "porelo/fix", merged)).isNotNull();
        git(work, "push", "-q", "origin", merged + ":refs/heads/porelo/fix");

        arrived(rewritten);
        assertThat(online().passOn("fix", "porelo/fix", rewritten))
                .contains("nothing was replaced");
        assertThat(at("porelo/fix")).isEqualTo(merged);
    }

    // Harm: somebody makes the branch while the push runs, and the gate takes it for its own.
    @Test
    void aBranchSomebodyMakesWhileThePushRunsIsNotTakenForThisGates() {
        final CommandRunner racing =
                command -> {
                    if (command.arguments().contains("push")) {
                        git(upstream, "update-ref", "refs/heads/porelo/fix", base);
                    }
                    return runner.run(command);
                };
        arrived(mine);

        assertThat(gate(GateMode.ONLINE, racing).passOn("fix", "porelo/fix", mine))
                .contains("nothing was replaced");
        assertThat(at("porelo/fix")).isEqualTo(base);

        assertThat(online().passOn("fix", "porelo/fix", mine)).as("it grew from it").isNull();
        arrived(rewritten);
        assertThat(online().passOn("fix", "porelo/fix", rewritten))
                .as("a branch somebody else made")
                .contains("nothing was replaced");
        assertThat(at("porelo/fix")).isEqualTo(mine);
    }

    @Test
    void anApprovalReplacesItsOwnEarlierOneOnABranchItMadeAndNeverInACheckout() {
        arrived(mine);
        guarded().approve("fix", "porelo/fix", mine);
        arrived(rewritten);

        assertThatThrownBy(() -> guarded().intoCheckout().approve("fix", "porelo/fix", rewritten))
                .as("the person may stand on it")
                .isInstanceOf(GateException.BranchExists.class);
        assertThat(at("porelo/fix")).isEqualTo(mine);

        guarded().approve("fix", "porelo/fix", rewritten);
        assertThat(at("porelo/fix")).isEqualTo(rewritten);
    }

    @Test
    void aNewTaskOfTheNameInheritsNeitherTheBranchNorTheMovedCommit() {
        arrived(mine);
        assertThat(online().passOn("fix", "porelo/fix", mine)).isNull();
        anotherPersonPushes("porelo/fix");
        assertThat(online().passOn("fix", "porelo/fix", rewritten)).contains(GitGate.MOVED);

        online().forgetLanded("fix");

        assertThat(git(mirror, "for-each-ref", "--format=%(refname)"))
                .doesNotContain(GitGate.MOVED)
                .doesNotContain(GitGate.FORWARDED);
    }

    /** The task fetches what its gate shows it and merges that, as the refusal tells it to. */
    private String mergedInTheTask(final String own) {
        final List<String> serving = new ArrayList<>(List.of("git"));
        serving.addAll(GitHttpServer.hidingOthers(GitGate.INCOMING + "fix"));
        git(work, "checkout", "-q", "--detach", own);
        git(
                work,
                "fetch",
                "-q",
                "--upload-pack",
                String.join(" ", serving) + " upload-pack",
                mirror.toString(),
                GitGate.MOVED + "fix");
        git(work, "merge", "-q", "--no-edit", "FETCH_HEAD");
        return git(work, "rev-parse", "HEAD");
    }

    private String mergedOver(final String own, final String theirs, final String how) {
        git(work, "checkout", "-q", "--detach", own);
        git(work, "merge", "-q", "--no-edit", how, theirs);
        return git(work, "rev-parse", "HEAD");
    }

    private String anotherPersonPushes(final String branch) {
        final Path person = dir.resolve("person");
        git(dir, "clone", "-q", "-b", branch, upstream.toString(), person.toString());
        git(person, "config", "user.name", "Person");
        git(person, "config", "user.email", "person@example.org");
        git(person, "commit", "--allow-empty", "-q", "-m", "a person's commit");
        git(person, "push", "-q", "origin", branch);
        final String theirs = git(person, "rev-parse", "HEAD");
        git(work, "fetch", "-q", "origin", branch);
        return theirs;
    }

    private String shownTo(final String task) {
        final List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(
                GitHttpServer.hidingOthers(
                        GitGate.INCOMING + task,
                        "upload-pack",
                        "--stateless-rpc",
                        "--advertise-refs",
                        mirror.toString()));
        return runner.runOrFail(Command.of(command)).standardOutput().replace(' ', '\t');
    }

    private GitGate online() {
        return gate(GateMode.ONLINE);
    }

    private GitGate guarded() {
        return gate(GateMode.GATEKEEPING);
    }

    private GitGate gate(final GateMode mode) {
        return gate(mode, runner);
    }

    private GitGate gate(final GateMode mode, final CommandRunner commands) {
        return new GitGate(
                command -> {
                    if (command.arguments().contains("push")) {
                        pushes.add(command.arguments());
                    }
                    return commands.run(command);
                },
                mirror,
                mode,
                upstream.toString());
    }

    private void arrived(final String commit) {
        git(work, "push", "-q", "--force", mirror.toString(), commit + ":" + GitGate.refOf("fix"));
    }

    private String commit(final String message) {
        git(work, "commit", "--allow-empty", "-q", "-m", message);
        return git(work, "rev-parse", "HEAD");
    }

    private String at(final String branch) {
        return git(upstream, "rev-parse", "refs/heads/" + branch);
    }

    private String git(final Path in, final String... arguments) {
        final List<String> all = new ArrayList<>(List.of("git", "-C", in.toString()));
        all.addAll(List.of(arguments));
        return runner.runOrFail(Command.of(all)).standardOutput().strip();
    }
}
