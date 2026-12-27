package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Harm: a task that goes on in a pull request replaces what another person put on its branch. */
class GateGoingOnTest {

    private static final String BRANCH = "porelo/old";

    @TempDir Path dir;

    private final CommandRunner runner = new ProcessCommandRunner();

    private Path upstream;

    private Path work;

    private Path mirror;

    /** The head of the pull request the task goes on in. */
    private String head;

    /** The task's work on top of it. */
    private String work1;

    /** The task's work, which leaves that head out. */
    private String rewritten;

    @BeforeEach
    void anOpenPullRequestsBranch() {
        upstream = dir.resolve("upstream.git");
        work = dir.resolve("work");
        mirror = dir.resolve("mirror.git");
        git(dir, "init", "--bare", "-q", "-b", "main", upstream.toString());
        git(dir, "clone", "-q", upstream.toString(), work.toString());
        git(work, "config", "user.name", "Developer");
        git(work, "config", "user.email", "developer@example.org");
        commit("base");
        git(work, "push", "-q", "origin", "HEAD:refs/heads/main", "HEAD:refs/heads/aside");
        online().initialize();
        head = commit("the earlier task's work");
        git(work, "push", "-q", "origin", "HEAD:refs/heads/" + BRANCH);
        work1 = commit("the task's work");
        git(work, "checkout", "-q", "--detach", head);
        git(work, "commit", "--amend", "--allow-empty", "-q", "-m", "rewritten");
        rewritten = git(work, "rev-parse", "HEAD");
    }

    @Test
    void theBranchIsFetchedAloneAndKeptAsTheTasksBaseAndWhatItMayReplace() {
        final String before = refs();

        online().goOnIn("next", BRANCH, head);

        assertThat(online().goingOn("next")).isEqualTo(new GitGate.GoingOn(BRANCH, head));
        assertThat(online().goingOn("next" + GitGate.RESCUED)).isEqualTo(online().goingOn("next"));
        assertThat(online().goingOn("other")).isNull();
        assertThat(git(mirror, "rev-parse", GitGate.BASE + "next")).isEqualTo(head);
        assertThat(online().forwarded("next", BRANCH)).contains(head);
        assertThat(refs().lines().filter(line -> !before.contains(line)))
                .as("the base, the record and what it may replace, and no branch")
                .hasSize(3)
                .allMatch(line -> line.contains("refs/porelo/"));
        assertThat(GitHttpServer.hidingOthers(GitGate.INCOMING + "next"))
                .contains("transfer.hideRefs=" + GitGate.GOING_ON);
    }

    @Test
    void aBranchThatIsNotAtTheHeadTheForgeAnsweredStartsNothingAndLeavesNothing() {
        final String before = refs();

        assertThatThrownBy(() -> online().goOnIn("next", BRANCH, work1))
                .isInstanceOf(GateException.PullRequestMoved.class)
                .hasMessageContaining(head)
                .hasMessageContaining(work1);
        assertThatThrownBy(() -> online().goOnIn("next", "porelo/gone", head))
                .isInstanceOf(GateException.PullRequestMoved.class)
                .hasMessageContaining("not at the upstream");

        assertThat(refs()).isEqualTo(before);
    }

    @Test
    void aBranchThatMovesBetweenTheQuestionAndTheFetchLeavesNothing() {
        fetchable(work1);
        final String before = refs();
        final CommandRunner racing =
                command -> {
                    if (command.arguments().contains("fetch")) {
                        git(upstream, "update-ref", "refs/heads/" + BRANCH, work1);
                    }
                    return runner.run(command);
                };

        assertThatThrownBy(() -> gate(GateMode.ONLINE, racing).goOnIn("next", BRANCH, head))
                .isInstanceOf(GateException.PullRequestMoved.class)
                .hasMessageContaining(work1);

        assertThat(refs()).isEqualTo(before);
    }

    @Test
    void aStartThatIsRefusedLaterTakesEverythingBack() {
        final String before = refs();
        online().goOnIn("next", BRANCH, head);

        online().takeBackGoingOn("next", BRANCH, head);

        assertThat(refs()).isEqualTo(before);
        assertThat(online().goingOn("next")).isNull();
    }

    @Test
    void aPushReplacesTheStartingHeadAndThenOnlyWhatThisGatePutThere() {
        online().goOnIn("next", BRANCH, head);
        arrived("next", rewritten);

        assertThat(online().passOn("next", BRANCH, rewritten)).as("no fast-forward").isNull();
        assertThat(upstreamAt()).isEqualTo(rewritten);

        arrived("next", work1);
        assertThat(online().passOn("next", BRANCH, work1)).as("over its own last").isNull();
        assertThat(upstreamAt()).isEqualTo(work1);
    }

    // Harm: what a removal rescued beside a pull request is approved, and the pull request's own
    // commits are gone from its branch.
    @Test
    void whereTheStartingHeadIsSomebodyElsesRescuedWorkBesideItReplacesNothing() {
        online().goOnIn("next", BRANCH, head);
        online().keepsStartingHead("next", BRANCH, head);
        git(work, "push", "-q", mirror.toString(), rewritten + ":" + GitGate.RESCUES + "next");

        assertThatThrownBy(() -> approving("next" + GitGate.RESCUED, rewritten, guarded()))
                .isInstanceOf(GateException.BranchMoved.class);
        assertThat(upstreamAt()).isEqualTo(head);

        online().takeBackGoingOn("next", BRANCH, head);
        assertThat(git(mirror, "for-each-ref", GitGate.FORWARDED)).as("nothing stays").isEmpty();
    }

    @Test
    void aPushNeverReplacesAnotherPersonsCommitAndLandsOnceItContainsIt() {
        online().goOnIn("next", BRANCH, head);
        final String theirs = anotherPersonPushes();
        git(work, "checkout", "-q", "--detach", theirs);
        final String onTop = commit("on top of theirs");

        arrived("next", rewritten);
        assertThat(online().passOn("next", BRANCH, rewritten))
                .contains(theirs)
                .contains("nothing was replaced");
        assertThat(upstreamAt()).isEqualTo(theirs);

        arrived("next", onTop);
        assertThat(online().passOn("next", BRANCH, onTop)).as("theirs is in it").isNull();
        assertThat(upstreamAt()).isEqualTo(onTop);

        arrived("next", rewritten);
        assertThat(online().passOn("next", BRANCH, rewritten))
                .as("the head is this gate's, and theirs is in it")
                .contains("nothing was replaced");
        assertThat(upstreamAt()).isEqualTo(onTop);
    }

    @Test
    void aBranchThatIsGoneIsNotMadeAnewAndNoOtherBranchGetsThePush() {
        online().goOnIn("next", BRANCH, head);
        arrived("next", work1);
        assertThat(online().passOn("next", "porelo/next", work1)).contains("goes on in " + BRANCH);
        git(upstream, "update-ref", "-d", "refs/heads/" + BRANCH);

        assertThat(online().passOn("next", BRANCH, work1)).contains("no longer at the upstream");
        assertThatThrownBy(() -> approving("next", work1, guarded()))
                .hasMessageContaining("no longer at the upstream");

        assertThat(git(upstream, "for-each-ref", "--format=%(refname)")).doesNotContain("porelo/");
    }

    @Test
    void aPushThatTheForgeTookAfterItStalledIsThisGatesOwn() {
        online().goOnIn("next", BRANCH, head);
        arrived("next", rewritten);
        assertThat(gate(GateMode.ONLINE, stalling()).passOn("next", BRANCH, rewritten))
                .contains("did not answer");
        fetchable(rewritten);
        git(upstream, "update-ref", "refs/heads/" + BRANCH, rewritten);

        arrived("next", work1);
        assertThat(online().passOn("next", BRANCH, work1)).isNull();

        assertThat(upstreamAt()).isEqualTo(work1);
    }

    @Test
    void anApprovalReplacesTheStartingHeadAndItsOwnLastForwardAndNothingElse() {
        guarded().goOnIn("next", BRANCH, head);

        approving("next", rewritten, guarded());
        assertThat(upstreamAt()).isEqualTo(rewritten);
        approving("next", work1, guarded());
        assertThat(upstreamAt()).isEqualTo(work1);

        final String theirs = anotherPersonPushes();
        git(work, "checkout", "-q", "--detach", theirs);
        final String onTop = commit("on top of theirs");
        assertThatThrownBy(() -> approving("next", rewritten, guarded()))
                .isInstanceOf(GateException.BranchMoved.class)
                .hasMessageContaining(theirs)
                .hasMessageContaining("nothing was replaced");
        assertThat(upstreamAt()).isEqualTo(theirs);
        assertThat(git(mirror, "rev-parse", GitGate.INCOMING + "next"))
                .as("the work waits")
                .isEqualTo(rewritten);

        approving("next", onTop, guarded());
        assertThat(upstreamAt()).as("theirs is in it").isEqualTo(onTop);
    }

    @Test
    void aCommitPushedWhileAnApprovalRunsIsNotReplaced() {
        guarded().goOnIn("next", BRANCH, head);
        fetchable(work1);
        final CommandRunner racing =
                command -> {
                    if (command.arguments().contains("push")) {
                        git(upstream, "update-ref", "refs/heads/" + BRANCH, work1);
                    }
                    return runner.run(command);
                };

        git(work, "checkout", "-q", "--detach", work1);
        final String onTop = commit("a fast-forward of theirs");
        assertThatThrownBy(() -> approving("next", onTop, gate(GateMode.GATEKEEPING, racing)))
                .isInstanceOf(GateException.class);

        assertThat(upstreamAt()).isEqualTo(work1);
    }

    @Test
    void anApprovalThatTheForgeTookAfterItStalledIsThisGatesOwn() {
        guarded().goOnIn("next", BRANCH, head);
        assertThatThrownBy(
                        () -> approving("next", rewritten, gate(GateMode.GATEKEEPING, stalling())))
                .isInstanceOf(GateException.ForgeSilent.class);
        fetchable(rewritten);
        git(upstream, "update-ref", "refs/heads/" + BRANCH, rewritten);

        approving("next", work1, guarded());

        assertThat(upstreamAt()).isEqualTo(work1);
    }

    @Test
    void aSignedApprovalGoesOverNothingButItsOwn() throws IOException {
        final GitGate signing = gate(GateMode.GATEKEEPING, signing());
        guarded().goOnIn("next", BRANCH, head);
        arrived("next", work1);
        signing.approveSigned("next", BRANCH, Files.createDirectory(dir.resolve("s1")), work1);
        assertThat(git(upstream, "rev-parse", BRANCH + "^1", BRANCH + "^2"))
                .isEqualTo(head + "\n" + work1);

        final String theirs = anotherPersonPushes();
        arrived("next", rewritten);
        assertThatThrownBy(
                        () ->
                                signing.approveSigned(
                                        "next",
                                        BRANCH,
                                        Files.createDirectory(dir.resolve("s2")),
                                        rewritten))
                .hasMessageContaining(theirs)
                .hasMessageContaining("nothing was replaced");
        assertThat(upstreamAt()).isEqualTo(theirs);
    }

    @Test
    void aPersonMaySendTheWorkToAnotherBranchAndNoPullRequestIsOpenedEitherWay() {
        guarded().goOnIn("next", BRANCH, head);
        final AtomicInteger opened = new AtomicInteger();
        final GitGate reviewing =
                guarded()
                        .pullRequests(
                                (task, branch, subject) -> {
                                    opened.incrementAndGet();
                                    return "https://forge.example/pull/9";
                                });

        assertThat(approving("next", work1, reviewing)).isNull();
        arrived("next", work1);
        assertThat(reviewing.approve("next", "porelo/next", work1)).isNull();

        assertThat(git(upstream, "rev-parse", "porelo/next")).isEqualTo(work1);
        assertThat(opened).hasValue(0);
    }

    @Test
    void workOnAnUnacceptedPullRequestIsNotMarkedAcceptedByItsPushOrApproval() {
        // Harm: a later task on this work would leave the unaccepted part out of its own check.
        guarded().goOnIn("next", BRANCH, head);
        arrived("next", work1);

        guarded().recordAccepted("next", work1);
        guarded().recordAccepted("next" + GitGate.RESCUED, work1);
        approving("next", work1, guarded());
        assertThat(guarded().accepted(work1)).isFalse();
        assertThat(guarded().accepted(head)).isFalse();

        arrived("next", rewritten);
        guarded().recordAccepted("next", rewritten);
        assertThat(guarded().accepted(rewritten)).as("shares only what main holds").isTrue();

        guarded().recordAccepted(head);
        guarded().recordAccepted("next", work1);
        assertThat(guarded().accepted(work1)).as("on a head somebody accepted").isTrue();
    }

    @Test
    void refusedWorkIsKeptShownInEveryClassAndSurvivesTheTasksRemoval() {
        online().goOnIn("next", BRANCH, head);
        arrived("next", rewritten);
        final String theirs = anotherPersonPushes();
        online().keepRefused("next", rewritten);

        for (final GateMode mode : GateMode.values()) {
            assertThat(gate(mode, runner).pending())
                    .as(mode.name())
                    .contains("next" + GitGate.RESCUED);
        }
        online().forget("next");
        online().releaseBase("next");

        assertThat(online().rescuedWork("next")).isNotNull();
        assertThatThrownBy(() -> online().approve("next" + GitGate.RESCUED, BRANCH, rewritten))
                .as("still not over theirs")
                .hasMessageContaining(theirs);
        git(upstream, "update-ref", "refs/heads/" + BRANCH, head);
        online().approve("next" + GitGate.RESCUED, BRANCH, rewritten);
        assertThat(upstreamAt()).isEqualTo(rewritten);
    }

    @Test
    void keptWorkGoesOnceWhatWentContainsItAndStaysOtherwise() {
        arrived("next", work1);
        arrived("other", rewritten);
        online().keepRefused("next", work1);

        online().dropRefusedIn("next", rewritten);
        assertThat(online().rescuedWork("next")).isNotNull();
        online().dropRefusedIn("next", work1);
        assertThat(online().rescuedWork("next")).isNull();
    }

    @Test
    void anApprovalOfKeptWorkNeverGoesOverWhatTheTaskSentSince() throws IOException {
        // Harm: refused work the agent has long replaced takes the newer work off the branch.
        online().goOnIn("next", BRANCH, head);
        arrived("next", rewritten);
        online().keepRefused("next", rewritten);
        arrived("next", work1);
        assertThat(online().passOn("next", BRANCH, work1)).isNull();
        online().dropRefusedIn("next", work1);

        assertThatThrownBy(() -> online().approve("next" + GitGate.RESCUED, BRANCH, rewritten))
                .hasMessageContaining(work1)
                .hasMessageContaining("nothing was replaced");
        assertThatThrownBy(
                        () ->
                                gate(GateMode.ONLINE, signing())
                                        .approveSigned(
                                                "next" + GitGate.RESCUED,
                                                BRANCH,
                                                Files.createDirectory(dir.resolve("s1")),
                                                rewritten))
                .hasMessageContaining("nothing was replaced");

        assertThat(upstreamAt()).isEqualTo(work1);
        assertThat(online().rescuedWork("next")).as("it waits").isNotNull();
    }

    @Test
    void anApprovalOfKeptWorkReplacesWhatTheBranchHeldWhenItWasKept() {
        online().goOnIn("next", BRANCH, head);
        arrived("next", work1);
        assertThat(online().passOn("next", BRANCH, work1)).isNull();
        arrived("next", rewritten);
        online().keepRefused("next", rewritten);

        online().approve("next" + GitGate.RESCUED, BRANCH, rewritten);

        assertThat(upstreamAt()).isEqualTo(rewritten);
    }

    @Test
    void anApprovalOfKeptWorkReplacesAPushTheForgeTookLate() {
        online().goOnIn("next", BRANCH, head);
        arrived("next", work1);
        assertThat(gate(GateMode.ONLINE, stalling()).passOn("next", BRANCH, work1))
                .contains("did not answer");
        fetchable(work1);
        git(upstream, "update-ref", "refs/heads/" + BRANCH, work1);
        arrived("next", rewritten);
        online().keepRefused("next", rewritten);

        online().approve("next" + GitGate.RESCUED, BRANCH, rewritten);

        assertThat(upstreamAt()).isEqualTo(rewritten);
    }

    @Test
    void aRemovedTaskWithNothingWaitingLeavesNoRecord() {
        final String before = refs();
        online().goOnIn("next", BRANCH, head);

        online().forget("next");
        online().releaseBase("next");

        assertThat(refs()).isEqualTo(before);
    }

    @Test
    void aRecordThatCannotBeReadIsAFailureAndNoPushGoes() throws IOException {
        online().goOnIn("next", BRANCH, head);
        arrived("next", work1);
        final String record = git(mirror, "for-each-ref", "--format=%(refname)", GitGate.GOING_ON);
        Files.writeString(mirror.resolve(record), "no commit\n");

        assertThatThrownBy(() -> online().goingOn("next")).isInstanceOf(GateException.class);
        assertThat(online().passOn("next", BRANCH, work1)).contains("cannot be read");
        assertThat(upstreamAt()).isEqualTo(head);
    }

    @Test
    void everyOtherTaskIsJudgedAsBefore() {
        arrived("plain", work1);

        assertThat(online().passOn("plain", "porelo/plain", work1)).isNull();
        arrived("plain", rewritten);
        assertThat(online().passOn("plain", "porelo/plain", rewritten)).isNull();
        arrived("plain", work1);
        assertThatCode(() -> guarded().approve("plain", "porelo/new", work1))
                .doesNotThrowAnyException();
    }

    private String approving(final String name, final String commit, final GitGate gate) {
        arrived(name, commit);
        return gate.approve(name, BRANCH, commit);
    }

    private GitGate online() {
        return gate(GateMode.ONLINE, runner);
    }

    private GitGate guarded() {
        return gate(GateMode.GATEKEEPING, runner);
    }

    private GitGate gate(final GateMode mode, final CommandRunner by) {
        return new GitGate(by, mirror, mode, upstream.toString())
                .passingOnWithin(Duration.ofSeconds(20));
    }

    private String upstreamAt() {
        return git(upstream, "rev-parse", "refs/heads/" + BRANCH);
    }

    private String refs() {
        return git(mirror, "for-each-ref", "--format=%(refname) %(objectname)");
    }

    private String commit(final String subject) {
        git(work, "commit", "--allow-empty", "-q", "-m", subject);
        return git(work, "rev-parse", "HEAD");
    }

    /** Gives the upstream a commit without moving a branch a task sees. */
    private void fetchable(final String commit) {
        git(work, "push", "-q", "--force", "origin", commit + ":refs/heads/aside");
    }

    private String anotherPersonPushes() {
        git(work, "fetch", "-q", "origin", BRANCH);
        git(work, "checkout", "-q", "--detach", "FETCH_HEAD");
        final String theirs = commit("another person's commit");
        git(work, "push", "-q", "origin", "HEAD:refs/heads/" + BRANCH);
        return theirs;
    }

    private void arrived(final String name, final String commit) {
        git(work, "push", "-q", "--force", mirror.toString(), commit + ":" + GitGate.refOf(name));
    }

    /** The approver's own git configuration, which a test has none of, with a key made here. */
    private CommandRunner signing() {
        final Path key = dir.resolve("signing");
        runner.runOrFail(
                Command.of("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", key.toString()));
        return command -> {
            if (!command.arguments().contains("merge")) {
                return runner.run(command);
            }
            final List<String> all = new java.util.ArrayList<>(command.arguments());
            all.addAll(
                    1,
                    List.of(
                            "-c",
                            "gpg.format=ssh",
                            "-c",
                            "user.signingkey=" + key,
                            "-c",
                            "user.name=Person",
                            "-c",
                            "user.email=person@example.org"));
            return runner.run(Command.of(all));
        };
    }

    private CommandRunner stalling() {
        return command -> {
            if (command.arguments().contains("push")) {
                throw CommandException.timedOut(
                        command, java.util.Objects.requireNonNull(command.timeout()), "");
            }
            return runner.run(command);
        };
    }

    private String git(final Path where, final String... arguments) {
        final List<String> all = new java.util.ArrayList<>(List.of("git", "-C", where.toString()));
        all.addAll(List.of(arguments));
        return runner.runOrFail(Command.of(all)).standardOutput().strip();
    }
}
